package com.simpleeconomy.migration;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.simpleeconomy.api.TransactionType;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.config.MarketSettings;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.economy.Ledger;
import com.simpleeconomy.economy.LedgerRequest;
import com.simpleeconomy.economy.PostResult;
import com.simpleeconomy.economy.Posting;
import com.simpleeconomy.economy.SystemAccounts;
import com.simpleeconomy.inventory.InboxSource;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.migration.LegacyData.Balance;
import com.simpleeconomy.migration.LegacyData.Balances;
import com.simpleeconomy.migration.LegacyData.Dailies;
import com.simpleeconomy.migration.LegacyData.Daily;
import com.simpleeconomy.migration.LegacyData.Favorite;
import com.simpleeconomy.migration.LegacyData.History;
import com.simpleeconomy.migration.LegacyData.HistoryLine;
import com.simpleeconomy.migration.LegacyData.Item;
import com.simpleeconomy.migration.LegacyData.OfflineSales;
import com.simpleeconomy.migration.LegacyData.PlayerData;
import com.simpleeconomy.migration.LegacyData.Shop;
import com.simpleeconomy.migration.LegacyData.ShopItem;
import com.simpleeconomy.migration.LegacyData.Shops;
import com.simpleeconomy.storage.Tx;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** Writes one v1 component inside a writer transaction; skips components that already have a {@code legacy_imports} row. */
final class LegacyImportWriter {

    static final String BALANCE_REASON = "Legacy v1 balance";
    static final int MAX_SHOP_NAME = 64;
    private static final String ADMIN_SUFFIX = " (admin)";

    record Outcome(ComponentReport report, List<String> discrepancies) {
        Outcome {
            discrepancies = List.copyOf(discrepancies);
        }
    }

    private final Ledger ledger;
    private final EconomyConfig config;
    private final Money money;

    LegacyImportWriter(Ledger ledger, EconomyConfig config) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.config = Objects.requireNonNull(config, "config");
        this.money = new Money(config.currency());
    }

    Outcome importComponent(Tx tx, LegacySource source) throws SQLException {
        LegacyComponent component = source.component();
        List<String> discrepancies = new ArrayList<>();
        Optional<String> importedSha = importedSha(tx.connection(), component);
        if (importedSha.isPresent()) {
            int records = 0;
            if (source instanceof LegacySource.Loaded loaded) {
                records = loaded.records();
                if (!loaded.sha256().equals(importedSha.get())) {
                    discrepancies.add(component.fileName() + " changed since it was imported (sha256 "
                            + importedSha.get() + " → " + loaded.sha256() + "); not imported again");
                }
            }
            return new Outcome(new ComponentReport(component.id(), true, records, 0, 0, 0), discrepancies);
        }
        return switch (source) {
            case LegacySource.Missing missing -> {
                discrepancies.add(component.fileName() + " not found; nothing to import");
                yield new Outcome(new ComponentReport(component.id(), false, 0, 0, 0, 0), discrepancies);
            }
            case LegacySource.Unreadable unreadable -> {
                discrepancies.add(component.fileName() + " could not be read (" + unreadable.error() + "); not imported");
                yield new Outcome(new ComponentReport(component.id(), false, 0, 0, 0, 0), discrepancies);
            }
            case LegacySource.Loaded loaded -> {
                discrepancies.addAll(loaded.problems());
                Counts counts = new Counts(loaded.unreadableRecords());
                Session session = new Session(tx, discrepancies, counts);
                execute(tx, "SAVEPOINT legacy_component");
                switch (loaded.data()) {
                    case Balances balances -> session.balances(balances);
                    case PlayerData playerData -> session.playerData(playerData);
                    case Shops shops -> session.shops(shops);
                    case Dailies dailies -> session.dailies(dailies);
                    case History history -> session.history(history);
                }
                if (counts.ledgerRejections > 0) {
                    execute(tx, "ROLLBACK TO legacy_component");
                    execute(tx, "RELEASE legacy_component");
                    tx.setRollbackOnly();
                    discrepancies.add(component.fileName() + " NOT imported: the ledger rejected "
                            + counts.ledgerRejections + " balance(s), so nothing from this file was written. Fix the "
                            + "cause (for LIMIT_EXCEEDED raise accounts.maxBalance) and run the import again");
                    ComponentReport report = new ComponentReport(component.id(), false, loaded.records(), 0,
                            loaded.records(), 0);
                    yield new Outcome(report, discrepancies);
                }
                execute(tx, "RELEASE legacy_component");
                ComponentReport report = new ComponentReport(component.id(), false, loaded.records(), counts.imported,
                        counts.skipped, counts.totalMinor);
                recordImport(tx, loaded, report, discrepancies);
                yield new Outcome(report, discrepancies);
            }
        };
    }

    static Optional<String> importedSha(Connection connection, LegacyComponent component) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT source_sha256 FROM legacy_imports WHERE component = ?")) {
            select.setString(1, component.id());
            try (ResultSet rows = select.executeQuery()) {
                return rows.next() ? Optional.of(rows.getString(1)) : Optional.empty();
            }
        }
    }

    private static void recordImport(Tx tx, LegacySource.Loaded loaded, ComponentReport report, List<String> discrepancies)
            throws SQLException {
        JsonObject json = new JsonObject();
        json.addProperty("records", report.records());
        json.addProperty("imported", report.imported());
        json.addProperty("skipped", report.skipped());
        json.addProperty("totalMinor", report.totalMinor());
        JsonArray lines = new JsonArray();
        discrepancies.forEach(lines::add);
        json.add("discrepancies", lines);
        try (PreparedStatement insert = tx.connection().prepareStatement(
                "INSERT INTO legacy_imports (component, source_sha256, imported_at, report) VALUES (?, ?, ?, ?)")) {
            insert.setString(1, loaded.component().id());
            insert.setString(2, loaded.sha256());
            insert.setLong(3, tx.now());
            insert.setString(4, json.toString());
            insert.executeUpdate();
        }
    }

    private static final class Counts {
        int imported;
        int skipped;
        int ledgerRejections;
        long totalMinor;

        Counts(int unreadable) {
            this.skipped = unreadable;
        }
    }

    /** A ledger rejection rolls the whole component back so it stays retryable; savepoints keep dry runs faithful. */
    private static void execute(Tx tx, String sql) throws SQLException {
        try (Statement statement = tx.connection().createStatement()) {
            statement.execute(sql);
        }
    }

    private final class Session {
        private final Tx tx;
        private final Connection connection;
        private final List<String> discrepancies;
        private final Counts counts;
        private final LegacyAmounts amounts;
        private final Set<UUID> knownAccounts = new HashSet<>();

        Session(Tx tx, List<String> discrepancies, Counts counts) {
            this.tx = tx;
            this.connection = tx.connection();
            this.discrepancies = discrepancies;
            this.counts = counts;
            this.amounts = new LegacyAmounts(money, discrepancies);
        }

        void balances(Balances data) throws SQLException {
            for (Balance balance : sorted(data.balances(), Comparator.comparing(Balance::player))) {
                UUID player = balance.player();
                String what = "balance of " + player;
                if (rejectSystem(player, what)) {
                    continue;
                }
                OptionalLong converted = amounts.convert(balance.amount(), what);
                if (converted.isEmpty()) {
                    counts.skipped++;
                    continue;
                }
                long amount = converted.getAsLong();
                if (amount < 0) {
                    discrepancies.add(what + ": negative v1 balance " + money.formatPlain(amount) + "; skipped");
                    counts.skipped++;
                    continue;
                }
                reportPriorStartingGrant(player);
                if (amount > 0) {
                    LedgerRequest request = new LedgerRequest(TransactionType.LEGACY_IMPORT, "legacy:balance:" + player,
                            BALANCE_REASON, Optional.empty(),
                            List.of(new Posting(SystemAccounts.MINT, -amount), new Posting(player, amount)));
                    PostResult result = ledger.post(tx, request);
                    if (result instanceof PostResult.Rejected rejected) {
                        discrepancies.add(what + ": ledger rejected " + money.formatPlain(amount) + " ("
                                + rejected.status() + ")");
                        counts.ledgerRejections++;
                        continue;
                    }
                    if (((PostResult.Committed) result).replayed()) {
                        discrepancies.add(what + ": legacy:balance key already posted; not credited twice");
                        counts.skipped++;
                        continue;
                    }
                    knownAccounts.add(player);
                    counts.totalMinor = Money.add(counts.totalMinor, amount);
                } else {
                    ensureAccount(player, Optional.empty());
                }
                markStartingGranted(player);
                counts.imported++;
            }
        }

        void playerData(PlayerData data) throws SQLException {
            for (UUID player : sorted(data.startingFlags(), Comparator.naturalOrder())) {
                if (rejectSystem(player, "starting flag of " + player)) {
                    continue;
                }
                ensureAccount(player, Optional.empty());
                reportPriorStartingGrant(player);
                markStartingGranted(player);
                counts.imported++;
            }
            for (OfflineSales sales : sorted(data.offlineSales(), Comparator.comparing(OfflineSales::player))) {
                String what = "pending offline sales of " + sales.player();
                OptionalLong total = amounts.convert(sales.totalCoins(), what);
                discrepancies.add(what + ": " + sales.saleCount() + " sale(s) totalling "
                        + (total.isPresent() ? money.formatPlain(total.getAsLong()) : "?")
                        + " were already paid in v1; notification not carried over (report only)");
                if (total.isPresent()) {
                    counts.totalMinor = Money.add(counts.totalMinor, total.getAsLong());
                }
                counts.skipped++;
            }
        }

        void shops(Shops data) throws SQLException {
            Map<UUID, List<Shop>> byOwner = new TreeMap<>();
            for (Shop shop : data.shops()) {
                byOwner.computeIfAbsent(shop.owner(), owner -> new ArrayList<>()).add(shop);
            }
            Map<UUID, UUID> shopTarget = new HashMap<>();
            Set<UUID> usedListingIds = new HashSet<>();
            for (Map.Entry<UUID, List<Shop>> entry : byOwner.entrySet()) {
                List<Shop> group = sorted(entry.getValue(),
                        Comparator.comparingLong(Shop::createdTime).thenComparing(Shop::shopId));
                UUID owner = entry.getKey();
                if (SystemAccounts.isSystem(owner)) {
                    for (Shop shop : group) {
                        discrepancies.add("shop " + shop.shopId() + ": owner " + owner + " is a system account; "
                                + "skipped with " + shop.items().size() + " item(s)");
                        counts.skipped += 1 + shop.items().size();
                    }
                    continue;
                }
                importOwnerShops(owner, group, shopTarget, usedListingIds);
            }
            for (Favorite favorite : sorted(data.favorites(),
                    Comparator.comparing(Favorite::player).thenComparing(Favorite::shopId))) {
                UUID target = shopTarget.get(favorite.shopId());
                if (target == null) {
                    discrepancies.add("favorite of " + favorite.player() + ": shop " + favorite.shopId()
                            + " was not imported; skipped");
                    counts.skipped++;
                    continue;
                }
                if (rejectSystem(favorite.player(), "favorite of " + favorite.player())) {
                    continue;
                }
                ensureAccount(favorite.player(), Optional.empty());
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO favorite_shops (account_id, shop_id, created_at) VALUES (?, ?, ?) "
                                + "ON CONFLICT DO NOTHING")) {
                    insert.setString(1, favorite.player().toString());
                    insert.setString(2, target.toString());
                    insert.setLong(3, tx.now());
                    insert.executeUpdate();
                }
                counts.imported++;
            }
        }

        private void importOwnerShops(UUID owner, List<Shop> group, Map<UUID, UUID> shopTarget, Set<UUID> usedListingIds)
                throws SQLException {
            Shop primary = group.getFirst();
            Optional<String> ownerName = group.stream().map(Shop::ownerName)
                    .filter(name -> name != null && !name.isBlank()).findFirst();
            ensureAccount(owner, ownerName);
            MarketSettings market = config.market();
            Optional<ExistingShop> existing = existingShopOf(owner);
            UUID targetShop;
            int activeListings;
            int extraSlots;
            if (existing.isPresent()) {
                targetShop = existing.get().shopId();
                activeListings = existing.get().activeListings();
                extraSlots = existing.get().extraSlots();
                discrepancies.add("shops of " + owner + ": owner already has v2 shop " + targetShop
                        + "; v1 listings merged into it");
            } else {
                targetShop = primary.shopId();
                activeListings = 0;
                extraSlots = 0;
                insertShop(targetShop, "PLAYER", Optional.of(owner), shopName(primary.name(), "", ownerName, primary),
                        primary.description(), primary.createdTime());
            }
            if (group.size() > 1) {
                discrepancies.add("shops of " + owner + ": " + group.size() + " v1 shops merged into " + targetShop);
            }
            int capacity = market.baseSlots() + market.maxExtraSlots();
            for (Shop shop : group) {
                shopTarget.put(shop.shopId(), targetShop);
                counts.imported++;
                if (shop.featured()) {
                    discrepancies.add("shop " + shop.shopId() + ": v1 featured flag not carried over "
                            + "(v2 features listings for a paid period)");
                }
                UUID adminShop = null;
                for (int index = 0; index < shop.items().size(); index++) {
                    ShopItem shopItem = shop.items().get(index);
                    String inboxSeed = shop.shopId() + ":" + index + ":" + shopItem.listingId();
                    String what = "listing " + shopItem.listingId() + " in shop " + shop.shopId();
                    if (shopItem.item().isEmpty()) {
                        discrepancies.add(what + ": v1 item stack is empty; nothing to keep; skipped");
                        counts.skipped++;
                        continue;
                    }
                    Item item = shopItem.item().get();
                    boolean infinite = shopItem.stock() == ShopItem.INFINITE_STOCK;
                    long quantity = infinite ? 0 : unitQuantity(shopItem, item, what);
                    OptionalLong unitPrice = amounts.convert(shopItem.price(), item.count(), what + " unit price");
                    if (unitPrice.isEmpty() || unitPrice.getAsLong() <= 0) {
                        String price = unitPrice.isPresent() ? money.formatPlain(unitPrice.getAsLong()) : "invalid";
                        if (quantity > 0) {
                            toInbox(owner, item.key(), quantity, shopItem.listingId(), inboxSeed);
                            discrepancies.add(what + ": unit price " + price + " is not sellable; " + quantity
                                    + " item(s) moved to the owner's inbox");
                            counts.imported++;
                        } else {
                            discrepancies.add(what + ": unit price " + price + " is not sellable and no stock; skipped");
                            counts.skipped++;
                        }
                        continue;
                    }
                    UUID listingId = listingId(shopItem.listingId(), shop.shopId(), usedListingIds);
                    long totalSold = Math.max(0, shopItem.totalSold());
                    totalSold = Math.multiplyExact(totalSold, item.count());
                    if (infinite) {
                        if (adminShop == null) {
                            adminShop = adminShopFor(shop, ownerName);
                            discrepancies.add("shop " + shop.shopId() + ": infinite-stock v1 items moved to admin shop "
                                    + adminShop + " (v2 allows unlimited stock in admin shops only; revenue goes to SINK)");
                        }
                        insertListing(listingId, adminShop, item, unitPrice.getAsLong(), OptionalLong.empty(), totalSold,
                                shop.createdTime());
                        counts.imported++;
                        continue;
                    }
                    if (activeListings >= capacity) {
                        if (quantity > 0) {
                            toInbox(owner, item.key(), quantity, shopItem.listingId(), inboxSeed);
                            discrepancies.add(what + ": shop is at the v2 slot limit of " + capacity + "; " + quantity
                                    + " item(s) moved to the owner's inbox");
                            counts.imported++;
                        } else {
                            discrepancies.add(what + ": shop is at the v2 slot limit of " + capacity
                                    + " and the listing has no stock; skipped");
                            counts.skipped++;
                        }
                        continue;
                    }
                    insertListing(listingId, targetShop, item, unitPrice.getAsLong(), OptionalLong.of(quantity),
                            totalSold, shop.createdTime());
                    activeListings++;
                    counts.imported++;
                }
            }
            int neededExtra = Math.max(0, activeListings - market.baseSlots());
            if (neededExtra > extraSlots) {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE shops SET extra_slots = ?, updated_at = ? WHERE shop_id = ?")) {
                    update.setInt(1, neededExtra);
                    update.setLong(2, tx.now());
                    update.setString(3, targetShop.toString());
                    update.executeUpdate();
                }
                discrepancies.add("shop " + targetShop + ": granted " + (neededExtra - extraSlots)
                        + " free extra slot(s) to keep " + activeListings + " v1 listing(s) active");
            }
        }

        private long unitQuantity(ShopItem shopItem, Item item, String what) {
            if (shopItem.stock() < 0) {
                discrepancies.add(what + ": invalid v1 stock " + shopItem.stock() + " treated as 0");
                return 0;
            }
            return Math.multiplyExact((long) shopItem.stock(), item.count());
        }

        private UUID listingId(UUID legacyId, UUID shopId, Set<UUID> used) throws SQLException {
            UUID id = legacyId;
            if (used.contains(id) || exists("SELECT 1 FROM listings WHERE listing_id = ?", id)) {
                id = derived("listing", shopId + ":" + legacyId);
                discrepancies.add("listing " + legacyId + ": id already in use; imported as " + id);
            }
            used.add(id);
            return id;
        }

        private UUID adminShopFor(Shop shop, Optional<String> ownerName) throws SQLException {
            UUID id = derived("admin-shop", shop.shopId().toString());
            if (!exists("SELECT 1 FROM shops WHERE shop_id = ?", id)) {
                insertShop(id, "ADMIN", Optional.empty(), shopName(shop.name(), ADMIN_SUFFIX, ownerName, shop),
                        shop.description(), shop.createdTime());
            }
            return id;
        }

        private String shopName(String name, String suffix, Optional<String> ownerName, Shop shop) {
            String base = name == null ? "" : name.strip();
            if (base.isEmpty()) {
                base = ownerName.map(owner -> owner + "'s Shop").orElse("Shop");
            }
            int room = MAX_SHOP_NAME - suffix.length();
            if (base.length() > room) {
                discrepancies.add("shop " + shop.shopId() + ": name truncated to " + room + " characters");
                base = base.substring(0, room).strip();
            }
            return base + suffix;
        }

        private void insertShop(UUID shopId, String kind, Optional<UUID> owner, String name, String description,
                                long createdTime) throws SQLException {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO shops (shop_id, kind, owner_id, name, description, extra_slots, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, 0, ?, ?)")) {
                insert.setString(1, shopId.toString());
                insert.setString(2, kind);
                insert.setString(3, owner.map(UUID::toString).orElse(null));
                insert.setString(4, name);
                insert.setString(5, description == null ? "" : description);
                insert.setLong(6, createdAt(createdTime));
                insert.setLong(7, tx.now());
                insert.executeUpdate();
            }
        }

        private void insertListing(UUID listingId, UUID shopId, Item item, long unitPrice, OptionalLong stock,
                                   long totalSold, long createdTime) throws SQLException {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO listings (listing_id, shop_id, item_id, item_snbt, item_data_version, display_name, "
                            + "category, unit_price, stock, state, revision, total_sold, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', 1, ?, ?, ?)")) {
                ItemKey key = item.key();
                insert.setString(1, listingId.toString());
                insert.setString(2, shopId.toString());
                insert.setString(3, key.itemId());
                insert.setString(4, key.snbt());
                insert.setInt(5, key.dataVersion());
                insert.setString(6, item.displayName());
                insert.setString(7, item.category().name());
                insert.setLong(8, unitPrice);
                if (stock.isPresent()) {
                    insert.setLong(9, stock.getAsLong());
                } else {
                    insert.setNull(9, java.sql.Types.INTEGER);
                }
                insert.setLong(10, totalSold);
                insert.setLong(11, createdAt(createdTime));
                insert.setLong(12, tx.now());
                insert.executeUpdate();
            }
        }

        private void toInbox(UUID owner, ItemKey key, long quantity, UUID legacyListingId, String seed)
                throws SQLException {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO inbox_items (inbox_id, account_id, item_id, item_snbt, item_data_version, quantity, "
                            + "source, source_ref, state, handoff_id, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'AVAILABLE', NULL, ?, ?)")) {
                insert.setString(1, derived("inbox", seed).toString());
                insert.setString(2, owner.toString());
                insert.setString(3, key.itemId());
                insert.setString(4, key.snbt());
                insert.setInt(5, key.dataVersion());
                insert.setLong(6, quantity);
                insert.setString(7, InboxSource.LEGACY_IMPORT.name());
                insert.setString(8, legacyListingId.toString());
                insert.setLong(9, tx.now());
                insert.setLong(10, tx.now());
                insert.executeUpdate();
            }
        }

        void dailies(Dailies data) throws SQLException {
            for (Daily daily : sorted(data.dailies(), Comparator.comparing(Daily::player))) {
                UUID player = daily.player();
                String what = "daily streak of " + player;
                if (rejectSystem(player, what)) {
                    continue;
                }
                int streak = daily.streak();
                if (streak < 0) {
                    discrepancies.add(what + ": negative v1 streak " + streak + " treated as 0");
                    streak = 0;
                }
                if (streak == 0 && daily.lastClaimEpochDay() <= 0) {
                    counts.skipped++;
                    continue;
                }
                ensureAccount(player, Optional.empty());
                if (exists("SELECT 1 FROM daily_rewards WHERE account_id = ?", player)) {
                    discrepancies.add(what + ": player already has v2 daily progress; v1 streak " + streak + " not applied");
                    counts.skipped++;
                    continue;
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO daily_rewards (account_id, streak, best_streak, last_claim_day, total_claims, updated_at) "
                                + "VALUES (?, ?, ?, ?, 0, ?)")) {
                    insert.setString(1, player.toString());
                    insert.setInt(2, streak);
                    insert.setInt(3, streak);
                    insert.setString(4, daily.lastClaimEpochDay() > 0
                            ? LocalDate.ofEpochDay(daily.lastClaimEpochDay()).toString() : null);
                    insert.setLong(5, tx.now());
                    insert.executeUpdate();
                }
                counts.imported++;
            }
        }

        void history(History data) throws SQLException {
            List<HistoryLine> lines = sorted(data.lines(), Comparator.comparingLong(HistoryLine::timestamp));
            for (HistoryLine line : lines) {
                String what = "history of " + line.player() + " at " + line.timestamp();
                if (rejectSystem(line.player(), what)) {
                    continue;
                }
                OptionalLong amount = amounts.convert(line.amount(), what);
                if (amount.isEmpty()) {
                    counts.skipped++;
                    continue;
                }
                ensureAccount(line.player(), Optional.empty());
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO legacy_history (account_id, occurred_at, kind, amount, description) VALUES (?, ?, ?, ?, ?)")) {
                    insert.setString(1, line.player().toString());
                    insert.setLong(2, line.timestamp());
                    insert.setString(3, line.type() == null || line.type().isBlank() ? "UNKNOWN" : line.type());
                    insert.setLong(4, amount.getAsLong());
                    insert.setString(5, line.description() == null ? "" : line.description());
                    insert.executeUpdate();
                }
                counts.totalMinor = Money.add(counts.totalMinor, amount.getAsLong());
                counts.imported++;
            }
        }

        private boolean rejectSystem(UUID account, String what) {
            if (!SystemAccounts.isSystem(account)) {
                return false;
            }
            discrepancies.add(what + ": " + account + " is a system account; skipped");
            counts.skipped++;
            return true;
        }

        private void ensureAccount(UUID account, Optional<String> name) throws SQLException {
            if (knownAccounts.contains(account)) {
                return;
            }
            boolean exists = exists("SELECT 1 FROM accounts WHERE account_id = ?", account);
            Optional<String> newName = !exists && name.isPresent() && nameUnclaimed(name.get()) ? name : Optional.empty();
            ledger.ensureAccount(tx, account, newName);
            knownAccounts.add(account);
        }

        /** A v1 name may be stale; never take it from a v2 account that holds it now. */
        private boolean nameUnclaimed(String name) throws SQLException {
            try (PreparedStatement select = connection.prepareStatement("SELECT 1 FROM accounts WHERE name = ?")) {
                select.setString(1, name);
                try (ResultSet rows = select.executeQuery()) {
                    return !rows.next();
                }
            }
        }

        private void markStartingGranted(UUID player) throws SQLException {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE accounts SET starting_granted = 1 WHERE account_id = ? AND kind = 'PLAYER'")) {
                update.setString(1, player.toString());
                update.executeUpdate();
            }
        }

        private void reportPriorStartingGrant(UUID player) throws SQLException {
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT 1 FROM ledger_tx WHERE idempotency_key = ?")) {
                select.setString(1, "start:" + player);
                try (ResultSet rows = select.executeQuery()) {
                    if (rows.next()) {
                        discrepancies.add("player " + player + " already received a v2 starting grant before the import; "
                                + "the v1 balance includes the v1 starting balance (review manually)");
                    }
                }
            }
        }

        private Optional<ExistingShop> existingShopOf(UUID owner) throws SQLException {
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT s.shop_id, s.extra_slots, (SELECT COUNT(*) FROM listings l WHERE l.shop_id = s.shop_id "
                            + "AND l.state = 'ACTIVE') FROM shops s WHERE s.owner_id = ?")) {
                select.setString(1, owner.toString());
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    return Optional.of(new ExistingShop(UUID.fromString(rows.getString(1)), rows.getInt(2), rows.getInt(3)));
                }
            }
        }

        private boolean exists(String sql, UUID id) throws SQLException {
            try (PreparedStatement select = connection.prepareStatement(sql)) {
                select.setString(1, id.toString());
                try (ResultSet rows = select.executeQuery()) {
                    return rows.next();
                }
            }
        }

        private long createdAt(long legacyMillis) {
            return legacyMillis > 0 ? legacyMillis : tx.now();
        }
    }

    private record ExistingShop(UUID shopId, int extraSlots, int activeListings) {
    }

    /** Deterministic id for rows v1 had no id for, so a re-run after rollback produces the same keys. */
    static UUID derived(String kind, String seed) {
        return UUID.nameUUIDFromBytes(("simpleeconomy:legacy:" + kind + ":" + seed).getBytes(StandardCharsets.UTF_8));
    }

    private static <T> List<T> sorted(List<T> values, Comparator<? super T> order) {
        List<T> copy = new ArrayList<>(values);
        copy.sort(order);
        return copy;
    }
}

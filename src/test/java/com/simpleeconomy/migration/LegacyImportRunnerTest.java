package com.simpleeconomy.migration;

import com.simpleeconomy.config.AccountSettings;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.economy.LedgerVerifier;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.market.MarketCategory;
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
import com.simpleeconomy.storage.DbExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyImportRunnerTest {

    private static final Instant NOW = Instant.parse("2026-12-15T12:00:00Z");
    private static final UUID ALICE = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
    private static final UUID BOB = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");
    private static final UUID CAROL = UUID.fromString("cccccccc-0000-0000-0000-000000000003");
    private static final UUID ALICE_SHOP = UUID.fromString("5a000000-0000-0000-0000-000000000001");
    private static final UUID ALICE_SHOP_2 = UUID.fromString("5a000000-0000-0000-0000-000000000002");
    private static final UUID BOB_SHOP = UUID.fromString("5b000000-0000-0000-0000-000000000001");
    private static final UUID STONE_LISTING = UUID.fromString("1a000000-0000-0000-0000-000000000001");
    private static final UUID INFINITE_LISTING = UUID.fromString("1a000000-0000-0000-0000-000000000002");
    private static final UUID FREE_LISTING = UUID.fromString("1a000000-0000-0000-0000-000000000003");
    private static final UUID EMPTY_LISTING = UUID.fromString("1a000000-0000-0000-0000-000000000004");
    private static final UUID STACK_LISTING = UUID.fromString("1a000000-0000-0000-0000-000000000005");
    private static final UUID MODDED_LISTING = UUID.fromString("1b000000-0000-0000-0000-000000000001");
    private static final ItemKey STONE = new ItemKey("minecraft:stone", "{count:1,id:\"minecraft:stone\"}", 3955);
    private static final ItemKey MODDED = new ItemKey("gone:widget", "{count:1,id:\"gone:widget\"}", 3955);

    @TempDir
    Path dir;

    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private EconomyConfig config = EconomyConfig.defaults();
    private final Map<LegacyComponent, LegacySource> sources = new EnumMap<>(LegacyComponent.class);
    private Path databaseFile;
    private DbExecutor db;
    private EconomyService economy;

    @BeforeEach
    void open() throws Exception {
        databaseFile = dir.resolve("simpleeconomy").resolve("economy.sqlite");
        db = DbExecutor.open(databaseFile, config.storage(), Runnable::run, clock);
        economy = new EconomyService(db, () -> config, clock);
        economy.start();
        for (LegacyComponent component : LegacyComponent.values()) {
            sources.put(component, new LegacySource.Missing(component));
        }
    }

    @AfterEach
    void close() {
        db.close();
    }

    private LegacyImportRunner runner() {
        return new LegacyImportRunner(db, economy, () -> config, clock, databaseFile, sources::get);
    }

    private void load(LegacyComponent component, LegacyData.ComponentData data) {
        sources.put(component, new LegacySource.Loaded(component, "sha-" + component.id(), data, 0, List.of()));
    }

    private void loadAll() {
        load(LegacyComponent.ECONOMY, new Balances(List.of(
                new Balance(ALICE, 123.45), new Balance(BOB, 0.1 + 0.2), new Balance(CAROL, 0.0))));
        load(LegacyComponent.PLAYERDATA, new PlayerData(List.of(ALICE, BOB, CAROL),
                List.of(new OfflineSales(ALICE, 2, 15.5))));
        Item stone = new Item(STONE, 1, "Stone", MarketCategory.BUILDING);
        Item stoneStack = new Item(STONE, 4, "Stone", MarketCategory.BUILDING);
        Item modded = new Item(MODDED, 1, "Unknown item", MarketCategory.MISC);
        Shop aliceShop = new Shop(ALICE_SHOP, ALICE, "Alice", "Alice's Stones", "rocks", 1_000L, true, List.of(
                new ShopItem(STONE_LISTING, Optional.of(stone), 2.5, 10, 3),
                new ShopItem(INFINITE_LISTING, Optional.of(stone), 1.0, ShopItem.INFINITE_STOCK, 7),
                new ShopItem(FREE_LISTING, Optional.of(stone), 0.0, 5, 0),
                new ShopItem(EMPTY_LISTING, Optional.empty(), 1.0, 5, 0)));
        Shop aliceSecond = new Shop(ALICE_SHOP_2, ALICE, "Alice", "Second", "", 2_000L, false, List.of(
                new ShopItem(STACK_LISTING, Optional.of(stoneStack), 10.0, 2, 1)));
        Shop bobShop = new Shop(BOB_SHOP, BOB, "Bob", "", "", 0L, false, List.of(
                new ShopItem(MODDED_LISTING, Optional.of(modded), 5.0, 1, 0)));
        load(LegacyComponent.SHOPS, new Shops(List.of(bobShop, aliceSecond, aliceShop), List.of(
                new Favorite(BOB, ALICE_SHOP_2), new Favorite(CAROL, BOB_SHOP),
                new Favorite(CAROL, UUID.fromString("5f000000-0000-0000-0000-000000000000")))));
        load(LegacyComponent.DAILY_REWARDS, new Dailies(List.of(
                new Daily(ALICE, 4, LocalDate.of(2026, 2, 1).toEpochDay()), new Daily(BOB, 0, 0))));
        load(LegacyComponent.TRANSACTIONS, new History(List.of(
                new HistoryLine(ALICE, "SALE", 25.0, "Sold Stone", 2_000L),
                new HistoryLine(ALICE, "PURCHASE", -12.345, "Bought Dirt", 1_000L),
                new HistoryLine(CAROL, "STARTING_BALANCE", 100.0, "Starting balance", 500L))));
    }

    private void assertLedgerConsistent() throws Exception {
        List<String> problems = db.readBlocking("verify", LedgerVerifier::verify);
        assertTrue(problems.isEmpty(), problems.toString());
    }

    private long count(String sql, Object... args) throws Exception {
        return db.readBlocking("count", connection -> {
            try (PreparedStatement select = connection.prepareStatement(sql)) {
                for (int i = 0; i < args.length; i++) {
                    select.setObject(i + 1, args[i]);
                }
                try (ResultSet rows = select.executeQuery()) {
                    rows.next();
                    return rows.getLong(1);
                }
            }
        });
    }

    private String text(String sql, Object... args) throws Exception {
        return db.readBlocking("text", connection -> {
            try (PreparedStatement select = connection.prepareStatement(sql)) {
                for (int i = 0; i < args.length; i++) {
                    select.setObject(i + 1, args[i]);
                }
                try (ResultSet rows = select.executeQuery()) {
                    return rows.next() ? rows.getString(1) : null;
                }
            }
        });
    }

    private List<Path> backups() throws IOException {
        try (Stream<Path> files = Files.list(databaseFile.getParent())) {
            return files.filter(file -> file.getFileName().toString().contains(".pre-legacy-")).toList();
        }
    }

    private static ComponentReport component(ImportReport report, LegacyComponent component) {
        return report.components().stream().filter(c -> c.component().equals(component.id())).findFirst().orElseThrow();
    }

    @Test
    void importsEveryComponentExactlyAndConsistently() throws Exception {
        loadAll();
        ImportReport report = runner().run(false).join();

        assertFalse(report.dryRun());
        assertEquals(List.of("economy", "playerdata", "shops", "daily_rewards", "transactions"),
                report.components().stream().map(ComponentReport::component).toList());
        assertEquals(new ComponentReport("economy", false, 3, 3, 0, 12_375), component(report, LegacyComponent.ECONOMY));
        assertEquals(12_345, economy.getBalance(ALICE));
        assertEquals(30, economy.getBalance(BOB));
        assertEquals(0, economy.getBalance(CAROL));
        assertEquals(3, count("SELECT COUNT(*) FROM accounts WHERE kind = 'PLAYER' AND starting_granted = 1"));
        assertEquals(1, count("SELECT COUNT(*) FROM ledger_tx WHERE idempotency_key = ? AND type = 'LEGACY_IMPORT'",
                "legacy:balance:" + ALICE));
        assertTrue(report.discrepancies().stream().anyMatch(line ->
                line.startsWith("[economy] balance of " + BOB + ": 0.30000000000000004 is not exact")), report.toString());

        assertEquals(new ComponentReport("playerdata", false, 4, 3, 1, 1_550), component(report, LegacyComponent.PLAYERDATA));
        assertTrue(report.discrepancies().stream().anyMatch(line -> line.contains("pending offline sales of " + ALICE)));

        assertEquals(1, count("SELECT COUNT(*) FROM shops WHERE owner_id = ?", ALICE.toString()));
        assertEquals(ALICE_SHOP.toString(), text("SELECT shop_id FROM shops WHERE owner_id = ?", ALICE.toString()));
        assertEquals("Bob's Shop", text("SELECT name FROM shops WHERE owner_id = ?", BOB.toString()));
        assertEquals("250", text("SELECT unit_price FROM listings WHERE listing_id = ?", STONE_LISTING.toString()));
        assertEquals("10", text("SELECT stock FROM listings WHERE listing_id = ?", STONE_LISTING.toString()));
        assertEquals("250", text("SELECT unit_price FROM listings WHERE listing_id = ?", STACK_LISTING.toString()));
        assertEquals("8", text("SELECT stock FROM listings WHERE listing_id = ?", STACK_LISTING.toString()));
        assertEquals("4", text("SELECT total_sold FROM listings WHERE listing_id = ?", STACK_LISTING.toString()));
        assertEquals(ALICE_SHOP.toString(), text("SELECT shop_id FROM listings WHERE listing_id = ?", STACK_LISTING.toString()));
        assertEquals(MODDED.snbt(), text("SELECT item_snbt FROM listings WHERE listing_id = ?", MODDED_LISTING.toString()));
        assertEquals("ADMIN", text("SELECT s.kind FROM listings l JOIN shops s ON s.shop_id = l.shop_id "
                + "WHERE l.listing_id = ?", INFINITE_LISTING.toString()));
        assertEquals(null, text("SELECT stock FROM listings WHERE listing_id = ?", INFINITE_LISTING.toString()));
        assertEquals(0, count("SELECT COUNT(*) FROM listings WHERE listing_id IN (?, ?)",
                FREE_LISTING.toString(), EMPTY_LISTING.toString()));
        assertEquals(5, count("SELECT quantity FROM inbox_items WHERE account_id = ? AND source = 'LEGACY_IMPORT' "
                + "AND source_ref = ? AND state = 'AVAILABLE'", ALICE.toString(), FREE_LISTING.toString()));
        assertEquals(2, count("SELECT COUNT(*) FROM favorite_shops"));
        assertEquals(1, count("SELECT COUNT(*) FROM favorite_shops WHERE account_id = ? AND shop_id = ?",
                BOB.toString(), ALICE_SHOP.toString()));
        ComponentReport shops = component(report, LegacyComponent.SHOPS);
        assertEquals(3 + 6 + 3, shops.records());
        assertEquals(10, shops.imported());
        assertEquals(2, shops.skipped());

        assertEquals("2026-02-01", text("SELECT last_claim_day FROM daily_rewards WHERE account_id = ?", ALICE.toString()));
        assertEquals(4, count("SELECT best_streak FROM daily_rewards WHERE account_id = ?", ALICE.toString()));
        assertEquals(new ComponentReport("daily_rewards", false, 2, 1, 1, 0), component(report, LegacyComponent.DAILY_REWARDS));

        assertEquals(new ComponentReport("transactions", false, 3, 3, 0, 2_500 - 1_234 + 10_000),
                component(report, LegacyComponent.TRANSACTIONS));
        assertEquals("PURCHASE", text("SELECT kind FROM legacy_history WHERE account_id = ? ORDER BY history_id LIMIT 1",
                ALICE.toString()));

        assertEquals(5, count("SELECT COUNT(*) FROM legacy_imports"));
        assertTrue(text("SELECT report FROM legacy_imports WHERE component = 'economy'").contains("\"totalMinor\":12375"));
        assertEquals(1, backups().size());
        assertLedgerConsistent();
    }

    @Test
    void secondRunImportsNothingAndTakesNoBackup() throws Exception {
        loadAll();
        runner().run(false).join();
        long ledgerRows = count("SELECT COUNT(*) FROM ledger_tx");
        long history = count("SELECT COUNT(*) FROM legacy_history");

        ImportReport again = runner().run(false).join();

        assertTrue(again.components().stream().allMatch(ComponentReport::alreadyImported), again.toString());
        assertTrue(again.components().stream().allMatch(c -> c.imported() == 0));
        assertEquals(ledgerRows, count("SELECT COUNT(*) FROM ledger_tx"));
        assertEquals(history, count("SELECT COUNT(*) FROM legacy_history"));
        assertEquals(12_345, economy.getBalance(ALICE));
        assertEquals(1, backups().size());
        assertLedgerConsistent();
    }

    @Test
    void changedSourceAfterImportIsReportedNotReimported() throws Exception {
        load(LegacyComponent.ECONOMY, new Balances(List.of(new Balance(ALICE, 1.0))));
        runner().run(false).join();
        sources.put(LegacyComponent.ECONOMY, new LegacySource.Loaded(LegacyComponent.ECONOMY, "other-sha",
                new Balances(List.of(new Balance(ALICE, 99.0))), 0, List.of()));

        ImportReport again = runner().run(true).join();

        assertTrue(component(again, LegacyComponent.ECONOMY).alreadyImported());
        assertTrue(again.discrepancies().stream().anyMatch(line -> line.contains("changed since it was imported")));
        assertEquals(100, economy.getBalance(ALICE));
    }

    @Test
    void dryRunReportsTheSameCountsAndWritesNothing() throws Exception {
        loadAll();
        ImportReport dry = runner().run(true).join();

        assertTrue(dry.dryRun());
        assertEquals(0, count("SELECT COUNT(*) FROM legacy_imports"));
        assertEquals(0, count("SELECT COUNT(*) FROM accounts WHERE kind = 'PLAYER'"));
        assertEquals(0, count("SELECT COUNT(*) FROM listings"));
        assertEquals(0, economy.getBalance(ALICE));
        assertTrue(economy.getAccountSnapshot(ALICE).isEmpty());
        assertTrue(backups().isEmpty());
        assertLedgerConsistent();

        ImportReport real = runner().run(false).join();
        assertEquals(real.components(), dry.components());
        assertEquals(real.discrepancies(), dry.discrepancies());
    }

    @Test
    void missingAndUnreadableFilesAreReportedAndImportableLater() throws Exception {
        sources.put(LegacyComponent.SHOPS, new LegacySource.Unreadable(LegacyComponent.SHOPS, "abc", "truncated"));
        ImportReport first = runner().run(false).join();

        assertEquals(0, count("SELECT COUNT(*) FROM legacy_imports"));
        assertTrue(backups().isEmpty());
        assertTrue(first.discrepancies().contains("[economy] simpleeconomy_economy.dat not found; nothing to import"));
        assertTrue(first.discrepancies().stream().anyMatch(line -> line.startsWith("[shops] simpleeconomy_shops.dat could not be read")));

        load(LegacyComponent.ECONOMY, new Balances(List.of(new Balance(ALICE, 5.0))));
        ImportReport second = runner().run(false).join();
        assertEquals(1, component(second, LegacyComponent.ECONOMY).imported());
        assertEquals(500, economy.getBalance(ALICE));
        assertEquals(1, backups().size());
    }

    @Test
    void existingV2StateIsKeptAndReported() throws Exception {
        economy.ensureAccount(ALICE, "Alice").join();
        long granted = economy.getBalance(ALICE);
        assertTrue(granted > 0);
        db.writeBlocking("seed daily", tx -> {
            try (PreparedStatement insert = tx.connection().prepareStatement(
                    "INSERT INTO daily_rewards (account_id, streak, best_streak, last_claim_day, total_claims, updated_at) "
                            + "VALUES (?, 2, 2, '2026-12-14', 2, 0)")) {
                insert.setString(1, ALICE.toString());
                insert.executeUpdate();
            }
            return null;
        });
        load(LegacyComponent.ECONOMY, new Balances(List.of(new Balance(ALICE, 10.0))));
        load(LegacyComponent.DAILY_REWARDS, new Dailies(List.of(new Daily(ALICE, 9, LocalDate.of(2026, 1, 1).toEpochDay()))));

        ImportReport report = runner().run(false).join();

        assertEquals(granted + 1_000, economy.getBalance(ALICE));
        assertEquals("Alice", text("SELECT name FROM accounts WHERE account_id = ?", ALICE.toString()));
        assertEquals(2, count("SELECT streak FROM daily_rewards WHERE account_id = ?", ALICE.toString()));
        assertTrue(report.discrepancies().stream().anyMatch(line -> line.contains("already received a v2 starting grant")));
        assertTrue(report.discrepancies().stream().anyMatch(line -> line.contains("already has v2 daily progress")));
        assertLedgerConsistent();
    }

    @Test
    void listingsBeyondTheSlotLimitGoToTheInbox() throws Exception {
        int capacity = config.market().baseSlots() + config.market().maxExtraSlots();
        Item stone = new Item(STONE, 1, "Stone", MarketCategory.BUILDING);
        List<ShopItem> items = new ArrayList<>(IntStream.range(0, capacity + 2)
                .mapToObj(i -> new ShopItem(LegacyImportWriter.derived("test", "item" + i), Optional.of(stone), 1.0, 3, 0))
                .toList());
        load(LegacyComponent.SHOPS, new Shops(List.of(new Shop(ALICE_SHOP, ALICE, "Alice", "Big", "", 1L, false, items)),
                List.of()));

        runner().run(false).join();

        assertEquals(capacity, count("SELECT COUNT(*) FROM listings WHERE shop_id = ? AND state = 'ACTIVE'",
                ALICE_SHOP.toString()));
        assertEquals(config.market().maxExtraSlots(), count("SELECT extra_slots FROM shops WHERE shop_id = ?",
                ALICE_SHOP.toString()));
        assertEquals(6, count("SELECT SUM(quantity) FROM inbox_items WHERE account_id = ?", ALICE.toString()));
        assertLedgerConsistent();
    }

    @Test
    void balanceAboveCapRollsBackTheComponentAndIsRetryableAfterRaisingTheCap() throws Exception {
        long max = config.accounts().maxBalance();
        load(LegacyComponent.ECONOMY, new Balances(List.of(
                new Balance(ALICE, max / 100.0 + 1), new Balance(BOB, 1.0), new Balance(CAROL, -5.0))));
        load(LegacyComponent.PLAYERDATA, new PlayerData(List.of(BOB), List.of()));
        ComponentReport blocked = new ComponentReport("economy", false, 3, 0, 3, 0);

        ImportReport dry = runner().run(true).join();
        ImportReport real = runner().run(false).join();

        for (ImportReport report : List.of(dry, real)) {
            assertEquals(blocked, component(report, LegacyComponent.ECONOMY), report.toString());
            assertTrue(report.discrepancies().stream().anyMatch(line ->
                    line.contains("balance of " + ALICE) && line.contains("LIMIT_EXCEEDED")), report.toString());
            assertTrue(report.discrepancies().stream().anyMatch(line ->
                    line.startsWith("[economy] simpleeconomy_economy.dat NOT imported")), report.toString());
            assertEquals(1, component(report, LegacyComponent.PLAYERDATA).imported());
        }
        assertEquals(dry.discrepancies(), real.discrepancies());
        assertEquals(0, count("SELECT COUNT(*) FROM legacy_imports WHERE component = 'economy'"));
        assertEquals(0, count("SELECT COUNT(*) FROM ledger_tx WHERE type = 'LEGACY_IMPORT'"));
        assertEquals(0, economy.getBalance(BOB));
        assertLedgerConsistent();

        AccountSettings accounts = config.accounts();
        config = new EconomyConfig(config.configVersion(), config.currency(), new AccountSettings(
                accounts.startingBalance(), Math.multiplyExact(max, 2), accounts.minPayAmount(), accounts.baltopSize(),
                accounts.historyPageSize()), config.market(), config.daily(), config.coinflip(), config.interest(),
                config.storage(), config.trade(), config.games());
        ImportReport retry = runner().run(false).join();

        assertEquals(new ComponentReport("economy", false, 3, 2, 1, max + 100 + 100),
                component(retry, LegacyComponent.ECONOMY));
        assertTrue(component(retry, LegacyComponent.PLAYERDATA).alreadyImported());
        assertEquals(max + 100, economy.getBalance(ALICE));
        assertEquals(100, economy.getBalance(BOB));
        assertEquals(1, count("SELECT COUNT(*) FROM legacy_imports WHERE component = 'economy'"));
        assertLedgerConsistent();
    }
}

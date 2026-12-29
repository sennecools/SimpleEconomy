package com.simpleeconomy.market;

import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.config.AccountSettings;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.config.MarketSettings;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.economy.LedgerVerifier;
import com.simpleeconomy.inventory.HandoffService;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class MarketTestKit implements AutoCloseable {

    static final Instant START = Instant.parse("2026-03-04T12:00:00Z");

    final AtomicReference<EconomyConfig> config = new AtomicReference<>(EconomyConfig.defaults());
    final Clock clock = Clock.fixed(START, ZoneOffset.UTC);
    final DbExecutor db;
    final EconomyService economy;
    final HandoffService handoffs;
    final List<MarketEvent> events = new CopyOnWriteArrayList<>();
    final MarketService market;

    MarketTestKit(Path dir) throws StorageException {
        this(dir, item -> false);
    }

    MarketTestKit(Path dir, Predicate<ItemKey> singleStack) throws StorageException {
        db = DbExecutor.open(dir.resolve("economy.sqlite"), config.get().storage(), Runnable::run, clock);
        economy = new EconomyService(db, config::get, clock);
        economy.start();
        handoffs = new HandoffService(db, Runnable::run, clock, event -> {});
        market = new MarketService(db, economy, handoffs, config::get, clock, events::add, singleStack);
        market.start();
    }

    void market(UnaryOperator<MarketSettings> change) {
        config.updateAndGet(c -> new EconomyConfig(c.configVersion(), c.currency(), c.accounts(), change.apply(c.market()),
                c.daily(), c.coinflip(), c.interest(), c.storage(), c.trade(), c.games()));
    }

    void maxBalance(long maxBalance) {
        config.updateAndGet(c -> new EconomyConfig(c.configVersion(), c.currency(), new AccountSettings(
                Math.min(c.accounts().startingBalance(), maxBalance), maxBalance, c.accounts().minPayAmount(),
                c.accounts().baltopSize(), c.accounts().historyPageSize()), c.market(), c.daily(), c.coinflip(),
                c.interest(), c.storage(), c.trade(), c.games()));
    }

    static MarketSettings with(MarketSettings m, int baseSlots, int maxExtraSlots, int maxFeatured, int maxOpenOrders,
            boolean ordersEnabled) {
        return new MarketSettings(m.salesTaxBps(), baseSlots, maxExtraSlots, m.extraSlotPrice(), m.featuredPrice(),
                m.featuredDurationSeconds(), maxFeatured, m.maxUnitPrice(), m.maxListingStock(), m.maxShopNameLength(),
                ordersEnabled, maxOpenOrders);
    }

    /** Creates the account a login would, without the starting grant. */
    void account(UUID player) throws StorageException {
        db.writeBlocking("test.account", tx -> {
            economy.ledger().ensureAccount(tx, player, Optional.empty());
            return null;
        });
    }

    void fund(UUID player, long amount) {
        TransactionResult result = economy.adminAdd(Optional.empty(), player, amount, UUID.randomUUID()).join();
        assertEquals(TransactionResult.Status.SUCCESS, result.status());
    }

    long balance(UUID account) {
        return economy.cache().get(account).map(snapshot -> snapshot.balance()).orElse(0L);
    }

    long system(UUID account) {
        return economy.cache().systemBalance(account);
    }

    long count(String sql, Object... args) throws StorageException {
        return db.readBlocking("test.count", c -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (int i = 0; i < args.length; i++) {
                    ps.setObject(i + 1, args[i] instanceof UUID id ? id.toString() : args[i]);
                }
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getLong(1);
                }
            }
        });
    }

    /** Units of {@code item} held in listings plus unclaimed inbox rows. */
    long unitsInStorage(ItemKey item) throws StorageException {
        return count("SELECT COALESCE(SUM(stock), 0) FROM listings WHERE item_snbt = ? AND stock IS NOT NULL", item.snbt())
                + count("SELECT COALESCE(SUM(quantity), 0) FROM inbox_items WHERE item_snbt = ? AND state <> 'CLAIMED'",
                        item.snbt());
    }

    long inbox(UUID account, String source) throws StorageException {
        return count("SELECT COALESCE(SUM(quantity), 0) FROM inbox_items WHERE account_id = ? AND source = ? "
                + "AND state = 'AVAILABLE'", account, source);
    }

    /** Copies the database with its write-ahead log, as a crash at this moment would leave them. */
    static Path copyDatabase(Path from, Path to) throws IOException {
        Files.createDirectories(to);
        try (Stream<Path> files = Files.list(from)) {
            for (Path file : files.filter(file -> file.getFileName().toString().matches("economy\\.sqlite(-wal)?")).toList()) {
                Files.copy(file, to.resolve(file.getFileName()));
            }
        }
        return to;
    }

    void assertLedgerConsistent() throws StorageException {
        assertEquals(List.of(), db.readBlocking("test.verify", LedgerVerifier::verify));
    }

    @Override
    public void close() {
        db.close();
    }
}

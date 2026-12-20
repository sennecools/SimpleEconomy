package com.simpleeconomy.rewards;

import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.economy.LedgerVerifier;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class RewardsTestKit implements AutoCloseable {

    final MutableClock clock;
    final AtomicReference<EconomyConfig> config = new AtomicReference<>(EconomyConfig.defaults());
    final DbExecutor db;
    final EconomyService economy;

    RewardsTestKit(Path dir, Instant start) throws StorageException {
        clock = new MutableClock(start);
        db = DbExecutor.open(dir.resolve("economy.sqlite"), config.get().storage(), Runnable::run, clock);
        economy = new EconomyService(db, config::get, clock);
        economy.start();
    }

    void configure(UnaryOperator<EconomyConfig> change) {
        config.updateAndGet(change);
    }

    void fund(UUID player, long amount) {
        TransactionResult result = economy.adminAdd(Optional.empty(), player, amount, UUID.randomUUID()).join();
        assertEquals(TransactionResult.Status.SUCCESS, result.status(), "funding " + player);
    }

    void take(UUID player, long amount) {
        TransactionResult result = economy.adminRemove(Optional.empty(), player, amount, UUID.randomUUID()).join();
        assertEquals(TransactionResult.Status.SUCCESS, result.status(), "withdrawing from " + player);
    }

    void activity(UUID player) {
        String key = UUID.randomUUID().toString();
        TransactionResult deposit = economy.deposit(player, 1, "test activity", "dep-" + key).join();
        assertEquals(TransactionResult.Status.SUCCESS, deposit.status(), "deposit activity " + player);
        TransactionResult withdraw = economy.withdraw(player, 1, "test activity", "wd-" + key).join();
        assertEquals(TransactionResult.Status.SUCCESS, withdraw.status(), "withdraw activity " + player);
    }

    long balance(UUID player) {
        return economy.cache().get(player).map(snapshot -> snapshot.balance()).orElse(0L);
    }

    long systemBalance(UUID account) {
        return economy.cache().systemBalance(account);
    }

    long count(String sql, Object... args) throws StorageException {
        return db.readBlocking("test.count", connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int i = 0; i < args.length; i++) {
                    statement.setObject(i + 1, args[i] instanceof UUID id ? id.toString() : args[i]);
                }
                try (ResultSet row = statement.executeQuery()) {
                    row.next();
                    return row.getLong(1);
                }
            }
        });
    }

    String text(String sql, Object... args) throws StorageException {
        return db.readBlocking("test.text", connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int i = 0; i < args.length; i++) {
                    statement.setObject(i + 1, args[i] instanceof UUID id ? id.toString() : args[i]);
                }
                try (ResultSet row = statement.executeQuery()) {
                    return row.next() ? row.getString(1) : null;
                }
            }
        });
    }

    void assertLedgerConsistent() throws StorageException {
        List<String> problems = db.readBlocking("test.verify", LedgerVerifier::verify);
        assertEquals(List.of(), problems);
    }

    @Override
    public void close() {
        db.close();
    }

    static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now;

        MutableClock(Instant start) {
            now = new AtomicReference<>(start);
        }

        void set(Instant instant) {
            now.set(instant);
        }

        void advance(Duration duration) {
            now.updateAndGet(instant -> instant.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now.get(), zone);
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }
}

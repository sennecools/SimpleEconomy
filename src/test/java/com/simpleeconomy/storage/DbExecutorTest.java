package com.simpleeconomy.storage;

import static com.simpleeconomy.storage.StorageTestSupport.CLOCK;
import static com.simpleeconomy.storage.StorageTestSupport.await;
import static com.simpleeconomy.storage.StorageTestSupport.count;
import static com.simpleeconomy.storage.StorageTestSupport.exec;
import static com.simpleeconomy.storage.StorageTestSupport.failure;
import static com.simpleeconomy.storage.StorageTestSupport.raw;
import static com.simpleeconomy.storage.StorageTestSupport.settings;
import static com.simpleeconomy.storage.StorageTestSupport.string;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteErrorCode;
import org.sqlite.SQLiteException;

class DbExecutorTest {
    private static final String ACCOUNT = "11111111-1111-1111-1111-111111111111";

    @TempDir
    Path dir;
    Path file;
    DbExecutor db;

    @BeforeEach
    void open() throws Exception {
        file = dir.resolve("world/data/simpleeconomy/economy.sqlite");
        db = DbExecutor.open(file, settings(), Runnable::run, CLOCK);
    }

    @AfterEach
    void close() {
        db.shutdown(Duration.ofSeconds(10));
    }

    private static TxWork<Integer> insertAccount(String id, long balance) {
        return tx -> {
            try (var insert = tx.connection().prepareStatement(
                    "INSERT INTO accounts(account_id, kind, balance, created_at, updated_at) VALUES (?, 'PLAYER', ?, ?, ?)")) {
                insert.setString(1, id);
                insert.setLong(2, balance);
                insert.setLong(3, tx.now());
                insert.setLong(4, tx.now());
                return insert.executeUpdate();
            }
        };
    }

    private long accounts() throws Exception {
        return db.readBlocking("test.count", c -> count(c, "SELECT COUNT(*) FROM accounts"));
    }

    private static String uuid(int n) {
        return String.format("00000000-0000-0000-0000-%012d", n);
    }

    @Test
    void createsDirectoriesAndConfiguresBothConnections() throws Exception {
        assertTrue(Files.isRegularFile(file));
        assertEquals(DbExecutor.State.OPEN, db.state());
        List<String> expected = List.of("wal", "1", "2", "5000");
        ReadWork<List<String>> pragmas = c -> List.of(string(c, "PRAGMA journal_mode"),
                string(c, "PRAGMA foreign_keys"), string(c, "PRAGMA synchronous"), string(c, "PRAGMA busy_timeout"));
        assertEquals(expected, db.writeBlocking("test.pragmas", tx -> pragmas.run(tx.connection())));
        assertEquals(expected, db.readBlocking("test.pragmas", pragmas));
    }

    @Test
    void commitsAndRunsHooksInOrderBeforeCallbackCompletion() throws Exception {
        db.shutdown(Duration.ofSeconds(5));
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        Executor callbacks = runnable -> {
            events.add("callback");
            runnable.run();
        };
        db = DbExecutor.open(file, settings(), callbacks, CLOCK);
        CompletableFuture<Long> future = db.write("test.hooks", tx -> {
            assertEquals(CLOCK.millis(), tx.now());
            insertAccount(ACCOUNT, 5).run(tx);
            tx.afterCommit(() -> events.add("hook1"));
            tx.afterCommit(() -> events.add("hook2"));
            return tx.now();
        }).thenApply(now -> {
            events.add("completed");
            return now;
        });
        assertEquals(CLOCK.millis(), await(future));
        assertEquals(List.of("hook1", "hook2", "callback", "completed"), events);
        assertEquals(1, accounts());
    }

    @Test
    void rollbackOnlyDiscardsWritesAndHooksButReturnsValue() throws Exception {
        List<String> hooks = new ArrayList<>();
        String value = await(db.write("test.rollbackOnly", tx -> {
            insertAccount(ACCOUNT, 5).run(tx);
            tx.afterCommit(() -> hooks.add("ran"));
            tx.setRollbackOnly();
            return "rejected";
        }));
        assertEquals("rejected", value);
        assertEquals(0, accounts());
        assertTrue(hooks.isEmpty());
        assertEquals(DbExecutor.State.OPEN, db.state());
    }

    @Test
    void sqlExceptionRollsBackAndFailsWithStorageException() throws Exception {
        Throwable error = failure(db.write("test.constraint", tx -> {
            insertAccount(ACCOUNT, 5).run(tx);
            return insertAccount(uuid(2), -1).run(tx);
        }));
        assertInstanceOf(StorageException.class, error);
        assertInstanceOf(SQLException.class, error.getCause());
        assertEquals(0, accounts());
        assertEquals(DbExecutor.State.OPEN, db.state());
        assertEquals(1, await(db.write("test.after", insertAccount(ACCOUNT, 5))));
    }

    @Test
    void runtimeExceptionRollsBackAndIsRethrownWithoutFailingStorage() throws Exception {
        IllegalStateException bug = new IllegalStateException("bug");
        Throwable error = failure(db.write("test.bug", tx -> {
            insertAccount(ACCOUNT, 5).run(tx);
            throw bug;
        }));
        assertSame(bug, error);
        assertEquals(0, accounts());
        assertEquals(DbExecutor.State.OPEN, db.state());
    }

    @Test
    void fatalSqliteErrorFailsClosedButKeepsReads() throws Exception {
        await(db.write("test.seed", insertAccount(ACCOUNT, 5)));
        Throwable error = failure(db.write("test.ioerr", tx -> {
            throw new SQLiteException("disk I/O error", SQLiteErrorCode.SQLITE_IOERR_WRITE);
        }));
        assertInstanceOf(StorageException.class, error);
        assertEquals(DbExecutor.State.FAILED, db.state());
        StorageRejectedException rejected = assertInstanceOf(StorageRejectedException.class,
                failure(db.write("test.later", insertAccount(uuid(2), 1))));
        assertEquals(StorageRejectedException.Reason.UNAVAILABLE, rejected.reason());
        assertThrows(StorageRejectedException.class, () -> db.writeBlocking("test.later", insertAccount(uuid(3), 1)));
        assertEquals(1, accounts());
        assertEquals(DbExecutor.State.FAILED, db.metrics().state());
    }

    @Test
    void nonFatalSqliteErrorsDoNotFailStorage() {
        failure(db.write("test.busy", tx -> {
            throw new SQLiteException("busy", SQLiteErrorCode.SQLITE_BUSY);
        }));
        failure(db.write("test.constraint", tx -> {
            throw new SQLiteException("constraint", SQLiteErrorCode.SQLITE_CONSTRAINT_CHECK);
        }));
        assertEquals(DbExecutor.State.OPEN, db.state());
    }

    @Test
    void failingAfterCommitHookFailsClosedButCompletesWithCommittedValue() throws Exception {
        List<String> hooks = new ArrayList<>();
        Integer value = await(db.write("test.hook", tx -> {
            tx.afterCommit(() -> {
                throw new IllegalStateException("cache bug");
            });
            tx.afterCommit(() -> hooks.add("second"));
            return insertAccount(ACCOUNT, 5).run(tx);
        }));
        assertEquals(1, value);
        assertEquals(List.of("second"), hooks);
        assertEquals(DbExecutor.State.FAILED, db.state());
        assertEquals(1, accounts());
        assertInstanceOf(StorageRejectedException.class, failure(db.write("test.later", insertAccount(uuid(2), 1))));
    }

    @Test
    void fullWriteQueueRejectsBusyImmediately() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Boolean> blocker = db.write("test.block", tx -> {
            started.countDown();
            try {
                return release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        assertTrue(started.await(10, TimeUnit.SECONDS));
        List<CompletableFuture<Integer>> queued = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            queued.add(db.write("test.fill", insertAccount(uuid(100 + i), 1)));
        }
        CompletableFuture<Integer> overflow = db.write("test.overflow", insertAccount(uuid(999), 1));
        assertTrue(overflow.isCompletedExceptionally());
        StorageRejectedException busy = assertInstanceOf(StorageRejectedException.class, failure(overflow));
        assertEquals(StorageRejectedException.Reason.BUSY, busy.reason());
        DbMetrics metrics = db.metrics();
        assertEquals(16, metrics.queueDepth());
        assertEquals(16, metrics.queueCapacity());
        assertEquals(1, metrics.rejected());
        release.countDown();
        assertTrue(await(blocker));
        for (CompletableFuture<Integer> future : queued) {
            assertEquals(1, await(future));
        }
        assertEquals(16, accounts());
        metrics = db.metrics();
        assertEquals(17, metrics.submitted());
        assertEquals(17, metrics.completed());
        assertEquals(0, metrics.failed());
        assertTrue(metrics.maxLatencyMicros() >= metrics.lastLatencyMicros());
        assertTrue(metrics.maxLatencyMicros() > 0);
    }

    @Test
    void readsNeverSeeUncommittedWrites() throws Exception {
        CountDownLatch inserted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Integer> write = db.write("test.slow", tx -> {
            int rows = insertAccount(ACCOUNT, 5).run(tx);
            inserted.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return rows;
        });
        assertTrue(inserted.await(10, TimeUnit.SECONDS));
        assertEquals(0, accounts());
        release.countDown();
        assertEquals(1, await(write));
        assertEquals(1, accounts());
    }

    @Test
    void readerConnectionIsReadOnlyAndManaged() throws Exception {
        Throwable error = failure(db.read("test.sneakyWrite", c -> {
            exec(c, "INSERT INTO meta(key, value) VALUES ('x', 'y')");
            return null;
        }));
        assertInstanceOf(StorageException.class, error);
        assertEquals(DbExecutor.State.OPEN, db.state());
        assertInstanceOf(IllegalStateException.class, failure(db.read("test.close", c -> {
            c.close();
            return null;
        })));
        assertEquals(0L, db.<Long>readBlocking("test.count", c -> count(c, "SELECT COUNT(*) FROM meta WHERE key = 'x'")));
        Connection leaked = db.readBlocking("test.leak", c -> c);
        assertThrows(IllegalStateException.class, () -> leaked.createStatement());
    }

    @Test
    void transactionConnectionIsGuarded() throws Exception {
        assertInstanceOf(IllegalStateException.class, failure(db.write("test.commit", tx -> {
            tx.connection().commit();
            return null;
        })));
        assertInstanceOf(IllegalStateException.class, failure(db.write("test.autocommit", tx -> {
            tx.connection().setAutoCommit(false);
            return null;
        })));
        AtomicReference<Tx> leaked = new AtomicReference<>();
        await(db.write("test.leak", tx -> {
            leaked.set(tx);
            return null;
        }));
        assertThrows(IllegalStateException.class, () -> leaked.get().connection());
        assertThrows(IllegalStateException.class, () -> leaked.get().afterCommit(() -> { }));
        assertEquals(DbExecutor.State.OPEN, db.state());
    }

    @Test
    void blockingCallsSurfaceErrorsAndRefuseSelfDeadlock() throws Exception {
        assertEquals(1, db.writeBlocking("test.blocking", insertAccount(ACCOUNT, 5)));
        StorageException error = assertThrows(StorageException.class,
                () -> db.writeBlocking("test.duplicate", insertAccount(ACCOUNT, 5)));
        assertInstanceOf(SQLException.class, error.getCause());
        assertInstanceOf(IllegalStateException.class, failure(db.write("test.nested",
                tx -> {
                    try {
                        return db.writeBlocking("test.inner", insertAccount(uuid(2), 1));
                    } catch (StorageException e) {
                        throw new SQLException(e);
                    }
                })));
        assertEquals(1, accounts());
    }

    @Test
    void ledgerTablesAreAppendOnlyAndConstraintsAreEnforced() throws Exception {
        db.writeBlocking("test.seed", tx -> {
            insertAccount(ACCOUNT, 5).run(tx);
            exec(tx.connection(), "INSERT INTO ledger_tx(tx_id, type, idempotency_key, request_hash, reason, created_at) "
                    + "VALUES ('" + uuid(50) + "', 'DEPOSIT', 'api:k', 'h', 'r', 1)");
            exec(tx.connection(), "INSERT INTO ledger_entry(tx_seq, account_id, delta, balance_after) "
                    + "VALUES (1, '" + ACCOUNT + "', 5, 5)");
            return null;
        });
        for (String sql : List.of("UPDATE ledger_tx SET reason = 'x'", "DELETE FROM ledger_tx",
                "UPDATE ledger_entry SET delta = 7", "DELETE FROM ledger_entry")) {
            StorageException error = assertThrows(StorageException.class, () -> db.writeBlocking("test.tamper", tx -> {
                exec(tx.connection(), sql);
                return null;
            }), sql);
            assertTrue(error.getMessage().contains("ledger is append-only"), error.getMessage());
        }
        StorageException foreignKey = assertThrows(StorageException.class, () -> db.writeBlocking("test.fk", tx -> {
            exec(tx.connection(), "INSERT INTO ledger_entry(tx_seq, account_id, delta, balance_after) "
                    + "VALUES (1, '" + uuid(77) + "', 5, 5)");
            return null;
        }));
        assertTrue(foreignKey.getMessage().contains("FOREIGN KEY"), foreignKey.getMessage());
        StorageException strict = assertThrows(StorageException.class, () -> db.writeBlocking("test.strict", tx -> {
            exec(tx.connection(), "INSERT INTO accounts(account_id, kind, balance, created_at, updated_at) "
                    + "VALUES ('" + uuid(78) + "', 'PLAYER', 'lots', 1, 1)");
            return null;
        }));
        assertTrue(strict.getMessage().contains("STRICT"), strict.getMessage());
        assertEquals(DbExecutor.State.OPEN, db.state());
        assertEquals(1L, db.<Long>readBlocking("test.count", c -> count(c, "SELECT COUNT(*) FROM ledger_entry")));
    }

    @Test
    void backupWritesConsistentCopyAndFailureLeavesStorageOpen() throws Exception {
        await(db.write("test.seed", insertAccount(ACCOUNT, 5)));
        Path target = dir.resolve("backups/nested/copy.sqlite");
        assertEquals(target.toAbsolutePath(), await(db.backup(target)));
        try (Connection copy = raw(target)) {
            assertEquals(1, count(copy, "SELECT COUNT(*) FROM accounts"));
            assertEquals(Migrations.ALL.size(), count(copy, "SELECT MAX(version) FROM schema_migrations"));
        }
        assertInstanceOf(StorageException.class, failure(db.backup(target)));
        assertEquals(DbExecutor.State.OPEN, db.state());
    }

    @Test
    void shutdownDrainsQueuedWorkCheckpointsAndRejectsAfterwards() throws Exception {
        List<CompletableFuture<Integer>> futures = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            futures.add(db.write("test.drain", insertAccount(uuid(i), 1)));
        }
        CompletableFuture<Long> queuedRead = db.read("test.read", c -> count(c, "SELECT COUNT(*) FROM meta"));
        assertTrue(db.shutdown(Duration.ofSeconds(10)));
        assertEquals(DbExecutor.State.CLOSED, db.state());
        for (CompletableFuture<Integer> future : futures) {
            assertEquals(1, future.getNow(-1));
        }
        assertEquals(1L, queuedRead.getNow(-1L));
        Path wal = file.resolveSibling(file.getFileName() + "-wal");
        assertTrue(Files.notExists(wal) || Files.size(wal) == 0, "WAL not truncated");
        for (CompletableFuture<?> rejected : List.of(db.write("test.late", insertAccount(ACCOUNT, 1)),
                db.read("test.late", c -> null), db.backup(dir.resolve("late.bak")))) {
            StorageRejectedException error = assertInstanceOf(StorageRejectedException.class, failure(rejected));
            assertEquals(StorageRejectedException.Reason.UNAVAILABLE, error.reason());
        }
        assertTrue(db.shutdown(Duration.ofSeconds(1)));
        db = DbExecutor.open(file, settings(), Runnable::run, CLOCK);
        assertEquals(10, accounts());
    }

    @Test
    void shutdownTimeoutAbandonsQueuedWork() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Integer> running = db.write("test.block", tx -> {
            started.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return insertAccount(ACCOUNT, 5).run(tx);
        });
        assertTrue(started.await(10, TimeUnit.SECONDS));
        List<CompletableFuture<Integer>> queued = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            queued.add(db.write("test.queued", insertAccount(uuid(i), 1)));
        }
        assertFalse(db.shutdown(Duration.ofMillis(50)));
        assertEquals(DbExecutor.State.CLOSING, db.state());
        for (CompletableFuture<Integer> future : queued) {
            StorageRejectedException error = assertInstanceOf(StorageRejectedException.class, failure(future));
            assertEquals(StorageRejectedException.Reason.UNAVAILABLE, error.reason());
        }
        release.countDown();
        assertEquals(1, await(running));
        assertTrue(db.shutdown(Duration.ofSeconds(10)));
        assertEquals(DbExecutor.State.CLOSED, db.state());
        assertEquals(3, db.metrics().failed());
        db = DbExecutor.open(file, settings(), Runnable::run, CLOCK);
        assertEquals(1, accounts());
    }
}

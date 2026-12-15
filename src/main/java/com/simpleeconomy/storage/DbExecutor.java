package com.simpleeconomy.storage;

import com.simpleeconomy.config.StorageSettings;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DbExecutor implements AutoCloseable {
    public enum State { OPEN, FAILED, CLOSING, CLOSED }

    private static final Logger LOG = LoggerFactory.getLogger(DbExecutor.class);
    private static final Set<Integer> FATAL_RESULT_CODES = Set.of(8, 10, 11, 13, 14, 15, 26);
    private static final int SQLITE_READONLY = 8;
    private static final int SQLITE_OPEN_READONLY = 1;
    private static final Set<String> MANAGED_METHODS = Set.of("commit", "setAutoCommit", "close", "abort",
            "setReadOnly", "setTransactionIsolation", "unwrap");
    private static final Job<Void> POISON = new Job<>("poison", null, null, true);

    private final Path databaseFile;
    private final StorageSettings settings;
    private final Executor callbackExecutor;
    private final Clock clock;
    private final Connection writeConnection;
    private final Connection readConnection;
    private final Connection guardedReadConnection;
    private final ArrayBlockingQueue<Job<?>> writeQueue;
    private final ArrayBlockingQueue<Job<?>> readQueue;
    private final Thread writerThread;
    private final Thread readerThread;
    private final AtomicReference<State> state = new AtomicReference<>(State.OPEN);
    private final ReentrantReadWriteLock admission = new ReentrantReadWriteLock();
    private final Object shutdownLock = new Object();
    private final AtomicInteger liveWorkers = new AtomicInteger(2);
    private final LongAdder submitted = new LongAdder();
    private final LongAdder completed = new LongAdder();
    private final LongAdder rejected = new LongAdder();
    private final LongAdder failedCount = new LongAdder();
    private final AtomicLong lastLatencyMicros = new AtomicLong();
    private final AtomicLong maxLatencyMicros = new AtomicLong();
    private volatile boolean failed;
    private volatile boolean closing;
    private volatile long shutdownDeadlineNanos;
    private volatile boolean writerClosedCleanly;

    private DbExecutor(Path databaseFile, StorageSettings settings, Executor callbackExecutor, Clock clock,
            Connection writeConnection, Connection readConnection) {
        this.databaseFile = databaseFile;
        this.settings = settings;
        this.callbackExecutor = callbackExecutor;
        this.clock = clock;
        this.writeConnection = writeConnection;
        this.readConnection = readConnection;
        this.writeQueue = new ArrayBlockingQueue<>(settings.writerQueueCapacity());
        this.readQueue = new ArrayBlockingQueue<>(settings.readerQueueCapacity());
        this.writerThread = new Thread(() -> workerLoop(writeQueue, true), "SimpleEconomy-DB-Writer");
        this.readerThread = new Thread(() -> workerLoop(readQueue, false), "SimpleEconomy-DB-Reader");
        this.guardedReadConnection = guard(readConnection, () -> Thread.currentThread() == readerThread);
        writerThread.setDaemon(true);
        readerThread.setDaemon(true);
    }

    public static DbExecutor open(Path databaseFile, StorageSettings settings, Executor callbackExecutor, Clock clock)
            throws StorageException {
        return open(databaseFile, settings, callbackExecutor, clock, Migrations.ALL);
    }

    static DbExecutor open(Path databaseFile, StorageSettings settings, Executor callbackExecutor, Clock clock,
            List<Migration> migrations) throws StorageException {
        Objects.requireNonNull(databaseFile, "databaseFile");
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(callbackExecutor, "callbackExecutor");
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(migrations, "migrations");
        Path file = databaseFile.toAbsolutePath().normalize();
        try {
            Files.createDirectories(file.getParent());
        } catch (IOException e) {
            throw new StorageException("cannot create storage directory " + file.getParent(), e);
        }
        Connection writer = null;
        Connection reader = null;
        try {
            writer = connect(file, false, settings.busyTimeoutMillis());
            MigrationRunner.migrate(writer, file, migrations, settings.backupsToKeep(), clock);
            reader = connect(file, true, settings.busyTimeoutMillis());
            DbExecutor executor = new DbExecutor(file, settings, callbackExecutor, clock, writer, reader);
            executor.writerThread.start();
            executor.readerThread.start();
            LOG.info("Opened storage {}", file);
            return executor;
        } catch (SQLException e) {
            closeQuietly(reader);
            closeQuietly(writer);
            throw new StorageException("cannot open storage " + file + ": " + e.getMessage(), e);
        } catch (StorageException | RuntimeException e) {
            closeQuietly(reader);
            closeQuietly(writer);
            throw e;
        }
    }

    public <T> CompletableFuture<T> write(String operation, TxWork<T> work) {
        return submit(true, new Job<>(Objects.requireNonNull(operation, "operation"),
                Objects.requireNonNull(work, "work"), null, false));
    }

    public <T> CompletableFuture<T> read(String operation, ReadWork<T> work) {
        return submit(false, new Job<>(Objects.requireNonNull(operation, "operation"), null,
                Objects.requireNonNull(work, "work"), false));
    }

    public <T> T writeBlocking(String operation, TxWork<T> work) throws StorageException {
        refuseFromWorker();
        return await(submit(true, new Job<>(Objects.requireNonNull(operation, "operation"),
                Objects.requireNonNull(work, "work"), null, true)));
    }

    public <T> T readBlocking(String operation, ReadWork<T> work) throws StorageException {
        refuseFromWorker();
        return await(submit(false, new Job<>(Objects.requireNonNull(operation, "operation"), null,
                Objects.requireNonNull(work, "work"), true)));
    }

    public CompletableFuture<Path> backup(Path target) {
        Path output = Objects.requireNonNull(target, "target").toAbsolutePath().normalize();
        return submit(true, new Job<Path>("storage.backup", null, connection -> {
            try {
                Files.createDirectories(output.getParent());
            } catch (IOException e) {
                throw new SQLException("cannot create backup directory " + output.getParent(), e);
            }
            MigrationRunner.vacuumInto(connection, output);
            return output;
        }, false));
    }

    public DbMetrics metrics() {
        return new DbMetrics(state(), writeQueue.size(), settings.writerQueueCapacity(), submitted.sum(),
                completed.sum(), rejected.sum(), failedCount.sum(), lastLatencyMicros.get(), maxLatencyMicros.get());
    }

    public State state() {
        return state.get();
    }

    public boolean shutdown(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        refuseFromWorker();
        long deadline = System.nanoTime() + Math.max(0, timeout.toNanos());
        synchronized (shutdownLock) {
            beginClosing(deadline);
            boolean drained = join(readerThread, deadline) && join(writerThread, deadline);
            if (!drained) {
                int abandoned = abandonQueued();
                LOG.warn("Storage shutdown timed out after {}; abandoned {} queued operations", timeout, abandoned);
                return false;
            }
            return writerClosedCleanly;
        }
    }

    @Override
    public void close() {
        shutdown(Duration.ofSeconds(settings.shutdownTimeoutSeconds()));
    }

    private <T> CompletableFuture<T> submit(boolean write, Job<T> job) {
        admission.readLock().lock();
        try {
            State current = state.get();
            boolean accepting = write ? current == State.OPEN : current == State.OPEN || current == State.FAILED;
            if (!accepting) {
                return reject(write, StorageRejectedException.Reason.UNAVAILABLE,
                        "storage is " + current + "; rejected " + job.operation);
            }
            if (!(write ? writeQueue : readQueue).offer(job)) {
                return reject(write, StorageRejectedException.Reason.BUSY,
                        (write ? "write" : "read") + " queue is full; rejected " + job.operation);
            }
            if (write) {
                submitted.increment();
            }
            return job.future;
        } finally {
            admission.readLock().unlock();
        }
    }

    private <T> CompletableFuture<T> reject(boolean write, StorageRejectedException.Reason reason, String message) {
        if (write) {
            rejected.increment();
        }
        return CompletableFuture.failedFuture(new StorageRejectedException(reason, message));
    }

    private void workerLoop(ArrayBlockingQueue<Job<?>> queue, boolean write) {
        try {
            while (true) {
                Job<?> job;
                try {
                    job = queue.take();
                } catch (InterruptedException e) {
                    if (closing) {
                        break;
                    }
                    continue;
                }
                if (job == POISON) {
                    break;
                }
                try {
                    if (write) {
                        runWrite(job);
                    } else {
                        runRead(job);
                    }
                } catch (Throwable t) {
                    LOG.error("Storage worker failed while running {}", job.operation, t);
                    markFailed("internal error in " + job.operation);
                    finish(job, write, null, t);
                }
                if (closing && queue.isEmpty()) {
                    break;
                }
            }
        } finally {
            if (write) {
                awaitReaderExit();
                writerClosedCleanly = checkpointAndClose();
            } else {
                closeQuietly(readConnection);
            }
            failRemaining(queue, write);
            if (liveWorkers.decrementAndGet() == 0) {
                state.set(State.CLOSED);
                LOG.info("Closed storage {}", databaseFile);
            }
        }
    }

    private <T> void runWrite(Job<T> job) {
        if (failed) {
            finish(job, true, null, new StorageRejectedException(StorageRejectedException.Reason.UNAVAILABLE,
                    "storage failed; rejected " + job.operation));
            return;
        }
        if (job.txWork == null) {
            runPlainWrite(job);
            return;
        }
        long now = clock.millis();
        try {
            execute(writeConnection, "BEGIN IMMEDIATE");
        } catch (SQLException e) {
            finish(job, true, null, sqlFailure(job.operation, e, true));
            return;
        }
        TxImpl tx = new TxImpl(now);
        T value;
        try {
            value = job.txWork.run(tx);
        } catch (SQLException e) {
            tx.end();
            rollback(job.operation, e);
            finish(job, true, null, sqlFailure(job.operation, e, true));
            return;
        } catch (RuntimeException e) {
            tx.end();
            rollback(job.operation, e);
            finish(job, true, null, e);
            return;
        } catch (Error e) {
            tx.end();
            rollback(job.operation, e);
            LOG.error("Storage operation {} threw an error", job.operation, e);
            markFailed(job.operation + " threw " + e);
            finish(job, true, null, e);
            return;
        }
        tx.end();
        if (tx.rollbackOnly) {
            rollback(job.operation, null);
            finish(job, true, value, null);
            return;
        }
        try {
            execute(writeConnection, "COMMIT");
        } catch (SQLException e) {
            rollback(job.operation, e);
            finish(job, true, null, sqlFailure(job.operation, e, true));
            return;
        }
        for (Runnable hook : tx.hooks) {
            try {
                hook.run();
            } catch (Throwable t) {
                LOG.error("afterCommit hook of {} failed; caches are no longer trustworthy", job.operation, t);
                markFailed("afterCommit hook of " + job.operation + " failed");
            }
        }
        finish(job, true, value, null);
    }

    private <T> void runPlainWrite(Job<T> job) {
        try {
            finish(job, true, job.plainWork.run(writeConnection), null);
        } catch (SQLException e) {
            // Plain writes are backups: a bad target path must not fail the live database closed.
            finish(job, true, null, sqlFailure(job.operation, e, false));
        } catch (RuntimeException e) {
            finish(job, true, null, e);
        }
    }

    private <T> void runRead(Job<T> job) {
        try {
            finish(job, false, job.plainWork.run(guardedReadConnection), null);
        } catch (SQLException e) {
            finish(job, false, null, sqlFailure(job.operation, e, resultCode(e) != SQLITE_READONLY));
        } catch (RuntimeException e) {
            finish(job, false, null, e);
        }
    }

    private StorageException sqlFailure(String operation, SQLException e, boolean classify) {
        if (classify && isFatal(e)) {
            LOG.error("Storage operation {} hit a fatal SQLite error; failing closed", operation, e);
            markFailed(operation + ": " + e.getMessage());
        }
        return new StorageException(operation + " failed: " + e.getMessage(), e);
    }

    private void rollback(String operation, Throwable cause) {
        try {
            execute(writeConnection, "ROLLBACK");
        } catch (SQLException e) {
            if (e.getMessage() != null && e.getMessage().contains("no transaction is active")) {
                return;
            }
            if (cause != null) {
                cause.addSuppressed(e);
            }
            LOG.error("Rollback of {} failed; connection state unknown", operation, e);
            markFailed("rollback of " + operation + " failed");
        }
    }

    private void markFailed(String why) {
        failed = true;
        if (state.compareAndSet(State.OPEN, State.FAILED)) {
            LOG.error("Storage {} is now FAILED ({}); writes are rejected until restart", databaseFile, why);
        }
    }

    private <T> void finish(Job<T> job, boolean write, T value, Throwable error) {
        long micros = (System.nanoTime() - job.enqueuedNanos) / 1_000L;
        if (write) {
            (error == null ? completed : failedCount).increment();
            lastLatencyMicros.set(micros);
            maxLatencyMicros.accumulateAndGet(micros, Math::max);
        }
        if (micros > settings.slowOperationWarnMillis() * 1_000L) {
            LOG.warn("Slow storage {} {} took {} ms", write ? "write" : "read", job.operation, micros / 1_000L);
        }
        if (job.blocking) {
            job.deliver(value, error);
            return;
        }
        try {
            callbackExecutor.execute(() -> job.deliver(value, error));
        } catch (RejectedExecutionException e) {
            LOG.warn("Callback executor rejected completion of {}; completing on storage thread", job.operation, e);
            job.deliver(value, error);
        }
    }

    private void beginClosing(long deadline) {
        admission.writeLock().lock();
        try {
            if (closing) {
                return;
            }
            shutdownDeadlineNanos = deadline;
            closing = true;
            state.getAndUpdate(s -> s == State.OPEN || s == State.FAILED ? State.CLOSING : s);
        } finally {
            admission.writeLock().unlock();
        }
        readQueue.offer(POISON);
        writeQueue.offer(POISON);
    }

    private int abandonQueued() {
        return failRemaining(readQueue, false) + failRemaining(writeQueue, true);
    }

    private int failRemaining(ArrayBlockingQueue<Job<?>> queue, boolean write) {
        List<Job<?>> remaining = new ArrayList<>();
        queue.drainTo(remaining);
        int count = 0;
        for (Job<?> job : remaining) {
            if (job != POISON) {
                count++;
                finish(job, write, null, new StorageRejectedException(StorageRejectedException.Reason.UNAVAILABLE,
                        "storage closed before " + job.operation + " ran"));
            }
        }
        return count;
    }

    private void awaitReaderExit() {
        join(readerThread, shutdownDeadlineNanos);
    }

    private boolean checkpointAndClose() {
        boolean clean = !failed;
        try (Statement statement = writeConnection.createStatement();
                ResultSet rows = statement.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
            if (rows.next() && rows.getInt(1) != 0) {
                LOG.warn("WAL checkpoint of {} was blocked by a reader", databaseFile);
                clean = false;
            }
        } catch (SQLException e) {
            LOG.error("WAL checkpoint of {} failed", databaseFile, e);
            clean = false;
        }
        try {
            writeConnection.close();
        } catch (SQLException e) {
            LOG.error("Closing storage {} failed", databaseFile, e);
            clean = false;
        }
        return clean;
    }

    private void refuseFromWorker() {
        Thread current = Thread.currentThread();
        if (current == writerThread || current == readerThread) {
            throw new IllegalStateException("blocking storage call from a storage thread would deadlock");
        }
    }

    private static <T> T await(CompletableFuture<T> future) throws StorageException {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StorageException("interrupted while waiting for storage", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof StorageException storage) {
                throw storage;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new StorageException("storage operation failed", cause);
        }
    }

    private static boolean join(Thread thread, long deadlineNanos) {
        long remaining = deadlineNanos - System.nanoTime();
        try {
            return remaining <= 0 ? !thread.isAlive() : thread.join(Duration.ofNanos(remaining));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return !thread.isAlive();
        }
    }

    static boolean isFatal(SQLException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && FATAL_RESULT_CODES.contains(resultCode(sql))) {
                return true;
            }
        }
        return false;
    }

    private static int resultCode(SQLException e) {
        return e.getErrorCode() & 0xFF;
    }

    private static Connection connect(Path file, boolean readOnly, int busyTimeoutMillis)
            throws SQLException, StorageException {
        Properties properties = new Properties();
        if (readOnly) {
            properties.setProperty("open_mode", Integer.toString(SQLITE_OPEN_READONLY));
        }
        Connection connection = SqliteDriver.connect(file, properties);
        try {
            execute(connection, "PRAGMA busy_timeout = " + busyTimeoutMillis);
            String mode = queryString(connection, "PRAGMA journal_mode = WAL");
            if (!"wal".equalsIgnoreCase(mode)) {
                throw new StorageException("cannot enable WAL on " + file + " (journal_mode=" + mode + ")");
            }
            execute(connection, "PRAGMA synchronous = FULL");
            execute(connection, "PRAGMA foreign_keys = ON");
            requirePragma(connection, "synchronous", "2");
            requirePragma(connection, "foreign_keys", "1");
            requirePragma(connection, "busy_timeout", Integer.toString(busyTimeoutMillis));
            return connection;
        } catch (SQLException | StorageException | RuntimeException e) {
            closeQuietly(connection);
            throw e;
        }
    }

    private static void requirePragma(Connection connection, String pragma, String expected)
            throws SQLException, StorageException {
        String actual = queryString(connection, "PRAGMA " + pragma);
        if (!expected.equals(actual)) {
            throw new StorageException("PRAGMA " + pragma + " is " + actual + ", expected " + expected);
        }
    }

    private static String queryString(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            return rows.next() ? rows.getString(1) : null;
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static void closeQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException e) {
            LOG.warn("Closing storage connection failed", e);
        }
    }

    private static Connection guard(Connection target, BooleanSupplier usable) {
        return (Connection) Proxy.newProxyInstance(DbExecutor.class.getClassLoader(), new Class<?>[] {Connection.class},
                (proxy, method, args) -> invokeGuarded(proxy, target, usable, method, args));
    }

    private static Object invokeGuarded(Object proxy, Connection target, BooleanSupplier usable, Method method,
            Object[] args) throws Throwable {
        String name = method.getName();
        if (method.getDeclaringClass() == Object.class) {
            return switch (name) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> "DbExecutor-managed " + target;
            };
        }
        if (MANAGED_METHODS.contains(name) || name.equals("rollback") && (args == null || args.length == 0)) {
            throw new IllegalStateException("Connection." + name + " is managed by DbExecutor");
        }
        if (name.equals("isClosed")) {
            return !usable.getAsBoolean() || target.isClosed();
        }
        if (!usable.getAsBoolean()) {
            throw new IllegalStateException("storage connection used outside its operation");
        }
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private final class TxImpl implements Tx {
        private final long now;
        private final Connection connection;
        private final List<Runnable> hooks = new ArrayList<>();
        private volatile boolean active = true;
        private boolean rollbackOnly;

        private TxImpl(long now) {
            this.now = now;
            this.connection = guard(writeConnection, () -> active && Thread.currentThread() == writerThread);
        }

        @Override
        public Connection connection() {
            requireActive();
            return connection;
        }

        @Override
        public long now() {
            return now;
        }

        @Override
        public void afterCommit(Runnable hook) {
            Objects.requireNonNull(hook, "hook");
            requireActive();
            hooks.add(hook);
        }

        @Override
        public void setRollbackOnly() {
            requireActive();
            rollbackOnly = true;
        }

        private void end() {
            active = false;
        }

        private void requireActive() {
            if (!active || Thread.currentThread() != writerThread) {
                throw new IllegalStateException("Tx used outside its transaction");
            }
        }
    }

    private static final class Job<T> {
        private final String operation;
        private final TxWork<T> txWork;
        private final ReadWork<T> plainWork;
        private final boolean blocking;
        private final long enqueuedNanos = System.nanoTime();
        private final CompletableFuture<T> future = new CompletableFuture<>();

        private Job(String operation, TxWork<T> txWork, ReadWork<T> plainWork, boolean blocking) {
            this.operation = operation;
            this.txWork = txWork;
            this.plainWork = plainWork;
            this.blocking = blocking;
        }

        private void deliver(T value, Throwable error) {
            if (error == null) {
                future.complete(value);
            } else {
                future.completeExceptionally(error);
            }
        }
    }
}

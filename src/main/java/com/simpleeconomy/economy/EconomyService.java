package com.simpleeconomy.economy;

import com.simpleeconomy.api.AccountSnapshot;
import com.simpleeconomy.api.SimpleEconomyAPI;
import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.api.TransactionResult.Status;
import com.simpleeconomy.api.TransactionType;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;
import com.simpleeconomy.storage.StorageRejectedException;
import com.simpleeconomy.storage.Tx;
import com.simpleeconomy.storage.TxWork;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;

public final class EconomyService implements SimpleEconomyAPI {

    private static final Pattern API_KEY = Pattern.compile("[A-Za-z0-9._:/-]{1,128}");
    private static final int MAX_REASON_LENGTH = 256;
    private static final int MAX_NAME_LENGTH = 64;

    private final DbExecutor db;
    private final Supplier<EconomyConfig> config;
    private final EconomyCache cache = new EconomyCache();
    private final Ledger ledger;
    private volatile boolean started;

    public EconomyService(DbExecutor db, Supplier<EconomyConfig> config, Clock clock) {
        this.db = Objects.requireNonNull(db, "db");
        this.config = Objects.requireNonNull(config, "config");
        Objects.requireNonNull(clock, "clock");
        this.ledger = new Ledger(config, cache);
    }

    public void start() throws StorageException {
        int decimals = config.get().currency().decimals();
        Loaded loaded = db.writeBlocking("economy.start", tx -> {
            Connection connection = tx.connection();
            for (UUID system : SystemAccounts.ALL) {
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO accounts (account_id, kind, name, balance, starting_granted, created_at, updated_at) "
                                + "VALUES (?, 'SYSTEM', NULL, 0, 1, ?, ?) ON CONFLICT (account_id) DO NOTHING")) {
                    statement.setString(1, system.toString());
                    statement.setLong(2, tx.now());
                    statement.setLong(3, tx.now());
                    statement.executeUpdate();
                }
            }
            String stored = insertMeta(connection, "currency_decimals", Integer.toString(decimals));
            if (!stored.equals(Integer.toString(decimals))) {
                throw new SQLException("config currency.decimals " + decimals + " does not match database currency_decimals "
                        + stored);
            }
            insertMeta(connection, "created_at", Long.toString(tx.now()));
            List<String> problems = LedgerVerifier.verifyStartup(connection);
            if (!problems.isEmpty()) {
                throw new SQLException("ledger invariants violated: " + String.join("; ", problems));
            }
            return load(connection);
        });
        cache.replace(loaded.players(), loaded.system());
        started = true;
    }

    public Ledger ledger() {
        return ledger;
    }

    public EconomyCache cache() {
        return cache;
    }

    public CompletableFuture<Void> refreshCache() {
        return db.write("economy.refreshCache", tx -> {
            Loaded loaded = load(tx.connection());
            tx.afterCommit(() -> cache.replace(loaded.players(), loaded.system()));
            return null;
        });
    }

    @Override
    public long getBalance(UUID player) {
        return cache.get(player).map(AccountSnapshot::balance).orElse(0L);
    }

    @Override
    public Optional<AccountSnapshot> getAccountSnapshot(UUID player) {
        return cache.get(player);
    }

    @Override
    public String format(long amount) {
        return new Money(config.get().currency()).format(amount);
    }

    @Override
    public CompletableFuture<TransactionResult> deposit(UUID player, long amount, String reason, String idempotencyKey) {
        Objects.requireNonNull(player, "player");
        Optional<TransactionResult> invalid = validateApi(TransactionType.DEPOSIT, amount, reason, idempotencyKey, player, null);
        return invalid.isPresent() ? CompletableFuture.completedFuture(invalid.get())
                : post("economy.deposit", TransactionType.DEPOSIT, amount, "api:" + idempotencyKey, reason.strip(),
                Optional.empty(), List.of(new Posting(SystemAccounts.MINT, -amount), new Posting(player, amount)));
    }

    @Override
    public CompletableFuture<TransactionResult> withdraw(UUID player, long amount, String reason, String idempotencyKey) {
        Objects.requireNonNull(player, "player");
        Optional<TransactionResult> invalid = validateApi(TransactionType.WITHDRAW, amount, reason, idempotencyKey, player, null);
        return invalid.isPresent() ? CompletableFuture.completedFuture(invalid.get())
                : post("economy.withdraw", TransactionType.WITHDRAW, amount, "api:" + idempotencyKey, reason.strip(),
                Optional.empty(), List.of(new Posting(player, -amount), new Posting(SystemAccounts.SINK, amount)));
    }

    @Override
    public CompletableFuture<TransactionResult> transfer(UUID from, UUID to, long amount, String reason, String idempotencyKey) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Optional<TransactionResult> invalid = validateApi(TransactionType.TRANSFER, amount, reason, idempotencyKey, from, to);
        return invalid.isPresent() ? CompletableFuture.completedFuture(invalid.get())
                : post("economy.transfer", TransactionType.TRANSFER, amount, "api:" + idempotencyKey, reason.strip(),
                Optional.empty(), List.of(new Posting(from, -amount), new Posting(to, amount)));
    }

    public CompletableFuture<AccountResult> ensureAccount(UUID player, String name) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(name, "name");
        String trimmed = name.strip();
        if (SystemAccounts.isSystem(player) || trimmed.isEmpty() || trimmed.length() > MAX_NAME_LENGTH) {
            return CompletableFuture.completedFuture(AccountResult.failed(Status.INVALID_REQUEST));
        }
        return submit("economy.ensureAccount", tx -> {
            ledger.ensureAccount(tx, player, Optional.of(trimmed));
            Ledger.AccountRow row = ledger.account(tx, player).orElseThrow();
            if (!row.startingGranted()) {
                long startingBalance = config.get().accounts().startingBalance();
                if (startingBalance > 0) {
                    PostResult grant = ledger.post(tx, new LedgerRequest(TransactionType.STARTING_GRANT, "start:" + player,
                            "starting balance", Optional.empty(),
                            List.of(new Posting(SystemAccounts.MINT, -startingBalance), new Posting(player, startingBalance))));
                    if (grant instanceof PostResult.Rejected rejected) {
                        return AccountResult.failed(rejected.status());
                    }
                }
                ledger.markStartingGranted(tx, player);
            }
            return new AccountResult(Status.SUCCESS, Optional.of(snapshot(tx, player)));
        }, result -> result.status() == Status.SUCCESS, AccountResult::failed);
    }

    public CompletableFuture<TransactionResult> pay(UUID from, UUID to, long amount, UUID requestId) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(requestId, "requestId");
        TransactionType type = TransactionType.TRANSFER;
        if (amount <= 0 || amount < config.get().accounts().minPayAmount()) {
            return rejected(Status.INVALID_AMOUNT, type, amount);
        }
        if (from.equals(to) || SystemAccounts.isSystem(from) || SystemAccounts.isSystem(to)) {
            return rejected(Status.INVALID_REQUEST, type, amount);
        }
        LedgerRequest request = new LedgerRequest(type, "pay:" + requestId, "pay", Optional.of(from),
                List.of(new Posting(from, -amount), new Posting(to, amount)));
        return submitTransaction("economy.pay", type, amount, tx -> {
            if (ledger.account(tx, to).isEmpty()) {
                return TransactionResult.rejected(Status.ACCOUNT_NOT_FOUND, type, amount);
            }
            return ledger.toResult(ledger.post(tx, request), type, amount);
        });
    }

    public CompletableFuture<TransactionResult> adminAdd(Optional<UUID> actor, UUID target, long amount, UUID requestId) {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(requestId, "requestId");
        TransactionType type = TransactionType.ADMIN_ADD;
        if (amount <= 0) {
            return rejected(Status.INVALID_AMOUNT, type, amount);
        }
        if (SystemAccounts.isSystem(target)) {
            return rejected(Status.INVALID_REQUEST, type, amount);
        }
        return post("economy.adminAdd", type, amount, "admin:" + requestId, "admin add", actor,
                List.of(new Posting(SystemAccounts.MINT, -amount), new Posting(target, amount)));
    }

    public CompletableFuture<TransactionResult> adminRemove(Optional<UUID> actor, UUID target, long amount, UUID requestId) {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(requestId, "requestId");
        TransactionType type = TransactionType.ADMIN_REMOVE;
        if (amount <= 0) {
            return rejected(Status.INVALID_AMOUNT, type, amount);
        }
        if (SystemAccounts.isSystem(target)) {
            return rejected(Status.INVALID_REQUEST, type, amount);
        }
        return post("economy.adminRemove", type, amount, "admin:" + requestId, "admin remove", actor,
                List.of(new Posting(target, -amount), new Posting(SystemAccounts.SINK, amount)));
    }

    public CompletableFuture<TransactionResult> adminSet(Optional<UUID> actor, UUID target, long balance, UUID requestId) {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(requestId, "requestId");
        TransactionType type = TransactionType.ADMIN_SET;
        if (balance < 0) {
            return rejected(Status.INVALID_AMOUNT, type, balance);
        }
        if (SystemAccounts.isSystem(target)) {
            return rejected(Status.INVALID_REQUEST, type, balance);
        }
        String key = "admin:" + requestId;
        String identity = Ledger.adminSetHash(target, balance);
        return submitTransaction("economy.adminSet", type, balance, tx -> {
            Optional<Ledger.StoredTx> prior = ledger.find(tx, key);
            if (prior.isPresent()) {
                return replaySet(prior.get(), identity, target, balance);
            }
            if (balance > config.get().accounts().maxBalance()) {
                return TransactionResult.rejected(Status.LIMIT_EXCEEDED, type, balance);
            }
            Optional<Ledger.AccountRow> row = ledger.account(tx, target);
            if (row.isEmpty()) {
                return TransactionResult.rejected(Status.ACCOUNT_NOT_FOUND, type, balance);
            }
            long difference = balance - row.get().balance();
            List<Posting> postings = difference > 0
                    ? List.of(new Posting(SystemAccounts.MINT, -difference), new Posting(target, difference))
                    : difference < 0
                    ? List.of(new Posting(target, difference), new Posting(SystemAccounts.SINK, -difference))
                    : List.of();
            PostResult result = ledger.post(tx, new LedgerRequest(type, key, "admin set", actor, postings), Optional.of(identity));
            return withTargetBalance(ledger.toResult(result, type, balance), target, balance);
        });
    }

    public CompletableFuture<List<HistoryEntry>> history(UUID account, int page) {
        Objects.requireNonNull(account, "account");
        if (page < 0) {
            throw new IllegalArgumentException("page must not be negative: " + page);
        }
        int pageSize = config.get().accounts().historyPageSize();
        return db.read("economy.history", connection -> readHistory(connection, account, pageSize, (long) page * pageSize));
    }

    private CompletableFuture<TransactionResult> post(String operation, TransactionType type, long amount, String key,
                                                      String reason, Optional<UUID> actor, List<Posting> postings) {
        LedgerRequest request = new LedgerRequest(type, key, reason, actor, postings);
        return submitTransaction(operation, type, amount, tx -> ledger.toResult(ledger.post(tx, request), type, amount));
    }

    private CompletableFuture<TransactionResult> submitTransaction(String operation, TransactionType type, long amount,
                                                                   TxWork<TransactionResult> work) {
        return submit(operation, work, result -> result.status() == Status.SUCCESS,
                status -> TransactionResult.rejected(status, type, amount));
    }

    private <T> CompletableFuture<T> submit(String operation, TxWork<T> work, Predicate<T> success,
                                            Function<Status, T> failure) {
        if (!started) {
            return CompletableFuture.completedFuture(failure.apply(Status.UNAVAILABLE));
        }
        CompletableFuture<T> future;
        try {
            future = db.write(operation, tx -> {
                T result = work.run(tx);
                if (!success.test(result)) {
                    tx.setRollbackOnly();
                }
                return result;
            });
        } catch (StorageRejectedException rejected) {
            return CompletableFuture.completedFuture(failure.apply(statusOf(rejected)));
        }
        return future.handle((result, error) -> {
            if (error == null) {
                return result;
            }
            Throwable cause = unwrap(error);
            if (cause instanceof StorageRejectedException rejected) {
                return failure.apply(statusOf(rejected));
            }
            if (cause instanceof StorageException) {
                return failure.apply(Status.FAILED);
            }
            throw new CompletionException(cause);
        });
    }

    private static Status statusOf(StorageRejectedException rejected) {
        return rejected.reason() == StorageRejectedException.Reason.BUSY ? Status.BUSY : Status.UNAVAILABLE;
    }

    private static Throwable unwrap(Throwable error) {
        Throwable cause = error;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static CompletableFuture<TransactionResult> rejected(Status status, TransactionType type, long amount) {
        return CompletableFuture.completedFuture(TransactionResult.rejected(status, type, amount));
    }

    private static Optional<TransactionResult> validateApi(TransactionType type, long amount, String reason, String key,
                                                           UUID first, UUID second) {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(key, "idempotencyKey");
        if (amount <= 0) {
            return Optional.of(TransactionResult.rejected(Status.INVALID_AMOUNT, type, amount));
        }
        int reasonLength = reason.strip().length();
        boolean invalid = reasonLength < 1 || reasonLength > MAX_REASON_LENGTH || !API_KEY.matcher(key).matches()
                || first.equals(second) || SystemAccounts.isSystem(first) || (second != null && SystemAccounts.isSystem(second));
        return invalid ? Optional.of(TransactionResult.rejected(Status.INVALID_REQUEST, type, amount)) : Optional.empty();
    }

    private static TransactionResult replaySet(Ledger.StoredTx prior, String identity, UUID target, long balance) {
        TransactionType type = TransactionType.ADMIN_SET;
        if (!prior.requestHash().equals(identity)) {
            return TransactionResult.rejected(Status.IDEMPOTENCY_CONFLICT, type, balance);
        }
        return new TransactionResult(Status.SUCCESS, Optional.of(prior.transactionId()), type, balance,
                Map.of(target, balance), true);
    }

    private static TransactionResult withTargetBalance(TransactionResult result, UUID target, long balance) {
        if (result.status() != Status.SUCCESS || result.balancesAfter().containsKey(target)) {
            return result;
        }
        Map<UUID, Long> balances = new HashMap<>(result.balancesAfter());
        balances.put(target, balance);
        return new TransactionResult(result.status(), result.transactionId(), result.type(), result.amount(), balances,
                result.replayed());
    }

    private static String insertMeta(Connection connection, String key, String value) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO meta (key, value) VALUES (?, ?) ON CONFLICT (key) DO NOTHING")) {
            statement.setString(1, key);
            statement.setString(2, value);
            statement.executeUpdate();
        }
        try (PreparedStatement statement = connection.prepareStatement("SELECT value FROM meta WHERE key = ?")) {
            statement.setString(1, key);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getString(1);
            }
        }
    }

    private static AccountSnapshot snapshot(Tx tx, UUID player) throws SQLException {
        try (PreparedStatement statement = tx.connection().prepareStatement(
                "SELECT name, balance, created_at, updated_at FROM accounts WHERE account_id = ?")) {
            statement.setString(1, player.toString());
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return new AccountSnapshot(player, Optional.ofNullable(rows.getString(1)), rows.getLong(2), rows.getLong(3),
                        rows.getLong(4));
            }
        }
    }

    private static Loaded load(Connection connection) throws SQLException {
        List<AccountSnapshot> players = new ArrayList<>();
        Map<UUID, Long> system = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT account_id, kind, name, balance, created_at, updated_at FROM accounts");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                UUID id = UUID.fromString(rows.getString(1));
                if (rows.getString(2).equals("SYSTEM")) {
                    system.put(id, rows.getLong(4));
                } else {
                    players.add(new AccountSnapshot(id, Optional.ofNullable(rows.getString(3)), rows.getLong(4),
                            rows.getLong(5), rows.getLong(6)));
                }
            }
        }
        return new Loaded(players, system);
    }

    private static List<HistoryEntry> readHistory(Connection connection, UUID account, int limit, long offset)
            throws SQLException {
        List<HistoryEntry> entries = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT grp, tx_id, kind, delta, balance_after, reason, counterparty, occurred_at FROM (
                  SELECT 0 AS grp, e.entry_id AS ord, t.tx_id AS tx_id, t.type AS kind, e.delta AS delta,
                         e.balance_after AS balance_after, t.reason AS reason,
                         (SELECT CASE WHEN COUNT(*) = 1 THEN MAX(o.account_id) END FROM ledger_entry o
                            JOIN accounts a ON a.account_id = o.account_id
                           WHERE o.tx_seq = e.tx_seq AND o.account_id <> e.account_id AND a.kind = 'PLAYER') AS counterparty,
                         t.created_at AS occurred_at
                    FROM ledger_entry e JOIN ledger_tx t ON t.tx_seq = e.tx_seq
                   WHERE e.account_id = ?
                  UNION ALL
                  SELECT 1, h.history_id, NULL, h.kind, h.amount, NULL, h.description, NULL, h.occurred_at
                    FROM legacy_history h
                   WHERE h.account_id = ?
                ) ORDER BY grp, CASE WHEN grp = 0 THEN ord ELSE occurred_at END DESC, ord DESC
                LIMIT ? OFFSET ?""")) {
            statement.setString(1, account.toString());
            statement.setString(2, account.toString());
            statement.setInt(3, limit);
            statement.setLong(4, offset);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String txId = rows.getString(2);
                    long balanceAfter = rows.getLong(5);
                    OptionalLong after = rows.wasNull() ? OptionalLong.empty() : OptionalLong.of(balanceAfter);
                    String counterparty = rows.getString(7);
                    entries.add(new HistoryEntry(Optional.ofNullable(txId).map(UUID::fromString), rows.getString(3),
                            rows.getLong(4), after, rows.getString(6),
                            Optional.ofNullable(counterparty).map(UUID::fromString), rows.getLong(8)));
                }
            }
        }
        return List.copyOf(entries);
    }

    private record Loaded(List<AccountSnapshot> players, Map<UUID, Long> system) {
    }
}

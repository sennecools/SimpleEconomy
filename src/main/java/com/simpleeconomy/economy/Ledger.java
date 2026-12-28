package com.simpleeconomy.economy;

import com.simpleeconomy.api.AccountSnapshot;
import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.api.TransactionResult.Status;
import com.simpleeconomy.api.TransactionType;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.storage.Tx;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;

public final class Ledger {

    private static final Set<TransactionType> CAP_EXEMPT = EnumSet.of(TransactionType.COINFLIP_PAYOUT,
            TransactionType.COINFLIP_REFUND, TransactionType.BUY_ORDER_REFUND, TransactionType.GAME_PAYOUT,
            TransactionType.GAME_REFUND);

    private final Supplier<EconomyConfig> config;
    private final EconomyCache cache;

    Ledger(Supplier<EconomyConfig> config, EconomyCache cache) {
        this.config = Objects.requireNonNull(config, "config");
        this.cache = Objects.requireNonNull(cache, "cache");
    }

    public PostResult post(Tx tx, LedgerRequest request) throws SQLException {
        return post(tx, request, Optional.empty());
    }

    PostResult post(Tx tx, LedgerRequest request, Optional<String> identityHash) throws SQLException {
        Objects.requireNonNull(tx, "tx");
        Objects.requireNonNull(request, "request");
        Map<UUID, Long> merged;
        try {
            merged = merge(request);
        } catch (ArithmeticException overflow) {
            return new PostResult.Rejected(Status.LIMIT_EXCEEDED, Optional.empty());
        }
        String hash = identityHash.orElseGet(() -> requestHash(request.type(), merged));
        Connection connection = tx.connection();
        Optional<StoredTx> existing = find(connection, request.idempotencyKey());
        if (existing.isPresent()) {
            StoredTx stored = existing.get();
            return stored.requestHash().equals(hash)
                    ? stored.committed(true)
                    : new PostResult.Rejected(Status.IDEMPOTENCY_CONFLICT, Optional.empty());
        }

        long maxBalance = capExempt(request.type(), merged) ? Long.MAX_VALUE : config.get().accounts().maxBalance();
        Map<UUID, AccountRow> before = new LinkedHashMap<>();
        Map<UUID, Long> after = new LinkedHashMap<>();
        for (Map.Entry<UUID, Long> posting : merged.entrySet()) {
            UUID account = posting.getKey();
            long delta = posting.getValue();
            AccountRow row = load(connection, account);
            if (row == null) {
                if (SystemAccounts.isSystem(account)) {
                    throw new IllegalStateException("system account missing: " + account);
                }
                if (delta < 0) {
                    return new PostResult.Rejected(Status.ACCOUNT_NOT_FOUND, Optional.of(account));
                }
            }
            long balanceBefore = row == null ? 0 : row.balance();
            long balanceAfter;
            try {
                balanceAfter = Math.addExact(balanceBefore, delta);
            } catch (ArithmeticException overflow) {
                return new PostResult.Rejected(Status.LIMIT_EXCEEDED, Optional.of(account));
            }
            if (!SystemAccounts.isSystem(account)) {
                if (balanceAfter < 0) {
                    return new PostResult.Rejected(Status.INSUFFICIENT_FUNDS, Optional.of(account));
                }
                if (delta > 0 && balanceAfter > maxBalance) {
                    return new PostResult.Rejected(Status.LIMIT_EXCEEDED, Optional.of(account));
                }
            } else if (!SystemAccounts.MINT.equals(account) && balanceAfter < 0) {
                throw new IllegalStateException("system account " + account + " would go negative: " + balanceAfter);
            }
            before.put(account, row);
            after.put(account, balanceAfter);
        }

        long now = tx.now();
        UUID transactionId = UUID.randomUUID();
        long txSeq = insertTransaction(connection, transactionId, request, hash, now);
        String isoWeek = isoWeek(now);
        List<AccountSnapshot> players = new ArrayList<>();
        Map<UUID, Long> system = new HashMap<>();
        for (Map.Entry<UUID, Long> posting : merged.entrySet()) {
            UUID account = posting.getKey();
            AccountRow row = before.get(account);
            long balanceAfter = after.get(account);
            if (row == null) {
                row = insertAccount(connection, account, null, balanceAfter, now);
            } else {
                updateBalance(connection, account, balanceAfter, now);
            }
            insertEntry(connection, txSeq, account, posting.getValue(), balanceAfter);
            if (SystemAccounts.isSystem(account)) {
                system.put(account, balanceAfter);
            } else {
                long balanceBefore = before.get(account) == null ? 0 : before.get(account).balance();
                trackWeekMinimum(connection, account, isoWeek, Math.min(balanceBefore, balanceAfter));
                players.add(new AccountSnapshot(account, Optional.ofNullable(row.name()), balanceAfter, row.createdAt(), now));
            }
        }
        publish(tx, players, system);
        return new PostResult.Committed(transactionId, txSeq, after, false);
    }

    public void ensureAccount(Tx tx, UUID player, Optional<String> name) throws SQLException {
        Objects.requireNonNull(tx, "tx");
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(name, "name");
        if (SystemAccounts.isSystem(player)) {
            throw new IllegalArgumentException("not a player account: " + player);
        }
        if (name.isPresent() && name.get().isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        Connection connection = tx.connection();
        long now = tx.now();
        AccountRow row = load(connection, player);
        List<AccountSnapshot> changed = new ArrayList<>();
        if (row == null) {
            if (name.isPresent()) {
                changed.addAll(releaseName(connection, player, name.get()));
            }
            row = insertAccount(connection, player, name.orElse(null), 0, now);
            changed.add(row.snapshot());
        } else if (name.isPresent() && !name.get().equals(row.name())) {
            changed.addAll(releaseName(connection, player, name.get()));
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE accounts SET name = ?, updated_at = ? WHERE account_id = ?")) {
                statement.setString(1, name.get());
                statement.setLong(2, now);
                statement.setString(3, player.toString());
                statement.executeUpdate();
            }
            changed.add(new AccountSnapshot(player, name, row.balance(), row.createdAt(), now));
        }
        publish(tx, changed, Map.of());
    }

    public long balance(Tx tx, UUID account) throws SQLException {
        Objects.requireNonNull(tx, "tx");
        Objects.requireNonNull(account, "account");
        AccountRow row = load(tx.connection(), account);
        return row == null ? 0 : row.balance();
    }

    public TransactionResult toResult(PostResult result, TransactionType type, long amount) {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(type, "type");
        return switch (result) {
            case PostResult.Committed committed -> {
                Map<UUID, Long> players = new HashMap<>();
                committed.balancesAfter().forEach((account, balance) -> {
                    if (!SystemAccounts.isSystem(account)) {
                        players.put(account, balance);
                    }
                });
                yield new TransactionResult(Status.SUCCESS, Optional.of(committed.transactionId()), type, amount,
                        players, committed.replayed());
            }
            case PostResult.Rejected rejected -> TransactionResult.rejected(rejected.status(), type, amount);
        };
    }

    Optional<StoredTx> find(Tx tx, String idempotencyKey) throws SQLException {
        return find(tx.connection(), idempotencyKey);
    }

    Optional<AccountRow> account(Tx tx, UUID account) throws SQLException {
        return Optional.ofNullable(load(tx.connection(), account));
    }

    void markStartingGranted(Tx tx, UUID player) throws SQLException {
        try (PreparedStatement statement = tx.connection().prepareStatement(
                "UPDATE accounts SET starting_granted = 1 WHERE account_id = ? AND kind = 'PLAYER'")) {
            statement.setString(1, player.toString());
            if (statement.executeUpdate() != 1) {
                throw new IllegalStateException("player account missing: " + player);
            }
        }
    }

    static String isoWeek(long epochMillis) {
        ZonedDateTime time = Instant.ofEpochMilli(epochMillis).atZone(ZoneOffset.UTC);
        return String.format("%04d-W%02d", time.get(IsoFields.WEEK_BASED_YEAR), time.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
    }

    static String requestHash(TransactionType type, Map<UUID, Long> merged) {
        List<String> lines = new ArrayList<>();
        merged.forEach((account, delta) -> lines.add(account + ":" + delta + "\n"));
        lines.sort(Comparator.naturalOrder());
        StringBuilder text = new StringBuilder(type.name()).append('\n');
        lines.forEach(text::append);
        return sha256(text.toString());
    }

    static String adminSetHash(UUID target, long balance) {
        return sha256(TransactionType.ADMIN_SET.name() + "\n" + target + "=" + balance + "\n");
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean capExempt(TransactionType type, Map<UUID, Long> merged) {
        return CAP_EXEMPT.contains(type) && merged.entrySet().stream()
                .allMatch(posting -> posting.getValue() > 0 || posting.getKey().equals(SystemAccounts.ESCROW));
    }

    private static Map<UUID, Long> merge(LedgerRequest request) {
        Map<UUID, Long> merged = new TreeMap<>(Comparator.comparing(UUID::toString));
        for (Posting posting : request.postings()) {
            merged.merge(posting.account(), posting.delta(), Math::addExact);
        }
        merged.values().removeIf(delta -> delta == 0);
        long sum = 0;
        for (long delta : merged.values()) {
            sum = Math.addExact(sum, delta);
        }
        if (sum != 0) {
            throw new IllegalArgumentException("postings must sum to zero, got " + sum + " for " + request.type());
        }
        if (merged.isEmpty() && request.type() != TransactionType.ADMIN_SET) {
            throw new IllegalArgumentException("empty postings are only allowed for an ADMIN_SET no-op");
        }
        return merged;
    }

    private void publish(Tx tx, List<AccountSnapshot> players, Map<UUID, Long> system) {
        if (players.isEmpty() && system.isEmpty()) {
            return;
        }
        List<AccountSnapshot> playerCopy = List.copyOf(players);
        Map<UUID, Long> systemCopy = Map.copyOf(system);
        tx.afterCommit(() -> cache.apply(playerCopy, systemCopy));
    }

    private static Optional<StoredTx> find(Connection connection, String idempotencyKey) throws SQLException {
        long txSeq;
        UUID transactionId;
        String type;
        String hash;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT tx_seq, tx_id, type, request_hash FROM ledger_tx WHERE idempotency_key = ?")) {
            statement.setString(1, idempotencyKey);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                txSeq = rows.getLong(1);
                transactionId = UUID.fromString(rows.getString(2));
                type = rows.getString(3);
                hash = rows.getString(4);
            }
        }
        Map<UUID, Long> balances = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT account_id, balance_after FROM ledger_entry WHERE tx_seq = ? ORDER BY entry_id")) {
            statement.setLong(1, txSeq);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    balances.put(UUID.fromString(rows.getString(1)), rows.getLong(2));
                }
            }
        }
        return Optional.of(new StoredTx(transactionId, txSeq, type, hash, balances));
    }

    private static AccountRow load(Connection connection, UUID account) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT name, balance, starting_granted, created_at FROM accounts WHERE account_id = ?")) {
            statement.setString(1, account.toString());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                return new AccountRow(account, rows.getString(1), rows.getLong(2),
                        rows.getInt(3) == 1, rows.getLong(4));
            }
        }
    }

    private static List<AccountSnapshot> releaseName(Connection connection, UUID player, String name) throws SQLException {
        List<AccountSnapshot> released = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT account_id, balance, created_at, updated_at FROM accounts "
                        + "WHERE name = ? AND account_id <> ? AND kind = 'PLAYER'")) {
            statement.setString(1, name);
            statement.setString(2, player.toString());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    released.add(new AccountSnapshot(UUID.fromString(rows.getString(1)), Optional.empty(),
                            rows.getLong(2), rows.getLong(3), rows.getLong(4)));
                }
            }
        }
        if (!released.isEmpty()) {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE accounts SET name = NULL WHERE name = ? AND account_id <> ? AND kind = 'PLAYER'")) {
                statement.setString(1, name);
                statement.setString(2, player.toString());
                statement.executeUpdate();
            }
        }
        return released;
    }

    private static AccountRow insertAccount(Connection connection, UUID account, String name, long balance, long now)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO accounts (account_id, kind, name, balance, starting_granted, created_at, updated_at) "
                        + "VALUES (?, 'PLAYER', ?, ?, 0, ?, ?)")) {
            statement.setString(1, account.toString());
            statement.setString(2, name);
            statement.setLong(3, balance);
            statement.setLong(4, now);
            statement.setLong(5, now);
            statement.executeUpdate();
        }
        return new AccountRow(account, name, balance, false, now);
    }

    private static void updateBalance(Connection connection, UUID account, long balance, long now) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE accounts SET balance = ?, updated_at = ? WHERE account_id = ?")) {
            statement.setLong(1, balance);
            statement.setLong(2, now);
            statement.setString(3, account.toString());
            statement.executeUpdate();
        }
    }

    private static long insertTransaction(Connection connection, UUID transactionId, LedgerRequest request, String hash,
                                          long now) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO ledger_tx (tx_id, type, idempotency_key, request_hash, reason, actor_id, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING tx_seq")) {
            statement.setString(1, transactionId.toString());
            statement.setString(2, request.type().name());
            statement.setString(3, request.idempotencyKey());
            statement.setString(4, hash);
            statement.setString(5, request.reason());
            statement.setString(6, request.actor().map(UUID::toString).orElse(null));
            statement.setLong(7, now);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    private static void insertEntry(Connection connection, long txSeq, UUID account, long delta, long balanceAfter)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO ledger_entry (tx_seq, account_id, delta, balance_after) VALUES (?, ?, ?, ?)")) {
            statement.setLong(1, txSeq);
            statement.setString(2, account.toString());
            statement.setLong(3, delta);
            statement.setLong(4, balanceAfter);
            statement.executeUpdate();
        }
    }

    private static void trackWeekMinimum(Connection connection, UUID account, String isoWeek, long minimum)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO account_week_min (account_id, iso_week, min_balance) VALUES (?, ?, ?) "
                        + "ON CONFLICT (account_id, iso_week) DO UPDATE SET min_balance = MIN(min_balance, excluded.min_balance)")) {
            statement.setString(1, account.toString());
            statement.setString(2, isoWeek);
            statement.setLong(3, minimum);
            statement.executeUpdate();
        }
    }

    record AccountRow(UUID id, String name, long balance, boolean startingGranted, long createdAt) {
        AccountSnapshot snapshot() {
            return new AccountSnapshot(id, Optional.ofNullable(name), balance, createdAt, createdAt);
        }
    }

    record StoredTx(UUID transactionId, long txSeq, String type, String requestHash, Map<UUID, Long> balancesAfter) {
        PostResult.Committed committed(boolean replayed) {
            return new PostResult.Committed(transactionId, txSeq, balancesAfter, replayed);
        }
    }
}

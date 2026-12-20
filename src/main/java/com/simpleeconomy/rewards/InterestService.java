package com.simpleeconomy.rewards;

import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.api.TransactionType;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.config.InterestSettings;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.economy.LedgerRequest;
import com.simpleeconomy.economy.PostResult;
import com.simpleeconomy.economy.Posting;
import com.simpleeconomy.economy.SystemAccounts;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.Tx;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

public final class InterestService {

    static final int CHUNK_SIZE = 200;
    private static final Logger LOG = LoggerFactory.getLogger(InterestService.class);

    private final DbExecutor db;
    private final EconomyService economy;
    private final Supplier<EconomyConfig> config;
    private final Clock clock;
    private final AtomicReference<CompletableFuture<InterestRun>> running = new AtomicReference<>();

    public InterestService(DbExecutor db, EconomyService economy, Supplier<EconomyConfig> config, Clock clock) {
        this.db = Objects.requireNonNull(db, "db");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.config = Objects.requireNonNull(config, "config");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public CompletableFuture<InterestRun> payCompletedWeek() {
        CompletableFuture<InterestRun> pending = new CompletableFuture<>();
        CompletableFuture<InterestRun> current = running.compareAndExchange(null, pending);
        if (current != null) {
            return current;
        }
        CompletableFuture<InterestRun> run;
        try {
            run = start(config.get().interest());
        } catch (RuntimeException e) {
            run = CompletableFuture.failedFuture(e);
        }
        run.whenComplete((result, error) -> {
            running.compareAndSet(pending, null);
            if (error != null) {
                pending.completeExceptionally(error);
            } else {
                pending.complete(result);
            }
        });
        return pending;
    }

    static String isoWeek(LocalDate day) {
        return String.format(Locale.ROOT, "%04d-W%02d",
                day.get(IsoFields.WEEK_BASED_YEAR), day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
    }

    private CompletableFuture<InterestRun> start(InterestSettings settings) {
        LocalDate thisMonday = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC)
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        String week = isoWeek(thisMonday.minusWeeks(1));
        if (!settings.enabled()) {
            return CompletableFuture.completedFuture(new InterestRun(week, false, 0, 0));
        }
        long weekEnd = thisMonday.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        long weekStart = thisMonday.minusWeeks(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        return db.write("interest.begin", tx -> begin(tx, week)).thenCompose(completed -> {
            if (completed.isPresent()) {
                return CompletableFuture.completedFuture(completed.get());
            }
            return payFrom(week, weekStart, weekEnd, settings, "").thenCompose(ignored ->
                    db.write("interest.finish", tx -> finish(tx, week)));
        });
    }

    private CompletableFuture<Void> payFrom(String week, long weekStart, long weekEnd, InterestSettings settings,
            String afterAccount) {
        return db.write("interest.chunk", tx -> payChunk(tx, week, weekStart, weekEnd, settings, afterAccount))
                .thenCompose(next -> next.isEmpty()
                        ? CompletableFuture.<Void>completedFuture(null)
                        : payFrom(week, weekStart, weekEnd, settings, next.get()));
    }

    private static Optional<InterestRun> begin(Tx tx, String week) throws SQLException {
        try (PreparedStatement select = tx.connection().prepareStatement(
                "SELECT completed_at, paid_count, total_paid FROM interest_runs WHERE iso_week = ?")) {
            select.setString(1, week);
            try (ResultSet row = select.executeQuery()) {
                if (row.next()) {
                    row.getLong(1);
                    return row.wasNull()
                            ? Optional.empty()
                            : Optional.of(new InterestRun(week, true, row.getInt(2), row.getLong(3)));
                }
            }
        }
        try (PreparedStatement insert = tx.connection().prepareStatement(
                "INSERT INTO interest_runs (iso_week, started_at) VALUES (?, ?)")) {
            insert.setString(1, week);
            insert.setLong(2, tx.now());
            insert.executeUpdate();
        }
        return Optional.empty();
    }

    private Optional<String> payChunk(Tx tx, String week, long weekStart, long weekEnd, InterestSettings settings,
            String afterAccount) throws SQLException {
        Connection connection = tx.connection();
        List<UUID> accounts = new ArrayList<>(CHUNK_SIZE);
        List<Long> minimums = new ArrayList<>(CHUNK_SIZE);
        List<Boolean> active = new ArrayList<>(CHUNK_SIZE);
        try (PreparedStatement select = connection.prepareStatement("""
                SELECT a.account_id, m.min_balance,
                       EXISTS (SELECT 1 FROM ledger_entry e JOIN ledger_tx t ON t.tx_seq = e.tx_seq
                               WHERE e.account_id = a.account_id AND t.created_at >= ? AND t.created_at < ?
                                 AND t.type NOT IN ('STARTING_GRANT', 'ADMIN_ADD', 'ADMIN_REMOVE', 'ADMIN_SET',
                                                    'DAILY_REWARD', 'INTEREST', 'LEGACY_IMPORT'))
                FROM accounts a
                LEFT JOIN account_week_min m ON m.account_id = a.account_id AND m.iso_week = ?
                WHERE a.kind = 'PLAYER' AND a.account_id > ?
                ORDER BY a.account_id LIMIT ?""")) {
            select.setLong(1, weekStart);
            select.setLong(2, weekEnd);
            select.setString(3, week);
            select.setString(4, afterAccount);
            select.setInt(5, CHUNK_SIZE);
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    accounts.add(UUID.fromString(rows.getString(1)));
                    long min = rows.getLong(2);
                    minimums.add(rows.wasNull() ? -1L : min);
                    active.add(rows.getInt(3) != 0);
                }
            }
        }
        int paid = 0;
        long total = 0;
        for (int i = 0; i < accounts.size(); i++) {
            UUID account = accounts.get(i);
            if (!active.get(i)) {
                continue;
            }
            long min = minimums.get(i) >= 0 ? minimums.get(i) : balanceBefore(connection, account, weekEnd);
            if (min < settings.minimumBalance()) {
                continue;
            }
            long payout = Math.min(settings.maxPayout(), Money.basisPoints(min, settings.rateBps(), RoundingMode.FLOOR));
            if (payout <= 0) {
                continue;
            }
            PostResult posted = economy.ledger().post(tx, new LedgerRequest(TransactionType.INTEREST,
                    "interest:" + account + ":" + week, "Weekly interest " + week, Optional.empty(),
                    List.of(new Posting(SystemAccounts.MINT, -payout), new Posting(account, payout))));
            if (posted instanceof PostResult.Committed committed && !committed.replayed()) {
                paid++;
                total = Money.add(total, payout);
            } else if (posted instanceof PostResult.Rejected rejected
                    && rejected.status() != TransactionResult.Status.IDEMPOTENCY_CONFLICT) {
                LOG.warn("Interest {} for {} not paid: {}", week, account, rejected.status());
            }
        }
        if (paid > 0) {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE interest_runs SET paid_count = paid_count + ?, total_paid = total_paid + ? WHERE iso_week = ?")) {
                update.setInt(1, paid);
                update.setLong(2, total);
                update.setString(3, week);
                update.executeUpdate();
            }
        }
        return accounts.size() < CHUNK_SIZE ? Optional.empty() : Optional.of(accounts.getLast().toString());
    }

    private static long balanceBefore(Connection connection, UUID account, long weekEnd) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement("""
                SELECT e.balance_after FROM ledger_entry e JOIN ledger_tx t ON t.tx_seq = e.tx_seq
                WHERE e.account_id = ? AND t.created_at < ?
                ORDER BY e.tx_seq DESC LIMIT 1""")) {
            select.setString(1, account.toString());
            select.setLong(2, weekEnd);
            try (ResultSet row = select.executeQuery()) {
                return row.next() ? row.getLong(1) : 0L;
            }
        }
    }

    private static InterestRun finish(Tx tx, String week) throws SQLException {
        try (PreparedStatement update = tx.connection().prepareStatement(
                "UPDATE interest_runs SET completed_at = ? WHERE iso_week = ? AND completed_at IS NULL")) {
            update.setLong(1, tx.now());
            update.setString(2, week);
            update.executeUpdate();
        }
        try (PreparedStatement select = tx.connection().prepareStatement(
                "SELECT paid_count, total_paid FROM interest_runs WHERE iso_week = ?")) {
            select.setString(1, week);
            try (ResultSet row = select.executeQuery()) {
                if (!row.next()) {
                    throw new IllegalStateException("interest run row vanished for " + week);
                }
                return new InterestRun(week, false, row.getInt(1), row.getLong(2));
            }
        }
    }
}

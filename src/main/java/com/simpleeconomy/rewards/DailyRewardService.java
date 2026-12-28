package com.simpleeconomy.rewards;

import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.api.TransactionType;
import com.simpleeconomy.config.DailySettings;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.economy.LedgerRequest;
import com.simpleeconomy.economy.PostResult;
import com.simpleeconomy.economy.Posting;
import com.simpleeconomy.economy.SystemAccounts;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.Tx;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

public final class DailyRewardService {

    private static final int GRACE_EARN_INTERVAL_DAYS = 7;
    private static final int MAX_GRACE_DAYS = 1;
    private static final long RETRY_BASE_MILLIS = 5_000;
    private static final int MAX_RETRY_DOUBLINGS = 6;

    /** What is known about one online player; guarded by the sessions map. */
    private static final class Session {
        private DailyStatus status;
        private CompletableFuture<DailyStatus> pending;
        private int failures;
        private long failedAt;
    }

    private final DbExecutor db;
    private final EconomyService economy;
    private final Supplier<EconomyConfig> config;
    private final Clock clock;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Map<UUID, Integer> openClaims = new HashMap<>();

    public DailyRewardService(DbExecutor db, EconomyService economy, Supplier<EconomyConfig> config, Clock clock) {
        this.db = Objects.requireNonNull(db, "db");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.config = Objects.requireNonNull(config, "config");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public CompletableFuture<DailyClaim> claim(UUID player) {
        requirePlayer(player);
        DailySettings settings = config.get().daily();
        claimStarted(player);
        CompletableFuture<DailyClaim> result = StorageFailures.recover(
                db.write("daily.claim", tx -> claim(tx, player, settings)),
                kind -> DailyClaim.of(switch (kind) {
                    case BUSY -> DailyClaim.Status.BUSY;
                    case UNAVAILABLE -> DailyClaim.Status.UNAVAILABLE;
                    case FAILED -> DailyClaim.Status.FAILED;
                }));
        // A caller cancelling its future must not cancel the cache cleanup.
        return result.whenComplete((claim, failure) -> claimEnded(player)).copy();
    }

    public CompletableFuture<DailyStatus> status(UUID player) {
        requirePlayer(player);
        synchronized (sessions) {
            Session session = sessions.get(player);
            if (session == null) {
                return read(player);
            }
            CompletableFuture<DailyStatus> pending = session.pending != null ? session.pending : request(player, session);
            return pending.thenApply(this::asOfToday);
        }
    }

    /** The known status of an online player, or empty while it is read, claimed or unavailable; never blocks. */
    public Optional<DailyStatus> peekOrRequest(UUID player) {
        requirePlayer(player);
        synchronized (sessions) {
            Session session = sessions.get(player);
            if (session == null || openClaims.containsKey(player)) {
                return Optional.empty();
            }
            if (session.status == null && session.pending == null && mayRetry(session)) {
                request(player, session);
            }
            return Optional.ofNullable(session.status).map(this::asOfToday);
        }
    }

    /** Starts remembering the status of a player who joined; nothing is read until someone asks. */
    public void connected(UUID player) {
        synchronized (sessions) {
            sessions.put(player, new Session());
        }
    }

    public void disconnected(UUID player) {
        synchronized (sessions) {
            sessions.remove(player);
        }
    }

    /** Discard daily data after a legacy import, including reads started before it finished. */
    public void forgetAll() {
        synchronized (sessions) {
            sessions.replaceAll((id, session) -> new Session());
        }
    }

    public static int nextStreak(DailyStatus status, DailySettings settings) {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(settings, "settings");
        if (status.lastClaimDay().isEmpty()) {
            return 1;
        }
        if (status.claimedToday()) {
            return status.streak();
        }
        boolean consecutive = status.lastClaimDay().get().plusDays(1).equals(status.today());
        return consecutive || usesGrace(status, settings) || !settings.resetOnMissedDay()
                ? Math.addExact(status.streak(), 1) : 1;
    }

    public static boolean usesGrace(DailyStatus status, DailySettings settings) {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(settings, "settings");
        return settings.resetOnMissedDay() && !status.claimedToday() && status.graceDays() > 0
                && status.lastClaimDay().map(day -> day.plusDays(2).equals(status.today())).orElse(false);
    }

    /** The grace days still left for a further missed day; grace that today's claim needs is not counted. */
    public static int effectiveGrace(DailyStatus status, DailySettings settings) {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(settings, "settings");
        boolean unbroken = status.lastClaimDay().map(day -> !day.plusDays(1).isBefore(status.today())).orElse(false);
        return settings.resetOnMissedDay() && unbroken ? status.graceDays() : 0;
    }

    public static int graceAfterClaim(DailyStatus status, DailySettings settings, int streak) {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(settings, "settings");
        int grace = status.graceDays() - (usesGrace(status, settings) ? 1 : 0);
        return streak % GRACE_EARN_INTERVAL_DAYS == 0 ? Math.min(MAX_GRACE_DAYS, grace + 1) : grace;
    }

    public static boolean shouldRemind(DailyStatus status, DailySettings settings) {
        return settings.remindOnJoin() && !status.claimedToday();
    }

    public static long rewardFor(int streak, DailySettings settings) {
        if (streak < 1) {
            throw new IllegalArgumentException("streak must be at least 1: " + streak);
        }
        List<Long> cycle = settings.cycleRewards();
        return cycle.get((streak - 1) % cycle.size());
    }

    private CompletableFuture<DailyStatus> read(UUID player) {
        ZoneId zone = config.get().daily().zone();
        return db.read("daily.status", connection -> load(connection, player, today(clock.millis(), zone)));
    }

    private CompletableFuture<DailyStatus> request(UUID player, Session session) {
        CompletableFuture<DailyStatus> pending = new CompletableFuture<>();
        session.pending = pending;
        read(player).whenComplete((status, failure) -> {
            synchronized (sessions) {
                // A claim or a newer read has replaced this one.
                if (session.pending == pending) {
                    finish(session, status, failure);
                }
            }
            if (failure == null) {
                pending.complete(status);
            } else {
                pending.completeExceptionally(failure);
            }
        });
        return pending;
    }

    private void finish(Session session, DailyStatus status, Throwable failure) {
        session.pending = null;
        if (failure == null) {
            session.status = status;
            session.failures = 0;
        } else {
            session.failures++;
            session.failedAt = clock.millis();
        }
    }

    private boolean mayRetry(Session session) {
        if (session.failures == 0) {
            return true;
        }
        long waited = clock.millis() - session.failedAt;
        // A clock that was set back must not stretch the pause.
        return waited < 0 || waited >= RETRY_BASE_MILLIS << Math.min(session.failures - 1, MAX_RETRY_DOUBLINGS);
    }

    private void claimStarted(UUID player) {
        synchronized (sessions) {
            openClaims.merge(player, 1, Integer::sum);
            forget(player);
        }
    }

    private void claimEnded(UUID player) {
        synchronized (sessions) {
            openClaims.computeIfPresent(player, (id, open) -> open == 1 ? null : open - 1);
            forget(player);
        }
    }

    private void forget(UUID player) {
        Session session = sessions.get(player);
        if (session != null) {
            session.status = null;
            session.pending = null;
        }
    }

    private DailyStatus asOfToday(DailyStatus status) {
        return new DailyStatus(status.streak(), status.bestStreak(), status.lastClaimDay(),
                today(clock.millis(), config.get().daily().zone()), status.graceDays());
    }

    private DailyClaim claim(Tx tx, UUID player, DailySettings settings) throws SQLException {
        DailyStatus status = load(tx.connection(), player, today(tx.now(), settings.zone()));
        if (status.claimedToday()) {
            return new DailyClaim(DailyClaim.Status.ALREADY_CLAIMED, status.streak(), 0, 0, Optional.empty());
        }
        int streak = nextStreak(status, settings);
        int graceDays = graceAfterClaim(status, settings, streak);
        long reward = rewardFor(streak, settings);
        long bonus = settings.milestoneBonuses().getOrDefault(streak, 0L);
        long total = Money.add(reward, bonus);
        Optional<TransactionResult> ledgerResult = Optional.empty();
        boolean payoutBlockedByLimit = false;
        if (total > 0) {
            String key = "daily:" + player + ":" + status.today();
            PostResult posted = economy.ledger().post(tx, new LedgerRequest(TransactionType.DAILY_REWARD, key,
                    "Daily reward day " + streak, Optional.empty(),
                    List.of(new Posting(SystemAccounts.MINT, -total), new Posting(player, total))));
            TransactionResult result = economy.ledger().toResult(posted, TransactionType.DAILY_REWARD, total);
            if (posted instanceof PostResult.Rejected rejected) {
                if (rejected.status() == TransactionResult.Status.IDEMPOTENCY_CONFLICT) {
                    tx.setRollbackOnly();
                    return new DailyClaim(DailyClaim.Status.ALREADY_CLAIMED, status.streak(), 0, 0, Optional.empty());
                }
                if (rejected.status() == TransactionResult.Status.LIMIT_EXCEEDED) {
                    payoutBlockedByLimit = true;
                    ledgerResult = Optional.of(result);
                    economy.ledger().ensureAccount(tx, player, Optional.empty());
                } else {
                    tx.setRollbackOnly();
                    return new DailyClaim(DailyClaim.Status.FAILED, streak, reward, bonus, Optional.of(result));
                }
            } else if (((PostResult.Committed) posted).replayed()) {
                return new DailyClaim(DailyClaim.Status.ALREADY_CLAIMED, status.streak(), 0, 0, Optional.empty());
            } else {
                ledgerResult = Optional.of(result);
            }
        } else {
            economy.ledger().ensureAccount(tx, player, Optional.empty());
        }
        try (PreparedStatement upsert = tx.connection().prepareStatement("""
                INSERT INTO daily_rewards (account_id, streak, best_streak, last_claim_day, total_claims, grace_days, updated_at)
                VALUES (?, ?, ?, ?, 1, ?, ?)
                ON CONFLICT (account_id) DO UPDATE SET
                  streak = excluded.streak,
                  best_streak = MAX(daily_rewards.best_streak, excluded.streak),
                  last_claim_day = excluded.last_claim_day,
                  total_claims = daily_rewards.total_claims + 1,
                  grace_days = excluded.grace_days,
                  updated_at = excluded.updated_at""")) {
            upsert.setString(1, player.toString());
            upsert.setInt(2, streak);
            upsert.setInt(3, streak);
            upsert.setString(4, status.today().toString());
            upsert.setInt(5, graceDays);
            upsert.setLong(6, tx.now());
            upsert.executeUpdate();
        }
        if (payoutBlockedByLimit) {
            return new DailyClaim(DailyClaim.Status.FAILED, streak, reward, bonus, ledgerResult);
        }
        return new DailyClaim(DailyClaim.Status.CLAIMED, streak, reward, bonus, ledgerResult);
    }

    private static DailyStatus load(Connection connection, UUID player, LocalDate today) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT streak, best_streak, last_claim_day, grace_days FROM daily_rewards WHERE account_id = ?")) {
            select.setString(1, player.toString());
            try (ResultSet row = select.executeQuery()) {
                if (!row.next()) {
                    return new DailyStatus(0, 0, Optional.empty(), today, 0);
                }
                String last = row.getString(3);
                return new DailyStatus(row.getInt(1), row.getInt(2),
                        Optional.ofNullable(last).map(LocalDate::parse), today, row.getInt(4));
            }
        }
    }

    private static LocalDate today(long epochMillis, ZoneId zone) {
        return LocalDate.ofInstant(Instant.ofEpochMilli(epochMillis), zone);
    }

    private static void requirePlayer(UUID player) {
        Objects.requireNonNull(player, "player");
        if (SystemAccounts.isSystem(player)) {
            throw new IllegalArgumentException("system accounts cannot claim daily rewards: " + player);
        }
    }
}

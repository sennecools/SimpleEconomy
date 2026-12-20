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
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

public final class DailyRewardService {

    private static final int GRACE_EARN_INTERVAL_DAYS = 7;
    private static final int MAX_GRACE_DAYS = 1;

    private final DbExecutor db;
    private final EconomyService economy;
    private final Supplier<EconomyConfig> config;
    private final Clock clock;

    public DailyRewardService(DbExecutor db, EconomyService economy, Supplier<EconomyConfig> config, Clock clock) {
        this.db = Objects.requireNonNull(db, "db");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.config = Objects.requireNonNull(config, "config");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public CompletableFuture<DailyClaim> claim(UUID player) {
        requirePlayer(player);
        DailySettings settings = config.get().daily();
        return StorageFailures.recover(db.write("daily.claim", tx -> claim(tx, player, settings)),
                kind -> DailyClaim.of(switch (kind) {
                    case BUSY -> DailyClaim.Status.BUSY;
                    case UNAVAILABLE -> DailyClaim.Status.UNAVAILABLE;
                    case FAILED -> DailyClaim.Status.FAILED;
                }));
    }

    public CompletableFuture<DailyStatus> status(UUID player) {
        requirePlayer(player);
        ZoneId zone = config.get().daily().zone();
        return db.read("daily.status", connection -> load(connection, player, today(clock.millis(), zone)));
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

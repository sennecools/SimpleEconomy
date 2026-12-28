package com.simpleeconomy.rewards;

import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.config.DailySettings;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.economy.SystemAccounts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DailyRewardServiceTest {

    private static final Instant MONDAY_NOON = Instant.parse("2026-12-07T12:00:00Z");

    @TempDir
    Path dir;
    private RewardsTestKit kit;
    private DailyRewardService daily;
    private final UUID player = UUID.randomUUID();

    @BeforeEach
    void open() throws Exception {
        kit = new RewardsTestKit(dir, MONDAY_NOON);
        daily = new DailyRewardService(kit.db, kit.economy, kit.config::get, kit.clock);
    }

    @AfterEach
    void close() throws Exception {
        kit.assertLedgerConsistent();
        kit.close();
    }

    @Test
    void claimsOncePerDayWithIdempotentLedgerKey() throws Exception {
        DailyClaim first = daily.claim(player).join();
        assertEquals(DailyClaim.Status.CLAIMED, first.status());
        assertEquals(1, first.streak());
        assertEquals(10_000, first.reward());
        assertEquals(0, first.milestoneBonus());
        assertEquals(TransactionResult.Status.SUCCESS, first.ledger().orElseThrow().status());
        assertEquals(10_000, kit.balance(player));

        kit.clock.advance(Duration.ofHours(11));
        DailyClaim again = daily.claim(player).join();
        assertEquals(DailyClaim.Status.ALREADY_CLAIMED, again.status());
        assertEquals(1, again.streak());
        assertTrue(again.ledger().isEmpty());
        assertEquals(10_000, kit.balance(player));
        assertEquals(1, kit.count("SELECT COUNT(*) FROM ledger_tx WHERE idempotency_key = ?",
                "daily:" + player + ":2026-12-07"));
        assertEquals(1, kit.count("SELECT total_claims FROM daily_rewards WHERE account_id = ?", player));
    }

    @Test
    void concurrentClaimsPayExactlyOnce() {
        List<CompletableFuture<DailyClaim>> claims = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            claims.add(daily.claim(player));
        }
        long claimed = claims.stream().map(CompletableFuture::join)
                .filter(claim -> claim.status() == DailyClaim.Status.CLAIMED).count();
        assertEquals(1, claimed);
        assertEquals(10_000, kit.balance(player));
    }

    @Test
    void sevenDayStreakPaysCycleAndMilestoneThenWraps() {
        long expected = 0;
        for (int day = 1; day <= 8; day++) {
            DailyClaim claim = daily.claim(player).join();
            assertEquals(DailyClaim.Status.CLAIMED, claim.status(), "day " + day);
            assertEquals(day, claim.streak());
            long reward = List.of(100L, 150L, 200L, 250L, 300L, 350L, 400L).get((day - 1) % 7) * 100;
            long bonus = day == 7 ? 50_000 : 0;
            assertEquals(reward, claim.reward(), "day " + day);
            assertEquals(bonus, claim.milestoneBonus(), "day " + day);
            expected += reward + bonus;
            kit.clock.advance(Duration.ofDays(1));
        }
        assertEquals(expected, kit.balance(player));
        DailyStatus status = daily.status(player).join();
        assertEquals(8, status.streak());
        assertEquals(8, status.bestStreak());
        assertEquals(Optional.of(LocalDate.parse("2026-12-14")), status.lastClaimDay());
    }

    @Test
    void missedDayResetsStreakButKeepsBest() {
        daily.claim(player).join();
        kit.clock.advance(Duration.ofDays(1));
        assertEquals(2, daily.claim(player).join().streak());
        kit.clock.advance(Duration.ofDays(2));
        DailyClaim afterGap = daily.claim(player).join();
        assertEquals(1, afterGap.streak());
        assertEquals(10_000, afterGap.reward());
        DailyStatus status = daily.status(player).join();
        assertEquals(1, status.streak());
        assertEquals(2, status.bestStreak());
    }

    @Test
    void remindsOnJoinOnlyWhileTodaysRewardIsUnclaimed() {
        DailySettings on = kit.config.get().daily();
        DailySettings off = new DailySettings(on.zone(), on.cycleRewards(), on.milestoneBonuses(),
                on.resetOnMissedDay(), false);
        assertTrue(DailyRewardService.shouldRemind(daily.status(player).join(), on));
        assertFalse(DailyRewardService.shouldRemind(daily.status(player).join(), off));
        daily.claim(player).join();
        assertFalse(DailyRewardService.shouldRemind(daily.status(player).join(), on));
        kit.clock.advance(Duration.ofDays(1));
        assertTrue(DailyRewardService.shouldRemind(daily.status(player).join(), on));
    }

    @Test
    void missedDayContinuesWhenResetDisabled() {
        kit.configure(c -> withDaily(c, new DailySettings(c.daily().zone(), c.daily().cycleRewards(),
                c.daily().milestoneBonuses(), false, true)));
        daily.claim(player).join();
        kit.clock.advance(Duration.ofDays(3));
        assertEquals(2, daily.claim(player).join().streak());
    }

    @Test
    void dayBoundaryFollowsConfiguredZone() throws Exception {
        kit.configure(c -> withDaily(c, new DailySettings(ZoneId.of("Europe/Brussels"), c.daily().cycleRewards(),
                c.daily().milestoneBonuses(), true, true)));
        kit.clock.set(Instant.parse("2026-12-07T22:30:00Z"));
        assertEquals(DailyClaim.Status.CLAIMED, daily.claim(player).join().status());
        kit.clock.set(Instant.parse("2026-12-07T23:30:00Z"));
        DailyClaim nextLocalDay = daily.claim(player).join();
        assertEquals(DailyClaim.Status.CLAIMED, nextLocalDay.status());
        assertEquals(2, nextLocalDay.streak());
        assertEquals(1, kit.count("SELECT COUNT(*) FROM ledger_tx WHERE idempotency_key = ?",
                "daily:" + player + ":2026-12-08"));
    }

    @Test
    void thirtyDayCycleWithCustomMilestones() {
        List<Long> cycle = LongStream.rangeClosed(1, 30).boxed().toList();
        kit.configure(c -> withDaily(c, new DailySettings(c.daily().zone(), cycle, Map.of(14, 1_000L, 30, 5_000L), true, true)));
        long total = 0;
        for (int day = 1; day <= 31; day++) {
            DailyClaim claim = daily.claim(player).join();
            assertEquals(day == 31 ? 1 : day, claim.reward(), "day " + day);
            assertEquals(day == 14 ? 1_000 : day == 30 ? 5_000 : 0, claim.milestoneBonus(), "day " + day);
            total += claim.reward() + claim.milestoneBonus();
            kit.clock.advance(Duration.ofDays(1));
        }
        assertEquals(total, kit.balance(player));
    }

    @Test
    void zeroRewardDayStillAdvancesStreakWithoutLedgerEntry() throws Exception {
        List<Long> cycle = new ArrayList<>(Collections.nCopies(7, 0L));
        cycle.set(1, 500L);
        kit.configure(c -> withDaily(c, new DailySettings(c.daily().zone(), cycle, Map.of(), true, true)));
        DailyClaim first = daily.claim(player).join();
        assertEquals(DailyClaim.Status.CLAIMED, first.status());
        assertTrue(first.ledger().isEmpty());
        assertEquals(DailyClaim.Status.ALREADY_CLAIMED, daily.claim(player).join().status());
        kit.clock.advance(Duration.ofDays(1));
        assertEquals(500, daily.claim(player).join().reward());
        assertEquals(500, kit.balance(player));
        assertEquals(1, kit.count("SELECT COUNT(*) FROM ledger_tx WHERE type = 'DAILY_REWARD'"));
    }

    @Test
    void maxBalanceRejectionPreservesStreak() throws Exception {
        long max = kit.config.get().accounts().maxBalance();
        kit.fund(player, max);
        DailyClaim claim = daily.claim(player).join();
        assertEquals(DailyClaim.Status.FAILED, claim.status());
        assertEquals(1, claim.streak());
        assertEquals(TransactionResult.Status.LIMIT_EXCEEDED, claim.ledger().orElseThrow().status());
        assertEquals(1, kit.count("SELECT COUNT(*) FROM daily_rewards"));
        assertEquals(1, kit.count("SELECT streak FROM daily_rewards WHERE account_id = ?", player));
        assertEquals(max, kit.balance(player));
        DailyStatus status = daily.status(player).join();
        assertEquals(1, status.streak());
        assertTrue(DailyRewardService.shouldRemind(status, kit.config.get().daily()) == false);
        DailyClaim again = daily.claim(player).join();
        assertEquals(DailyClaim.Status.ALREADY_CLAIMED, again.status());
        assertEquals(max, kit.balance(player));
    }

    @Test
    void weeklyGraceDayCoversOneMissedDayAndIsConsumed() throws Exception {
        for (int day = 1; day <= 7; day++) {
            DailyClaim claim = daily.claim(player).join();
            assertEquals(DailyClaim.Status.CLAIMED, claim.status(), "day " + day);
            kit.clock.advance(Duration.ofDays(1));
        }
        DailyStatus afterWeek = daily.status(player).join();
        assertEquals(7, afterWeek.streak());
        assertEquals(1, afterWeek.graceDays());
        kit.clock.advance(Duration.ofDays(1));
        DailyClaim protectedClaim = daily.claim(player).join();
        assertEquals(DailyClaim.Status.CLAIMED, protectedClaim.status());
        assertEquals(8, protectedClaim.streak());
        assertEquals(0, daily.status(player).join().graceDays());
        kit.clock.advance(Duration.ofDays(1));
        kit.clock.advance(Duration.ofDays(1));
        DailyClaim resetClaim = daily.claim(player).join();
        assertEquals(DailyClaim.Status.CLAIMED, resetClaim.status());
        assertEquals(1, resetClaim.streak());
    }

    @Test
    void graceDaysDoNotStackPastOne() {
        for (int day = 1; day <= 14; day++) {
            DailyClaim claim = daily.claim(player).join();
            assertEquals(DailyClaim.Status.CLAIMED, claim.status(), "day " + day);
            assertEquals(day == 7 || day == 14 ? 1 : day > 7 ? 1 : 0, daily.status(player).join().graceDays(),
                    "day " + day);
            kit.clock.advance(Duration.ofDays(1));
        }
        assertEquals(1, daily.status(player).join().graceDays());
    }

    @Test
    void milestoneBonusesEscalateAtDaysSevenFourteenAndTwentyEight() {
        Map<Integer, Long> expected = Map.of(7, 50_000L, 14, 150_000L, 28, 500_000L);
        long total = 0;
        for (int day = 1; day <= 28; day++) {
            DailyClaim claim = daily.claim(player).join();
            assertEquals(DailyClaim.Status.CLAIMED, claim.status(), "day " + day);
            assertEquals(day, claim.streak());
            assertEquals(expected.getOrDefault(day, 0L), claim.milestoneBonus(), "day " + day);
            total += claim.reward() + claim.milestoneBonus();
            kit.clock.advance(Duration.ofDays(1));
        }
        assertEquals(total, kit.balance(player));
    }

    @Test
    void statusOfUnknownPlayerIsEmpty() {
        DailyStatus status = daily.status(player).join();
        assertEquals(new DailyStatus(0, 0, Optional.empty(), LocalDate.parse("2026-12-07")), status);
    }

    @Test
    void systemAccountsCannotClaim() {
        assertThrows(IllegalArgumentException.class, () -> daily.claim(SystemAccounts.MINT));
    }

    @Test
    void staticRulesCoverCycleSizes() {
        for (int size : new int[] {7, 14, 30}) {
            List<Long> cycle = LongStream.range(0, size).map(i -> (i + 1) * 10).boxed().toList();
            DailySettings settings = new DailySettings(ZoneId.of("UTC"), cycle, Map.of(), true, true);
            assertEquals(10, DailyRewardService.rewardFor(1, settings));
            assertEquals(size * 10L, DailyRewardService.rewardFor(size, settings));
            assertEquals(10, DailyRewardService.rewardFor(size + 1, settings));
            assertEquals(20, DailyRewardService.rewardFor(2 * size + 2, settings));
        }
        DailySettings reset = kit.config.get().daily();
        DailySettings keep = new DailySettings(reset.zone(), reset.cycleRewards(), reset.milestoneBonuses(), false, true);
        LocalDate today = LocalDate.parse("2026-12-07");
        assertEquals(1, DailyRewardService.nextStreak(new DailyStatus(0, 0, Optional.empty(), today), reset));
        assertEquals(4, DailyRewardService.nextStreak(new DailyStatus(3, 3, Optional.of(today.minusDays(1)), today), reset));
        assertEquals(3, DailyRewardService.nextStreak(new DailyStatus(3, 3, Optional.of(today), today), reset));
        assertEquals(1, DailyRewardService.nextStreak(new DailyStatus(3, 5, Optional.of(today.minusDays(2)), today), reset));
        assertEquals(4, DailyRewardService.nextStreak(new DailyStatus(3, 5, Optional.of(today.minusDays(2)), today), keep));
        DailyStatus oneMissedWithGrace = new DailyStatus(6, 6, Optional.of(today.minusDays(2)), today, 1);
        assertEquals(7, DailyRewardService.nextStreak(oneMissedWithGrace, reset));
        assertTrue(DailyRewardService.usesGrace(oneMissedWithGrace, reset));
        assertEquals(1, DailyRewardService.graceAfterClaim(oneMissedWithGrace, reset, 7));
        DailyStatus oneMissedNoGrace = new DailyStatus(6, 6, Optional.of(today.minusDays(2)), today, 0);
        assertEquals(1, DailyRewardService.nextStreak(oneMissedNoGrace, reset));
        assertEquals(7, DailyRewardService.nextStreak(oneMissedWithGrace, keep));
        assertFalse(DailyRewardService.usesGrace(oneMissedWithGrace, keep));
        assertThrows(IllegalArgumentException.class, () -> DailyRewardService.rewardFor(0, reset));
    }

    @Test
    void peekReadsOnceAndThenAnswersFromMemory() throws Exception {
        daily.connected(player);
        assertPeekStartsRead();
        DailyStatus unclaimed = new DailyStatus(0, 0, Optional.empty(), LocalDate.parse("2026-12-07"));
        assertEquals(Optional.of(unclaimed), daily.peekOrRequest(player));

        insertRow(player, 3, "2026-12-07");
        assertEquals(Optional.of(unclaimed), daily.peekOrRequest(player));
        awaitReads();
        assertEquals(Optional.of(unclaimed), daily.peekOrRequest(player));
    }

    @Test
    void statusReadFillsThePeekAndAlwaysReadsAgain() throws Exception {
        daily.connected(player);
        assertEquals(0, daily.status(player).join().streak());
        assertEquals(0, daily.peekOrRequest(player).orElseThrow().streak());
        insertRow(player, 3, "2026-12-07");
        assertEquals(3, daily.status(player).join().streak());
        assertEquals(3, daily.peekOrRequest(player).orElseThrow().streak());
    }

    @Test
    void statusJoinsTheReadThatPeekStarted() {
        daily.connected(player);
        CompletableFuture<Void> first = new CompletableFuture<>();
        CompletableFuture<Void> second = new CompletableFuture<>();
        try {
            blockReads(first);
            assertEquals(Optional.empty(), daily.peekOrRequest(player));
            blockReads(second);
            CompletableFuture<DailyStatus> status = daily.status(player);
            assertFalse(status.isDone());
            first.complete(null);
            // A read of its own would still wait behind the second block.
            assertEquals(0, status.orTimeout(10, TimeUnit.SECONDS).join().streak());
        } finally {
            first.complete(null);
            second.complete(null);
        }
    }

    @Test
    void anImportDropsCachedStatusAndPendingReads() throws Exception {
        daily.connected(player);
        assertEquals(0, daily.status(player).join().streak());
        insertRow(player, 40, "2026-12-06");
        CompletableFuture<Void> gate = new CompletableFuture<>();
        CompletableFuture<DailyStatus> pending;
        try {
            blockReads(gate);
            pending = daily.status(player);
            daily.forgetAll();
        } finally {
            gate.complete(null);
        }
        pending.join();
        awaitReads();
        assertPeekStartsRead();
        assertEquals(40, daily.peekOrRequest(player).orElseThrow().streak());
    }

    @Test
    void claimDropsTheKnownStatusAndReadsStartedBeforeIt() {
        daily.connected(player);
        daily.status(player).join();
        CompletableFuture<Void> gate = new CompletableFuture<>();
        CompletableFuture<DailyStatus> before;
        try {
            blockReads(gate);
            before = daily.status(player);
            assertEquals(DailyClaim.Status.CLAIMED, daily.claim(player).join().status());
        } finally {
            gate.complete(null);
        }
        before.join();
        awaitReads();
        assertPeekStartsRead();
        DailyStatus claimed = daily.peekOrRequest(player).orElseThrow();
        assertEquals(1, claimed.streak());
        assertTrue(claimed.claimedToday());
    }

    @Test
    void cancelledClaimObserverDoesNotPreventCacheCleanup() {
        daily.connected(player);
        CompletableFuture<Void> gate = new CompletableFuture<>();
        try {
            kit.db.write("test.block", tx -> gate.join());
            assertTrue(daily.claim(player).cancel(false));
        } finally {
            gate.complete(null);
        }
        kit.db.write("test.sync", tx -> 0).join();
        assertEquals(1, daily.status(player).join().streak());
        assertEquals(1, daily.peekOrRequest(player).orElseThrow().streak());
    }

    @Test
    void peekStaysEmptyWhileAClaimIsOpenEvenAfterRejoining() {
        daily.connected(player);
        daily.status(player).join();
        CompletableFuture<Void> gate = new CompletableFuture<>();
        CompletableFuture<DailyClaim> claim;
        try {
            kit.db.write("test.block", tx -> gate.join());
            claim = daily.claim(player);
            assertEquals(Optional.empty(), daily.peekOrRequest(player));
            daily.disconnected(player);
            daily.connected(player);
            assertEquals(0, daily.status(player).join().streak());
            assertEquals(Optional.empty(), daily.peekOrRequest(player));
        } finally {
            gate.complete(null);
        }
        assertEquals(DailyClaim.Status.CLAIMED, claim.join().status());
        assertPeekStartsRead();
        assertEquals(1, daily.peekOrRequest(player).orElseThrow().streak());
    }

    @Test
    void onlyOnlinePlayersAreRemembered() {
        assertEquals(0, daily.status(player).join().streak());
        assertEquals(Optional.empty(), daily.peekOrRequest(player));
        awaitReads();
        assertEquals(Optional.empty(), daily.peekOrRequest(player));

        daily.connected(player);
        CompletableFuture<Void> gate = new CompletableFuture<>();
        try {
            blockReads(gate);
            assertEquals(Optional.empty(), daily.peekOrRequest(player));
            daily.disconnected(player);
        } finally {
            gate.complete(null);
        }
        awaitReads();
        assertEquals(Optional.empty(), daily.peekOrRequest(player));
        daily.connected(player);
        // A quick read may already be back here, so only the player who left is checked.
        assertThrows(IllegalArgumentException.class, () -> daily.peekOrRequest(SystemAccounts.MINT));
    }

    @Test
    void failedReadsBackOffBeforeTheNextRequest() {
        daily.connected(player);
        rename("daily_rewards", "daily_rewards_away");
        assertPeekStaysEmpty();
        kit.clock.advance(Duration.ofSeconds(5));
        assertPeekStaysEmpty();
        rename("daily_rewards_away", "daily_rewards");
        kit.clock.advance(Duration.ofSeconds(9));
        assertPeekStaysEmpty();
        kit.clock.advance(Duration.ofSeconds(1));
        assertPeekStartsRead();
        assertTrue(daily.peekOrRequest(player).isPresent());
    }

    @Test
    void clockSetBackDoesNotStretchTheBackOff() {
        daily.connected(player);
        rename("daily_rewards", "daily_rewards_away");
        assertPeekStaysEmpty();
        rename("daily_rewards_away", "daily_rewards");
        kit.clock.advance(Duration.ofHours(-1));
        assertPeekStartsRead();
        assertTrue(daily.peekOrRequest(player).isPresent());
    }

    @Test
    void knownStatusFollowsTheServerDayAcrossDstAndZoneChanges() {
        kit.configure(c -> withDaily(c, new DailySettings(ZoneId.of("Europe/Brussels"), c.daily().cycleRewards(),
                c.daily().milestoneBonuses(), true, false)));
        kit.clock.set(Instant.parse("2027-03-27T22:30:00Z"));
        daily.connected(player);
        assertEquals(DailyClaim.Status.CLAIMED, daily.claim(player).join().status());
        daily.status(player).join();
        assertTrue(daily.peekOrRequest(player).orElseThrow().claimedToday());

        kit.clock.set(Instant.parse("2027-03-27T23:00:00Z"));
        DailyStatus nextDay = daily.peekOrRequest(player).orElseThrow();
        assertEquals(LocalDate.parse("2027-03-28"), nextDay.today());
        assertFalse(nextDay.claimedToday());

        kit.clock.set(Instant.parse("2027-03-28T21:59:00Z"));
        assertEquals(LocalDate.parse("2027-03-28"), daily.peekOrRequest(player).orElseThrow().today());
        kit.clock.set(Instant.parse("2027-03-28T22:00:00Z"));
        assertEquals(LocalDate.parse("2027-03-29"), daily.peekOrRequest(player).orElseThrow().today());

        kit.configure(c -> withDaily(c, new DailySettings(ZoneId.of("UTC"), c.daily().cycleRewards(),
                c.daily().milestoneBonuses(), true, false)));
        assertEquals(LocalDate.parse("2027-03-28"), daily.peekOrRequest(player).orElseThrow().today());
    }

    @Test
    void effectiveGraceCountsOnlyProtectionLeftForAnotherMissedDay() {
        DailySettings reset = kit.config.get().daily();
        DailySettings keep = new DailySettings(reset.zone(), reset.cycleRewards(), reset.milestoneBonuses(), false, true);
        LocalDate today = LocalDate.parse("2026-12-07");
        int[] leftByGap = {1, 1, 0, 0, 0};
        for (int gap = 0; gap < leftByGap.length; gap++) {
            DailyStatus status = new DailyStatus(7, 7, Optional.of(today.minusDays(gap)), today, 1);
            assertEquals(leftByGap[gap], DailyRewardService.effectiveGrace(status, reset), "gap " + gap);
            assertEquals(gap == 2, DailyRewardService.usesGrace(status, reset), "gap " + gap);
            assertEquals(0, DailyRewardService.effectiveGrace(status, keep), "gap " + gap);
        }
        assertEquals(1, DailyRewardService.effectiveGrace(
                new DailyStatus(7, 7, Optional.of(today.plusDays(1)), today, 1), reset));
        assertEquals(0, DailyRewardService.effectiveGrace(
                new DailyStatus(6, 6, Optional.of(today.minusDays(1)), today, 0), reset));
        assertEquals(0, DailyRewardService.effectiveGrace(new DailyStatus(0, 0, Optional.empty(), today), reset));
    }

    private void assertPeekStartsRead() {
        CompletableFuture<Void> gate = new CompletableFuture<>();
        try {
            // Without the block a quick read can finish inside the peek, which then rightly returns the status.
            blockReads(gate);
            assertEquals(Optional.empty(), daily.peekOrRequest(player));
        } finally {
            gate.complete(null);
        }
        awaitReads();
    }

    private void assertPeekStaysEmpty() {
        assertEquals(Optional.empty(), daily.peekOrRequest(player));
        awaitReads();
        assertEquals(Optional.empty(), daily.peekOrRequest(player));
        awaitReads();
        assertEquals(Optional.empty(), daily.peekOrRequest(player));
    }

    private void awaitReads() {
        kit.db.read("test.sync", connection -> 0).join();
    }

    private void blockReads(CompletableFuture<Void> gate) {
        kit.db.read("test.block", connection -> gate.join());
    }

    private void insertRow(UUID id, int streak, String day) {
        kit.fund(id, 1);
        update("INSERT INTO daily_rewards (account_id, streak, best_streak, last_claim_day, total_claims, updated_at) "
                + "VALUES ('" + id + "', " + streak + ", " + streak + ", '" + day + "', 1, 0)");
    }

    private void rename(String from, String to) {
        update("ALTER TABLE " + from + " RENAME TO " + to);
    }

    private void update(String sql) {
        kit.db.write("test.update", tx -> {
            try (Statement statement = tx.connection().createStatement()) {
                return statement.executeUpdate(sql);
            }
        }).join();
    }

    private static EconomyConfig withDaily(EconomyConfig c, DailySettings daily) {
        return new EconomyConfig(c.configVersion(), c.currency(), c.accounts(), c.market(), daily, c.coinflip(),
                c.interest(), c.storage(), c.trade(), c.games());
    }
}

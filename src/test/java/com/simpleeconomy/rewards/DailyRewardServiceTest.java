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
    void ledgerRejectionLeavesStreakUntouched() throws Exception {
        kit.fund(player, kit.config.get().accounts().maxBalance());
        DailyClaim claim = daily.claim(player).join();
        assertEquals(DailyClaim.Status.FAILED, claim.status());
        assertEquals(TransactionResult.Status.LIMIT_EXCEEDED, claim.ledger().orElseThrow().status());
        assertEquals(0, kit.count("SELECT COUNT(*) FROM daily_rewards"));
        assertEquals(0, daily.status(player).join().streak());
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
        assertThrows(IllegalArgumentException.class, () -> DailyRewardService.rewardFor(0, reset));
    }

    private static EconomyConfig withDaily(EconomyConfig c, DailySettings daily) {
        return new EconomyConfig(c.configVersion(), c.currency(), c.accounts(), c.market(), daily, c.coinflip(),
                c.interest(), c.storage());
    }
}

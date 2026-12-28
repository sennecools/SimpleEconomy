package com.simpleeconomy.command;

import com.simpleeconomy.api.AccountSnapshot;
import com.simpleeconomy.config.DailySettings;
import com.simpleeconomy.rewards.DailyStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DailyRewardBridgeTest {

    private static final ZoneId BRUSSELS = ZoneId.of("Europe/Brussels");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 28);

    @Test
    void isEmptyWithoutARunningEconomy() {
        assertEquals(Map.of(), DailyRewardBridge.status(null));
    }

    @Test
    void describesAReadyMilestoneDayWithTheBonusInTheTotal() {
        assertEquals(Map.ofEntries(
                Map.entry("claimed", false),
                Map.entry("currentStreak", 6),
                Map.entry("day", 7),
                Map.entry("cycleDay", 7),
                Map.entry("cycleLength", 7),
                Map.entry("reward", "570 coins"),
                Map.entry("bonus", "500 coins"),
                Map.entry("zone", "Europe/Brussels"),
                Map.entry("nextResetAt", millis("2026-12-28T23:00:00Z")),
                Map.entry("nextClaimAt", millis("2026-12-28T23:00:00Z")),
                Map.entry("resetOnMissedDay", true),
                Map.entry("effectiveGrace", 1),
                Map.entry("usesGrace", false)),
                describe(status(6, TODAY.minusDays(1), 1), settings(7, true, BRUSSELS)));
    }

    @Test
    void describesTheRewardOfTodayOnceClaimed() {
        Map<String, Object> values = describe(status(8, TODAY, 1), settings(7, true, BRUSSELS));

        assertEquals(true, values.get("claimed"));
        assertEquals(8, values.get("currentStreak"));
        assertEquals(8, values.get("day"));
        assertEquals(1, values.get("cycleDay"));
        assertEquals("10 coins", values.get("reward"));
        assertFalse(values.containsKey("bonus"));
        assertEquals(1, values.get("effectiveGrace"));
        assertEquals(millis("2026-12-28T23:00:00Z"), values.get("nextClaimAt"));
    }

    @Test
    void startsAtDayOneForANewPlayer() {
        Map<String, Object> values = describe(
                new DailyStatus(0, 0, Optional.empty(), TODAY), settings(7, true, BRUSSELS));

        assertEquals(false, values.get("claimed"));
        assertEquals(0, values.get("currentStreak"));
        assertEquals(1, values.get("day"));
        assertEquals(1, values.get("cycleDay"));
    }

    @Test
    void keepsTheStreakWhileGraceCoversTheMissedDay() {
        Map<String, Object> values = describe(status(8, TODAY.minusDays(2), 1), settings(7, true, BRUSSELS));

        assertEquals(8, values.get("currentStreak"));
        assertEquals(9, values.get("day"));
        assertEquals(true, values.get("usesGrace"));
        assertEquals(0, values.get("effectiveGrace"));
    }

    @Test
    void showsALostStreakAsZeroBeforeTheNextClaim() {
        Map<String, Object> values = describe(status(8, TODAY.minusDays(3), 1), settings(7, true, BRUSSELS));

        assertEquals(0, values.get("currentStreak"));
        assertEquals(1, values.get("day"));
        assertEquals(false, values.get("usesGrace"));
        assertEquals(0, values.get("effectiveGrace"));
    }

    @Test
    void keepsTheStreakWithoutGraceWhenMissedDaysDoNotReset() {
        Map<String, Object> values = describe(status(8, TODAY.minusDays(20), 1), settings(7, false, BRUSSELS));

        assertEquals(8, values.get("currentStreak"));
        assertEquals(9, values.get("day"));
        assertEquals(false, values.get("resetOnMissedDay"));
        assertEquals(false, values.get("usesGrace"));
        assertEquals(0, values.get("effectiveGrace"));
    }

    @ParameterizedTest
    @ValueSource(ints = {7, 14, 30})
    void wrapsTheCycleButNotTheDay(int length) {
        DailySettings settings = settings(length, true, BRUSSELS);
        Map<String, Object> last = describe(status(length, TODAY, 0), settings);
        Map<String, Object> wrapped = describe(status(length, TODAY.minusDays(1), 0), settings);

        assertEquals(length, last.get("cycleDay"));
        assertEquals(length, last.get("cycleLength"));
        assertEquals(length + 1, wrapped.get("day"));
        assertEquals(1, wrapped.get("cycleDay"));
    }

    @Test
    void opensTheNextClaimAfterALastClaimInTheFuture() {
        Map<String, Object> values = describe(status(3, TODAY.plusDays(2), 0), settings(7, true, BRUSSELS));

        assertEquals(true, values.get("claimed"));
        assertEquals(3, values.get("currentStreak"));
        assertEquals(millis("2026-12-28T23:00:00Z"), values.get("nextResetAt"));
        assertEquals(millis("2026-12-30T23:00:00Z"), values.get("nextClaimAt"));
    }

    @Test
    void followsTheServerZoneThroughDaylightSaving() {
        assertEquals(millis("2027-03-27T23:00:00Z"), resetAfter(LocalDate.of(2027, 3, 27), BRUSSELS));
        assertEquals(millis("2027-03-28T22:00:00Z"), resetAfter(LocalDate.of(2027, 3, 28), BRUSSELS));
        // São Paulo skipped midnight on 4 November 2018.
        assertEquals(millis("2018-11-04T03:00:00Z"),
                resetAfter(LocalDate.of(2018, 11, 3), ZoneId.of("America/Sao_Paulo")));
    }

    @Test
    void cannotBeChangedByTheCaller() {
        Map<String, Object> values = describe(status(1, TODAY, 0), settings(7, true, BRUSSELS));

        assertThrows(UnsupportedOperationException.class, () -> values.put("claimed", false));
    }

    @Test
    void leavesThePayoutOutWithoutAKnownAccount() {
        DailyStatus ready = status(1, TODAY.minusDays(1), 0);

        assertEquals(Optional.empty(), DailyRewardBridge.payoutMayBeBlocked(
                ready, settings(7, true, BRUSSELS), Optional.empty(), 0));
        assertFalse(describe(ready, settings(7, true, BRUSSELS)).containsKey("payoutMayBeBlocked"));
    }

    @Test
    void leavesThePayoutOutOnceClaimed() {
        assertEquals(Optional.empty(), blocked(status(2, TODAY, 0), 1_000, 1_000));
        assertEquals(Optional.empty(), blocked(status(2, TODAY.plusDays(2), 0), 1_000, 1_000));
    }

    @Test
    void allowsAPayoutThatExactlyReachesTheLimit() {
        DailyStatus dayTwo = status(1, TODAY.minusDays(1), 0);

        assertEquals(Optional.of(false), blocked(dayTwo, 980, 1_000));
        assertEquals(Optional.of(true), blocked(dayTwo, 981, 1_000));
        assertEquals(Optional.of(true), blocked(dayTwo, 1_000, 1_000));
    }

    @Test
    void countsTheMilestoneBonusTowardsTheLimit() {
        DailyStatus daySeven = status(6, TODAY.minusDays(1), 0);

        assertEquals(Optional.of(false), blocked(daySeven, 430, 1_000));
        assertEquals(Optional.of(true), blocked(daySeven, 431, 1_000));
    }

    @Test
    void comparesWithTheLimitWithoutOverflow() {
        DailyStatus dayTwo = status(1, TODAY.minusDays(1), 0);

        assertEquals(Optional.of(true), blocked(dayTwo, Long.MAX_VALUE, Long.MAX_VALUE));
        assertEquals(Optional.of(false), blocked(dayTwo, Long.MAX_VALUE - 20, Long.MAX_VALUE));
        assertEquals(Optional.of(true), blocked(dayTwo, Long.MAX_VALUE, 0));
        assertEquals(Optional.of(true), blocked(dayTwo, 0, 0));
    }

    @Test
    void blocksATotalThatDoesNotFitInALong() {
        DailySettings huge = new DailySettings(BRUSSELS, Collections.nCopies(7, Long.MAX_VALUE),
                Map.of(7, Long.MAX_VALUE), true, true);

        assertEquals(Optional.of(true), DailyRewardBridge.payoutMayBeBlocked(
                status(6, TODAY.minusDays(1), 0), huge, account(0), Long.MAX_VALUE));
        assertEquals(Optional.of(false), DailyRewardBridge.payoutMayBeBlocked(
                status(1, TODAY.minusDays(1), 0), huge, account(0), Long.MAX_VALUE));
    }

    @Test
    void neverBlocksADayWithoutCoins() {
        DailySettings free = new DailySettings(BRUSSELS, Collections.nCopies(7, 0L), Map.of(), true, true);

        assertEquals(Optional.of(false), DailyRewardBridge.payoutMayBeBlocked(
                status(1, TODAY.minusDays(1), 0), free, account(2_000), 1_000));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void passesAKnownPayoutAnswerOn(boolean blocked) {
        Map<String, Object> values = DailyRewardBridge.describe(status(1, TODAY.minusDays(1), 0),
                settings(7, true, BRUSSELS), Long::toString, Optional.of(blocked));

        assertEquals(blocked, values.get("payoutMayBeBlocked"));
    }

    private static Optional<Boolean> blocked(DailyStatus status, long balance, long maxBalance) {
        return DailyRewardBridge.payoutMayBeBlocked(status, settings(7, true, BRUSSELS), account(balance), maxBalance);
    }

    private static Optional<AccountSnapshot> account(long balance) {
        return Optional.of(new AccountSnapshot(new UUID(0, 1), Optional.empty(), balance, 0, 0));
    }

    private static Object resetAfter(LocalDate today, ZoneId zone) {
        return describe(new DailyStatus(0, 0, Optional.empty(), today), settings(7, true, zone)).get("nextResetAt");
    }

    private static Map<String, Object> describe(DailyStatus status, DailySettings settings) {
        return DailyRewardBridge.describe(status, settings, amount -> amount + " coins", Optional.empty());
    }

    private static DailyStatus status(int streak, LocalDate lastClaim, int grace) {
        return new DailyStatus(streak, streak, Optional.of(lastClaim), TODAY, grace);
    }

    private static DailySettings settings(int length, boolean resetOnMissedDay, ZoneId zone) {
        return new DailySettings(zone, LongStream.rangeClosed(1, length).map(day -> day * 10).boxed().toList(),
                Map.of(7, 500L), resetOnMissedDay, true);
    }

    private static long millis(String instant) {
        return Instant.parse(instant).toEpochMilli();
    }
}

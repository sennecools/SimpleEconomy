package com.simpleeconomy.ui;

import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.api.TransactionType;
import com.simpleeconomy.config.DailySettings;
import com.simpleeconomy.rewards.DailyClaim;
import com.simpleeconomy.rewards.DailyStatus;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DailyScreenTest {
    private static final LocalDate TODAY = LocalDate.parse("2026-12-28");
    private static final String RESETS = "Missing a day resets your streak";
    private static final String COVERED = "Your grace day covers one missed day";
    private static final String IN_USE = "Grace day in use, claim today to keep your streak";
    private static final String LOST = "Streak lost, your next claim starts at day 1";
    private static final String LIMIT = "Balance limit: this may pay no coins";
    private static final String USES_DAY = "Claiming still uses up today's reward";
    private static final String KEEPS = "Missed days do not reset your streak";

    @BeforeAll
    static void bootstrapMinecraft() {
        MenuTestKit.bootstrap();
    }

    @Test
    void addsTheResetAndMissRuleAfterTheExistingLines() {
        assertEquals(List.of("Current: 6", "Best: 9", "Grace days: 1", "Time zone: Europe/Brussels",
                        "Next reset: 2026-12-29 00:00 (UTC+01:00)", COVERED),
                lore(new DailyStatus(6, 9, Optional.of(TODAY.minusDays(1)), TODAY, 1),
                        settings("Europe/Brussels", true)));
    }

    @Test
    void showsTheUtcOffsetAsNumbers() {
        assertEquals("Next reset: 2026-12-29 00:00 (UTC+00:00)",
                lore(new DailyStatus(0, 0, Optional.empty(), TODAY), settings("UTC", true)).get(4));
    }

    @Test
    void usesTheOffsetOfTheResetWhenTheClockChanges() {
        assertReset("2026-03-28", "Europe/Brussels", "2026-03-28T23:00:00Z", "2026-03-29 00:00 (UTC+01:00)");
        assertReset("2026-03-29", "Europe/Brussels", "2026-03-29T22:00:00Z", "2026-03-30 00:00 (UTC+02:00)");
        assertReset("2026-10-24", "Europe/Brussels", "2026-10-24T22:00:00Z", "2026-10-25 00:00 (UTC+02:00)");
        assertReset("2026-10-25", "Europe/Brussels", "2026-10-25T23:00:00Z", "2026-10-26 00:00 (UTC+01:00)");
    }

    @Test
    void resetsAtTheFirstMomentOfADayWithoutMidnight() {
        assertReset("2018-11-03", "America/Sao_Paulo", "2018-11-04T03:00:00Z", "2018-11-04 01:00 (UTC-02:00)");
    }

    @Test
    void waitsForTheDayAfterAFutureClaim() {
        DailyStatus status = new DailyStatus(3, 3, Optional.of(TODAY.plusDays(1)), TODAY);

        assertEquals(Instant.parse("2026-12-30T00:00:00Z"),
                DailyScreen.nextReset(status, ZoneId.of("UTC")).toInstant());
    }

    @Test
    void namesTheNextClaimInsteadOfTomorrowAfterAFutureClaim() {
        Drawn drawn = calendar(claimed(3, -1, 0), false);

        assertEquals(List.of("Reward: 200 coins", "Next claim: 2026-12-30 00:00 (UTC+00:00)"), drawn.lore(4));
        assertEquals("Next claim: 2026-12-30 00:00 (UTC+00:00)", drawn.lore(8).get(4));
        assertTrue(drawn.lore(13).contains("Upcoming"));
        assertEquals(Set.of(), drawn.clickable);
    }

    @Test
    void keepsTomorrowAndTheResetAfterAClaimToday() {
        Drawn drawn = calendar(claimed(3, 0, 0), false);

        assertEquals(List.of("Reward: 200 coins", "Come back tomorrow"), drawn.lore(4));
        assertEquals("Next reset: 2026-12-29 00:00 (UTC+00:00)", drawn.lore(8).get(4));
        assertTrue(drawn.lore(13).contains("Tomorrow"));
    }

    @Test
    void warnsThatAMissedDayResetsWithoutGrace() {
        assertEquals(RESETS, missRule(new DailyStatus(0, 0, Optional.empty(), TODAY), true));
        assertEquals(RESETS, missRule(claimed(3, 0, 0), true));
        assertEquals(RESETS, missRule(claimed(3, 1, 0), true));
    }

    @Test
    void separatesAvailableGraceFromGraceInUse() {
        assertEquals(COVERED, missRule(claimed(7, 0, 1), true));
        assertEquals(COVERED, missRule(claimed(7, 1, 1), true));
        assertEquals(IN_USE, missRule(claimed(7, 2, 1), true));
    }

    @Test
    void saysWhenTheStreakIsAlreadyLost() {
        assertEquals(LOST, missRule(claimed(3, 2, 0), true));
        assertEquals(LOST, missRule(claimed(7, 3, 1), true));
    }

    @Test
    void neverWarnsWhenResetsAreDisabled() {
        assertEquals(KEEPS, missRule(claimed(7, 0, 1), false));
        assertEquals(KEEPS, missRule(claimed(7, 2, 1), false));
        assertEquals(KEEPS, missRule(claimed(7, 5, 0), false));
        assertEquals("Current: 7", lore(claimed(7, 5, 0), settings("UTC", false)).getFirst());
    }

    @Test
    void warnsOnBothClaimButtonsAndKeepsThemClickable() {
        Drawn drawn = calendar(claimed(2, 1, 0), true);

        assertEquals(List.of("Reward: 200 coins", LIMIT, USES_DAY, "Click to claim"), drawn.lore(4));
        assertEquals(List.of("Reward: 200 coins", LIMIT, USES_DAY, "Click to claim"), drawn.lore(12));
        assertEquals(Set.of(4, 12), drawn.clickable);
        assertEquals(List.of("Reward: 250 coins", "Upcoming"), drawn.lore(13));
    }

    @Test
    void staysQuietWhenThePayoutFits() {
        Drawn drawn = calendar(claimed(2, 1, 0), false);

        assertEquals(List.of("Reward: 200 coins", "Click to claim"), drawn.lore(4));
        assertEquals(List.of("Reward: 200 coins", "Click to claim"), drawn.lore(12));
        assertEquals(Set.of(4, 12), drawn.clickable);
    }

    @Test
    void saysThatNothingWasPaidWhenTheLimitBlockedTheClaim() {
        assertEquals("No coins paid, the reward would go over the balance limit. Day 7 still counts for your streak",
                DailyScreen.failure(failed(TransactionResult.Status.LIMIT_EXCEEDED)));
        assertEquals("Could not claim your daily reward",
                DailyScreen.failure(failed(TransactionResult.Status.FAILED)));
    }

    private static DailyClaim failed(TransactionResult.Status status) {
        return new DailyClaim(DailyClaim.Status.FAILED, 7, 400, 0,
                Optional.of(TransactionResult.rejected(status, TransactionType.DAILY_REWARD, 400)));
    }

    private static Drawn calendar(DailyStatus status, boolean payoutMayBeBlocked) {
        Drawn drawn = new Drawn();
        new DailyScreen(settings("UTC", true)).drawCalendar(
                drawn, status, amount -> amount + " coins", payoutMayBeBlocked);
        return drawn;
    }

    private static final class Drawn implements MenuCanvas {
        private final Map<Integer, ItemStack> icons = new HashMap<>();
        private final Set<Integer> clickable = new HashSet<>();

        List<String> lore(int slot) {
            return icons.get(slot).get(DataComponents.LORE).lines().stream().map(Component::getString).toList();
        }

        @Override
        public void set(int slot, ItemStack icon, Consumer<MenuClick> onClick) {
            icons.put(slot, icon);
            clickable.add(slot);
        }

        @Override
        public void set(int slot, ItemStack icon) {
            icons.put(slot, icon);
        }

        @Override
        public void set(int slot, ItemStack icon, Consumer<MenuClick> onClick, Consumer<MenuClick> onShiftClick) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void fill(ItemStack filler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ServerPlayer viewer() {
            throw new UnsupportedOperationException();
        }
    }

    private static void assertReset(String today, String zone, String instant, String text) {
        DailyStatus status = new DailyStatus(0, 0, Optional.empty(), LocalDate.parse(today));
        assertEquals(Instant.parse(instant), DailyScreen.nextReset(status, ZoneId.of(zone)).toInstant());
        assertEquals("Next reset: " + text, lore(status, settings(zone, true)).get(4));
    }

    private static DailyStatus claimed(int streak, int daysAgo, int grace) {
        return new DailyStatus(streak, streak, Optional.of(TODAY.minusDays(daysAgo)), TODAY, grace);
    }

    private static String missRule(DailyStatus status, boolean resetOnMissedDay) {
        return lore(status, settings("UTC", resetOnMissedDay)).getLast();
    }

    private static List<String> lore(DailyStatus status, DailySettings settings) {
        return DailyScreen.streakLore(status, settings).stream().map(Component::getString).toList();
    }

    private static DailySettings settings(String zone, boolean resetOnMissedDay) {
        return new DailySettings(ZoneId.of(zone), List.of(100L, 150L, 200L, 250L, 300L, 350L, 400L), Map.of(),
                resetOnMissedDay, true);
    }
}

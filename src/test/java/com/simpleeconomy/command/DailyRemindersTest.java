package com.simpleeconomy.command;

import com.google.gson.JsonObject;
import com.simpleeconomy.config.DailySettings;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DailyRemindersTest {

    private static final DailySettings SETTINGS = new DailySettings(ZoneId.of("UTC"),
            List.of(100L, 150L, 200L, 250L, 300L, 350L, 500L), Map.of(7, 1_000L, 30, 5_000L), true, true);

    private static JsonObject card(int day, DailySettings settings) {
        return DailyReminders.card(day, settings, amount -> amount + " coins");
    }

    @Test
    void tellsTheStreakCycleTomorrowAndCycleBonus() {
        JsonObject card = card(5, SETTINGS);

        assertEquals("Day 5 of your streak", card.get("text").getAsString());
        assertEquals("300 coins", card.get("money").getAsString());
        assertEquals(5, card.get("day").getAsInt());
        assertEquals(7, card.get("cycle").getAsInt());
        assertEquals("+350 coins", card.get("tomorrow").getAsString());
        assertTrue(card.get("bonus").getAsBoolean());
    }

    @Test
    void addsTomorrowsMilestoneBonus() {
        assertEquals("+1500 coins", card(6, SETTINGS).get("tomorrow").getAsString());
        assertEquals("1500 coins", card(7, SETTINGS).get("money").getAsString());
    }

    @Test
    void looksForTheBonusOnTheLastDayOfTheCurrentCycle() {
        assertEquals("+100 coins", card(7, SETTINGS).get("tomorrow").getAsString());
        assertTrue(card(7, SETTINGS).get("bonus").getAsBoolean());
        assertFalse(card(8, SETTINGS).get("bonus").getAsBoolean());
        assertEquals(8, card(8, SETTINGS).get("day").getAsInt());
    }

    @Test
    void leavesOutRewardsOfNothing() {
        DailySettings free = new DailySettings(ZoneId.of("UTC"),
                List.of(0L, 0L, 0L, 0L, 0L, 0L, 0L), Map.of(), true, true);

        JsonObject card = card(1, free);

        assertFalse(card.has("money"));
        assertFalse(card.has("tomorrow"));
        assertFalse(card.get("bonus").getAsBoolean());
    }
}

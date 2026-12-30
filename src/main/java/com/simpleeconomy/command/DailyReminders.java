package com.simpleeconomy.command;

import com.google.gson.JsonObject;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.SimpleEconomy;
import com.simpleeconomy.config.DailySettings;
import com.simpleeconomy.rewards.DailyRewardService;
import com.simpleeconomy.ui.DailyReminder;
import com.simpleeconomy.ui.Feedback;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongFunction;

/** Reminds joining players of an unclaimed daily reward, after the other login messages; main thread only. */
final class DailyReminders {

    private static final int DELAY_TICKS = 40;

    private final Map<UUID, Integer> dueTicks = new HashMap<>();

    void schedule(UUID player, int currentTick) {
        dueTicks.put(player, currentTick + DELAY_TICKS);
    }

    void tick(EconomyRuntime runtime) {
        int now = runtime.server().getTickCount();
        for (Iterator<Map.Entry<UUID, Integer>> due = dueTicks.entrySet().iterator(); due.hasNext();) {
            Map.Entry<UUID, Integer> entry = due.next();
            if (entry.getValue() <= now) {
                due.remove();
                ServerPlayer player = runtime.server().getPlayerList().getPlayer(entry.getKey());
                if (player != null && Permissions.check(player, Permissions.DAILY)
                        && NoticePreferences.wants(player, NoticePreferences.DAILY_REWARD)) {
                    remind(runtime, player);
                }
            }
        }
    }

    private static void remind(EconomyRuntime runtime, ServerPlayer player) {
        runtime.daily().status(player.getUUID()).whenCompleteAsync((status, failure) -> {
            if (failure != null) {
                SimpleEconomy.LOGGER.warn("Could not check the daily reward of {}", player.getUUID(), failure);
                return;
            }
            DailySettings settings = runtime.config().current().daily();
            // Asked again, because the player can switch it off while the status is read.
            if (runtime.server().isSameThread() && !player.hasDisconnected()
                    && NoticePreferences.wants(player, NoticePreferences.DAILY_REWARD)
                    && DailyRewardService.shouldRemind(status, settings)) {
                int day = DailyRewardService.nextStreak(status, settings);
                Feedback.info(player, DailyReminder.message(day));
                JsonObject card = card(day, settings, runtime.economy()::format);
                NoticePreferences.show(player, NoticePreferences.DAILY_REWARD, card);
            }
        }, runtime.mainThread());
    }

    static JsonObject card(int day, DailySettings settings, LongFunction<String> money) {
        JsonObject card = NoticeLines.card("Day " + day + " of your streak");
        long coins = coins(day, settings);
        if (coins > 0) {
            card.addProperty("money", money.apply(coins));
        }
        int cycle = settings.cycleRewards().size();
        card.addProperty("day", day);
        card.addProperty("cycle", cycle);
        long tomorrow = coins(day + 1, settings);
        if (tomorrow > 0) {
            card.addProperty("tomorrow", "+" + money.apply(tomorrow));
        }
        int lastDay = ((day - 1) / cycle + 1) * cycle;
        card.addProperty("bonus", settings.milestoneBonuses().getOrDefault(lastDay, 0L) > 0);
        return card;
    }

    private static long coins(int day, DailySettings settings) {
        return Money.add(DailyRewardService.rewardFor(day, settings),
                settings.milestoneBonuses().getOrDefault(day, 0L));
    }
}

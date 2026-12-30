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
                JsonObject card = NoticeLines.card("Day " + day + " of your streak");
                long coins = Money.add(DailyRewardService.rewardFor(day, settings),
                        settings.milestoneBonuses().getOrDefault(day, 0L));
                if (coins > 0) {
                    card.addProperty("money", runtime.economy().format(coins));
                }
                NoticePreferences.show(player, NoticePreferences.DAILY_REWARD, card);
            }
        }, runtime.mainThread());
    }
}

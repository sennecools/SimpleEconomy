package com.simpleeconomy.command;

import com.simpleeconomy.SimpleEconomy;
import com.simpleeconomy.api.AccountSnapshot;
import com.simpleeconomy.config.DailySettings;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.rewards.DailyRewardService;
import com.simpleeconomy.rewards.DailyStatus;
import net.minecraft.server.level.ServerPlayer;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongFunction;

/** A player's own daily reward as plain Java values; Better-UI finds this by reflection. Main thread only. */
public final class DailyRewardBridge {

    private static boolean failureLogged;

    private DailyRewardBridge() {
    }

    /** Empty while the status is still being read, and for anyone who cannot use /daily now. */
    public static Map<String, Object> status(ServerPlayer player) {
        EconomyRuntime runtime = EconomyRuntime.current().orElse(null);
        if (runtime == null || player == null || !runtime.server().isSameThread() || runtime.stopping()
                || player.hasDisconnected()
                || runtime.server().getPlayerList().getPlayer(player.getUUID()) != player
                || !Permissions.check(player, Permissions.DAILY)) {
            return Map.of();
        }
        try {
            DailySettings settings = runtime.config().current().daily();
            return runtime.daily().peekOrRequest(player.getUUID())
                    .map(status -> describe(status, settings, runtime.economy()::format,
                            payoutMayBeBlocked(runtime, player.getUUID(), status, settings)))
                    .orElseGet(Map::of);
        } catch (RuntimeException failure) {
            if (!failureLogged) {
                failureLogged = true;
                SimpleEconomy.LOGGER.warn("Could not describe the daily reward of {}", player.getUUID(), failure);
            }
            return Map.of();
        }
    }

    /** Whether the balance limit may stop today's payout, from memory only; empty once claimed or without an account. */
    public static Optional<Boolean> payoutMayBeBlocked(EconomyRuntime runtime, UUID player, DailyStatus status,
                                                       DailySettings settings) {
        return payoutMayBeBlocked(status, settings, runtime.economy().getAccountSnapshot(player),
                runtime.config().current().accounts().maxBalance());
    }

    static Optional<Boolean> payoutMayBeBlocked(DailyStatus status, DailySettings settings,
                                                Optional<AccountSnapshot> account, long maxBalance) {
        if (lastClaimFromToday(status).isPresent() || account.isEmpty()) {
            return Optional.empty();
        }
        int day = DailyRewardService.nextStreak(status, settings);
        long reward = DailyRewardService.rewardFor(day, settings);
        long bonus = settings.milestoneBonuses().getOrDefault(day, 0L);
        long room = maxBalance - account.get().balance();
        // A day without coins posts nothing; reward and bonus are never added because their sum can overflow.
        return Optional.of((reward > 0 || bonus > 0) && (reward > room || bonus > room - reward));
    }

    static Map<String, Object> describe(DailyStatus status, DailySettings settings, LongFunction<String> money,
                                        Optional<Boolean> payoutMayBeBlocked) {
        LocalDate today = status.today();
        LocalDate lastClaim = lastClaimFromToday(status).orElse(null);
        boolean claimed = lastClaim != null;
        int day = DailyRewardService.nextStreak(status, settings);
        int cycleLength = settings.cycleRewards().size();
        long bonus = settings.milestoneBonuses().getOrDefault(day, 0L);

        Map<String, Object> values = new HashMap<>();
        values.put("claimed", claimed);
        values.put("currentStreak", claimed ? day : day - 1);
        values.put("day", day);
        values.put("cycleDay", (day - 1) % cycleLength + 1);
        values.put("cycleLength", cycleLength);
        values.put("reward", money.apply(Money.add(DailyRewardService.rewardFor(day, settings), bonus)));
        if (bonus > 0) {
            values.put("bonus", money.apply(bonus));
        }
        values.put("zone", settings.zone().getId());
        values.put("nextResetAt", startOfDayAfter(today, settings.zone()));
        values.put("nextClaimAt", startOfDayAfter(claimed ? lastClaim : today, settings.zone()));
        values.put("resetOnMissedDay", settings.resetOnMissedDay());
        values.put("effectiveGrace", DailyRewardService.effectiveGrace(status, settings));
        values.put("usesGrace", DailyRewardService.usesGrace(status, settings));
        payoutMayBeBlocked.ifPresent(blocked -> values.put("payoutMayBeBlocked", blocked));
        return Map.copyOf(values);
    }

    // A clock or zone change can leave the last claim in the future; the next one then opens after that day.
    private static Optional<LocalDate> lastClaimFromToday(DailyStatus status) {
        return status.lastClaimDay().filter(day -> !day.isBefore(status.today()));
    }

    private static long startOfDayAfter(LocalDate day, ZoneId zone) {
        return day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
    }
}

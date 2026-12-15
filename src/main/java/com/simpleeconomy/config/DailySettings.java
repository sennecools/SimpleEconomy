package com.simpleeconomy.config;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;

public record DailySettings(ZoneId zone, List<Long> cycleRewards, Map<Integer, Long> milestoneBonuses,
        boolean resetOnMissedDay, boolean remindOnJoin) {

    public DailySettings {
        Checks.required("daily.zone", zone);
        Checks.required("daily.cycleRewards", cycleRewards);
        Checks.required("daily.milestoneBonuses", milestoneBonuses);
        int days = cycleRewards.size();
        if (days != 7 && days != 14 && days != 30) {
            throw Checks.invalid("daily.cycleRewards", "must have 7, 14 or 30 entries, found " + days);
        }
        for (int i = 0; i < days; i++) {
            String path = "daily.cycleRewards[" + i + "]";
            Checks.atLeast(path, Checks.required(path, cycleRewards.get(i)), 0);
        }
        milestoneBonuses.forEach((day, bonus) -> {
            String path = "daily.milestoneBonuses." + day;
            Checks.atLeast(path, Checks.required(path, day), 1);
            Checks.atLeast(path, Checks.required(path, bonus), 0);
        });
        cycleRewards = List.copyOf(cycleRewards);
        milestoneBonuses = Map.copyOf(milestoneBonuses);
    }
}

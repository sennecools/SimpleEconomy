package com.simpleeconomy.rewards;

import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;

public record DailyStatus(int streak, int bestStreak, Optional<LocalDate> lastClaimDay, LocalDate today) {
    public DailyStatus {
        Objects.requireNonNull(lastClaimDay, "lastClaimDay");
        Objects.requireNonNull(today, "today");
        if (streak < 0 || bestStreak < streak) {
            throw new IllegalArgumentException("invalid streak " + streak + " / best " + bestStreak);
        }
    }

    boolean claimedToday() {
        return lastClaimDay.isPresent() && !lastClaimDay.get().isBefore(today);
    }
}

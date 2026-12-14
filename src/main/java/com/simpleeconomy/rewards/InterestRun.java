package com.simpleeconomy.rewards;

import java.util.Objects;

public record InterestRun(String isoWeek, boolean alreadyCompleted, int paid, long totalPaid) {
    public InterestRun {
        Objects.requireNonNull(isoWeek, "isoWeek");
    }
}

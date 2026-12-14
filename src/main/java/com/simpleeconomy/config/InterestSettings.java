package com.simpleeconomy.config;

public record InterestSettings(boolean enabled, int rateBps, long maxPayout, long minimumBalance) {

    public InterestSettings {
        Checks.within("interest.rateBps", rateBps, 0, 10_000);
        Checks.atLeast("interest.maxPayout", maxPayout, 0);
        Checks.atLeast("interest.minimumBalance", minimumBalance, 0);
    }
}

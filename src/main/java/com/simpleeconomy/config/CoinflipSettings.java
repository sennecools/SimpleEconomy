package com.simpleeconomy.config;

public record CoinflipSettings(boolean enabled, long minStake, long maxStake, int houseFeeBps,
        long challengeTimeoutSeconds, int maxOpenChallengesPerPlayer, int animationTicks) {

    public CoinflipSettings {
        Checks.atLeast("coinflip.minStake", minStake, 1);
        Checks.atLeast("coinflip.maxStake", maxStake, 1);
        if (minStake > maxStake) {
            throw Checks.invalid("coinflip.minStake", "must not exceed coinflip.maxStake");
        }
        Checks.within("coinflip.houseFeeBps", houseFeeBps, 0, 10_000);
        Checks.atLeast("coinflip.challengeTimeoutSeconds", challengeTimeoutSeconds, 1);
        Checks.atLeast("coinflip.maxOpenChallengesPerPlayer", maxOpenChallengesPerPlayer, 0);
        Checks.atLeast("coinflip.animationTicks", animationTicks, 0);
    }
}

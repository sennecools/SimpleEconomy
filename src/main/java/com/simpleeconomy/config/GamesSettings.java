package com.simpleeconomy.config;

import com.simpleeconomy.core.Money;

public record GamesSettings(PigRace pigRace, ConnectFour connectFour) {

    public GamesSettings {
        Checks.required("games.pigRace", pigRace);
        Checks.required("games.connectFour", connectFour);
    }

    /** Takes the money of the file, so that the default stakes fit its decimals. */
    public static GamesSettings defaults(Money money) {
        long minStake = money.ofWhole(10);
        long maxStake = money.ofWhole(100_000);
        return new GamesSettings(new PigRace(true, minStake, maxStake, 0, 40, 12, 120),
                new ConnectFour(true, minStake, maxStake, 0, 30, 10, 30, 60, 30));
    }

    public record PigRace(boolean enabled, long minStake, long maxStake, int houseFeeBps,
            int joinSeconds, int raceSeconds, int announceEverySeconds) {

        public PigRace {
            stakes("games.pigRace", minStake, maxStake, houseFeeBps);
            Checks.within("games.pigRace.joinSeconds", joinSeconds, 10, 300);
            Checks.within("games.pigRace.raceSeconds", raceSeconds, 10, 15);
            Checks.within("games.pigRace.announceEverySeconds", announceEverySeconds, 0, 3_600);
        }
    }

    public record ConnectFour(boolean enabled, long minStake, long maxStake, int houseFeeBps,
            int turnSeconds, int warnSeconds, int disconnectGraceSeconds, int requestSeconds, int cooldownSeconds) {

        public ConnectFour {
            stakes("games.connectFour", minStake, maxStake, houseFeeBps);
            Checks.within("games.connectFour.turnSeconds", turnSeconds, 10, 300);
            Checks.within("games.connectFour.warnSeconds", warnSeconds, 0, turnSeconds);
            Checks.within("games.connectFour.disconnectGraceSeconds", disconnectGraceSeconds, 0, 300);
            Checks.within("games.connectFour.requestSeconds", requestSeconds, 10, 600);
            Checks.within("games.connectFour.cooldownSeconds", cooldownSeconds, 0, 3_600);
        }
    }

    private static void stakes(String path, long minStake, long maxStake, int houseFeeBps) {
        Checks.atLeast(path + ".minStake", minStake, 1);
        Checks.atLeast(path + ".maxStake", maxStake, 1);
        if (minStake > maxStake) {
            throw Checks.invalid(path + ".minStake", "must not exceed " + path + ".maxStake");
        }
        Checks.within(path + ".houseFeeBps", houseFeeBps, 0, 10_000);
    }
}

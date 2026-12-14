package com.simpleeconomy.config;

public record AccountSettings(long startingBalance, long maxBalance, long minPayAmount, int baltopSize,
        int historyPageSize) {

    public AccountSettings {
        Checks.atLeast("accounts.startingBalance", startingBalance, 0);
        Checks.atLeast("accounts.maxBalance", maxBalance, 0);
        if (startingBalance > maxBalance) {
            throw Checks.invalid("accounts.startingBalance", "must not exceed accounts.maxBalance");
        }
        Checks.atLeast("accounts.minPayAmount", minPayAmount, 1);
        Checks.within("accounts.baltopSize", baltopSize, 1, 100);
        Checks.within("accounts.historyPageSize", historyPageSize, 1, 100);
    }
}

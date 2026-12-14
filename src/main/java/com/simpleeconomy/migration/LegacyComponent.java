package com.simpleeconomy.migration;

/** v1 SavedData files in import order; accounts and shops exist before the rows that reference them. */
public enum LegacyComponent {
    ECONOMY("economy", "simpleeconomy_economy.dat"),
    PLAYERDATA("playerdata", "simpleeconomy_playerdata.dat"),
    SHOPS("shops", "simpleeconomy_shops.dat"),
    DAILY_REWARDS("daily_rewards", "simpleeconomy_daily_rewards.dat"),
    TRANSACTIONS("transactions", "simpleeconomy_transactions.dat");

    private final String id;
    private final String fileName;

    LegacyComponent(String id, String fileName) {
        this.id = id;
        this.fileName = fileName;
    }

    /** Value of {@code legacy_imports.component}. */
    public String id() {
        return id;
    }

    public String fileName() {
        return fileName;
    }
}

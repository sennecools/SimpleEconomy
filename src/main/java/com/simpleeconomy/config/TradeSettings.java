package com.simpleeconomy.config;

public record TradeSettings(boolean enabled, int requestSeconds, int cooldownSeconds, int itemPlaces, int taxBps) {

    public TradeSettings {
        Checks.within("trade.requestSeconds", requestSeconds, 10, 600);
        Checks.within("trade.cooldownSeconds", cooldownSeconds, 0, 3_600);
        Checks.within("trade.itemPlaces", itemPlaces, 1, 9);
        Checks.within("trade.taxBps", taxBps, 0, 10_000);
    }

    public static TradeSettings defaults() {
        return new TradeSettings(true, 60, 30, 9, 0);
    }
}

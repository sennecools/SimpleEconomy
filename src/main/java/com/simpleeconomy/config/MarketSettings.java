package com.simpleeconomy.config;

public record MarketSettings(int salesTaxBps, int baseSlots, int maxExtraSlots, long extraSlotPrice, long featuredPrice,
        long featuredDurationSeconds, int maxFeaturedListings, long maxUnitPrice, long maxListingStock,
        int maxShopNameLength, boolean buyOrdersEnabled, int maxOpenBuyOrders) {

    public MarketSettings {
        Checks.within("market.salesTaxBps", salesTaxBps, 0, 10_000);
        Checks.atLeast("market.baseSlots", baseSlots, 0);
        Checks.atLeast("market.maxExtraSlots", maxExtraSlots, 0);
        Checks.atLeast("market.extraSlotPrice", extraSlotPrice, 0);
        Checks.atLeast("market.featuredPrice", featuredPrice, 0);
        Checks.atLeast("market.featuredDurationSeconds", featuredDurationSeconds, 1);
        Checks.atLeast("market.maxFeaturedListings", maxFeaturedListings, 0);
        Checks.atLeast("market.maxUnitPrice", maxUnitPrice, 0);
        Checks.atLeast("market.maxListingStock", maxListingStock, 0);
        Checks.atLeast("market.maxShopNameLength", maxShopNameLength, 1);
        Checks.atLeast("market.maxOpenBuyOrders", maxOpenBuyOrders, 0);
    }
}

package com.simpleeconomy.market;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Records written by one transaction, applied to the committed snapshot after COMMIT. */
final class MarketChanges {

    record Favorite(UUID player, UUID shopId, boolean favorite) {}

    final List<ShopRecord> shops = new ArrayList<>();
    final List<ListingRecord> listings = new ArrayList<>();
    final List<BuyOrderRecord> orders = new ArrayList<>();
    final List<Favorite> favorites = new ArrayList<>();

    MarketChanges shop(ShopRecord shop) {
        shops.add(shop);
        return this;
    }

    MarketChanges listing(ListingRecord listing) {
        listings.add(listing);
        return this;
    }

    MarketChanges order(BuyOrderRecord order) {
        orders.add(order);
        return this;
    }

    MarketChanges favorite(UUID player, UUID shopId, boolean favorite) {
        favorites.add(new Favorite(player, shopId, favorite));
        return this;
    }
}

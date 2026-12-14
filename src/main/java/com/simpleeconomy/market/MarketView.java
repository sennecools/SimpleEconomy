package com.simpleeconomy.market;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Immutable committed snapshot; safe to read from any thread. */
public interface MarketView {

    Page<ListingRecord> search(MarketQuery query);

    Optional<ShopRecord> shop(UUID shopId);

    Optional<ShopRecord> shopOf(UUID owner);

    List<ShopRecord> shops();

    Optional<ListingRecord> listing(UUID listingId);

    List<ListingRecord> listingsOf(UUID shopId);

    List<ListingRecord> featured(long now);

    List<BuyOrderRecord> openBuyOrders();

    Set<UUID> favorites(UUID player);
}

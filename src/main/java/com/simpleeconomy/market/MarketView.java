package com.simpleeconomy.market;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/** Immutable committed snapshot; safe to read from any thread. */
public interface MarketView {

    /** Sold out listings come last, except when the viewer searches their own shop. */
    Page<ListingRecord> search(MarketQuery query);

    /** Like search, but pages over groups of available one-offs; the viewer's own shop stays ungrouped. */
    Page<ListingGroup> searchGroups(MarketQuery query, Predicate<ListingRecord> oneOff);

    Optional<ShopRecord> shop(UUID shopId);

    Optional<ShopRecord> shopOf(UUID owner);

    List<ShopRecord> shops();

    Optional<ListingRecord> listing(UUID listingId);

    List<ListingRecord> listingsOf(UUID shopId);

    List<ListingRecord> featured(long now);

    List<BuyOrderRecord> openBuyOrders();

    Set<UUID> favorites(UUID player);
}

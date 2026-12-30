package com.simpleeconomy.market;

import com.simpleeconomy.inventory.ItemKey;

import java.util.UUID;

/** Fired on the main thread after the change is committed. */
public sealed interface MarketEvent {

    record Sale(UUID seller, UUID buyer, UUID listingId, String displayName, long quantity, long netIncome)
            implements MarketEvent {}

    /** delivered and total are the order's cumulative item counts after this fill, or -1 when unknown. */
    record BuyOrderFilled(UUID buyer, UUID orderId, ItemKey item, String displayName, long quantity, long delivered,
            long total) implements MarketEvent {

        public BuyOrderFilled(UUID buyer, UUID orderId, ItemKey item, String displayName, long quantity) {
            this(buyer, orderId, item, displayName, quantity, -1, -1);
        }
    }
}

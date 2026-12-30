package com.simpleeconomy.market;

import com.simpleeconomy.inventory.ItemKey;

import java.util.UUID;

/** Fired on the main thread after the change is committed. */
public sealed interface MarketEvent {

    record Sale(UUID seller, UUID buyer, UUID listingId, String displayName, long quantity, long netIncome)
            implements MarketEvent {}

    record BuyOrderFilled(UUID buyer, UUID orderId, ItemKey item, String displayName, long quantity) implements MarketEvent {}
}

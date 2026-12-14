package com.simpleeconomy.market;

import com.simpleeconomy.inventory.ItemKey;

import java.util.Objects;
import java.util.UUID;

public record BuyOrderRecord(UUID orderId, UUID buyer, ItemKey item, String displayName, MarketCategory category,
        long unitPrice, long quantityTotal, long quantityFilled, long escrowRemaining, BuyOrderState state, long revision,
        long createdAt, long updatedAt) {

    public BuyOrderRecord {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(buyer, "buyer");
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(state, "state");
    }
}

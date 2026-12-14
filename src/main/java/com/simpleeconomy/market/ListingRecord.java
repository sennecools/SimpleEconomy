package com.simpleeconomy.market;

import com.simpleeconomy.inventory.ItemKey;

import java.util.Objects;
import java.util.OptionalLong;
import java.util.UUID;

/** Empty stock means unlimited (admin shops only); empty budget means an unlimited buyback budget. */
public record ListingRecord(UUID listingId, UUID shopId, ItemKey item, String displayName, MarketCategory category,
        long unitPrice, OptionalLong stock, OptionalLong buybackUnitPrice, OptionalLong buybackBudget, ListingState state,
        long revision, OptionalLong featuredUntil, long totalSold, long createdAt, long updatedAt) {

    public ListingRecord {
        Objects.requireNonNull(listingId, "listingId");
        Objects.requireNonNull(shopId, "shopId");
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(stock, "stock");
        Objects.requireNonNull(buybackUnitPrice, "buybackUnitPrice");
        Objects.requireNonNull(buybackBudget, "buybackBudget");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(featuredUntil, "featuredUntil");
    }
}

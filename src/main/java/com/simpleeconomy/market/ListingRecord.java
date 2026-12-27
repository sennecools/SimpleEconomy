package com.simpleeconomy.market;

import com.simpleeconomy.inventory.ItemKey;

import java.util.Objects;
import java.util.OptionalLong;
import java.util.UUID;

/** Price buys bundleSize items; stock counts items, empty means unlimited (admin shops only), as for the buyback budget. */
public record ListingRecord(UUID listingId, UUID shopId, ItemKey item, String displayName, MarketCategory category,
        long price, long bundleSize, OptionalLong stock, OptionalLong buybackUnitPrice, OptionalLong buybackBudget,
        ListingState state, long revision, OptionalLong featuredUntil, long totalSold, long createdAt, long updatedAt) {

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
        if (bundleSize < 1) {
            throw new IllegalArgumentException("bundleSize must be at least 1: " + bundleSize);
        }
    }

    /** Whole purchases the stock still covers; empty means unlimited. */
    public OptionalLong purchasesLeft() {
        return stock.isPresent() ? OptionalLong.of(stock.getAsLong() / bundleSize) : OptionalLong.empty();
    }

    public boolean soldOut() {
        return stock.isPresent() && stock.getAsLong() < bundleSize;
    }

    /** @deprecated use {@link #price()}, which covers {@link #bundleSize()} items. */
    @Deprecated
    public long unitPrice() {
        return price;
    }
}

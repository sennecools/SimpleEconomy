package com.simpleeconomy.market;

import java.util.List;
import java.util.OptionalLong;

/** One market icon: a single listing, or available one-offs of the same shop, item id and price in search order. */
public record ListingGroup(List<ListingRecord> listings) {

    public ListingGroup {
        listings = List.copyOf(listings);
        if (listings.isEmpty()) {
            throw new IllegalArgumentException("a listing group needs a listing");
        }
    }

    public ListingRecord lead() {
        return listings.getFirst();
    }

    public boolean hasVariants() {
        return listings.size() > 1;
    }

    /** Items in stock over all listings; empty means unlimited. */
    public OptionalLong stock() {
        return hasVariants() ? OptionalLong.of(listings.stream().mapToLong(listing -> listing.stock().orElseThrow()).sum())
                : lead().stock();
    }
}

package com.simpleeconomy.market;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Zero-based page; out-of-range pages are clamped by the view. */
public record MarketQuery(UUID viewer, Optional<MarketCategory> category, String search, MarketSort sort,
        Optional<UUID> shopId, boolean favoritesOnly, boolean featuredOnly, int page, int pageSize) {

    public static final int MAX_PAGE_SIZE = 100;

    public MarketQuery {
        Objects.requireNonNull(viewer, "viewer");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(search, "search");
        Objects.requireNonNull(sort, "sort");
        Objects.requireNonNull(shopId, "shopId");
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("pageSize must be within 1.." + MAX_PAGE_SIZE + ": " + pageSize);
        }
    }

    public MarketQuery(UUID viewer, Optional<MarketCategory> category, String search, MarketSort sort,
            Optional<UUID> shopId, boolean favoritesOnly, int page, int pageSize) {
        this(viewer, category, search, sort, shopId, favoritesOnly, false, page, pageSize);
    }
}

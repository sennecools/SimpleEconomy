package com.simpleeconomy.market;

import java.util.List;

/** Zero-based page of results; pageCount is at least 1. */
public record Page<T>(List<T> items, int page, int pageCount) {

    public Page {
        items = List.copyOf(items);
        if (page < 0 || pageCount < 1 || page >= pageCount) {
            throw new IllegalArgumentException("page " + page + " outside 0.." + (pageCount - 1));
        }
    }
}

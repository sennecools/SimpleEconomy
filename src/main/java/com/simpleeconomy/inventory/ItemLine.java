package com.simpleeconomy.inventory;

import java.util.Objects;

public record ItemLine(ItemKey item, long quantity) {
    public ItemLine {
        Objects.requireNonNull(item, "item");
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive: " + quantity);
        }
    }
}

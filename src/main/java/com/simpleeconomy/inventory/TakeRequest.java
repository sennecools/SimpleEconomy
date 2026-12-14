package com.simpleeconomy.inventory;

import java.util.Objects;
import java.util.OptionalInt;

public record TakeRequest(ItemKey item, long quantity, OptionalInt preferredSlot) {
    public TakeRequest {
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(preferredSlot, "preferredSlot");
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive: " + quantity);
        }
    }
}

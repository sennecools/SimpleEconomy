package com.simpleeconomy.inventory;

import java.util.Objects;

public record ItemKey(String itemId, String snbt, int dataVersion) {
    public ItemKey {
        Objects.requireNonNull(itemId, "itemId");
        Objects.requireNonNull(snbt, "snbt");
        if (itemId.isBlank()) {
            throw new IllegalArgumentException("itemId must not be blank");
        }
    }
}

package com.simpleeconomy.inventory;

import java.util.List;
import java.util.Objects;

/** One player and what they give; takes is empty for a side that gives no items. */
public record ExchangeSide(PlayerInventoryPort player, List<TakeRequest> takes) {
    public ExchangeSide {
        Objects.requireNonNull(player, "player");
        takes = List.copyOf(takes);
    }
}

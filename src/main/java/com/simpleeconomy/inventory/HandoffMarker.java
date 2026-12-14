package com.simpleeconomy.inventory;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record HandoffMarker(UUID handoffId, HandoffDirection direction, List<ItemLine> lines) {
    public HandoffMarker {
        Objects.requireNonNull(handoffId, "handoffId");
        Objects.requireNonNull(direction, "direction");
        lines = List.copyOf(lines);
    }
}

package com.simpleeconomy.inventory;

import java.util.List;
import java.util.Objects;

public record ClaimResult(ClaimResult.Status status, List<ItemLine> delivered, List<ItemLine> remaining) {
    public enum Status { CLAIMED, PARTIAL, NOTHING_TO_CLAIM, NO_SPACE, PLAYER_OFFLINE, IN_PROGRESS, PERSIST_FAILED, BUSY, UNAVAILABLE, FAILED }

    public ClaimResult {
        Objects.requireNonNull(status, "status");
        delivered = List.copyOf(delivered);
        remaining = List.copyOf(remaining);
    }

    static ClaimResult of(Status status) {
        return new ClaimResult(status, List.of(), List.of());
    }
}

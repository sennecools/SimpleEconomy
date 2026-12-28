package com.simpleeconomy.inventory;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record DepositResult<R>(DepositResult.Status status, Optional<R> value, List<ItemLine> returnedToInbox) {
    public enum Status { ACCEPTED, RETURNED_TO_INBOX, ITEMS_MISSING, TOO_MUCH_DATA, PLAYER_OFFLINE, IN_PROGRESS, PERSIST_FAILED, BUSY, UNAVAILABLE, FAILED }

    public DepositResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(value, "value");
        returnedToInbox = List.copyOf(returnedToInbox);
    }

    static <R> DepositResult<R> of(Status status) {
        return new DepositResult<>(status, Optional.empty(), List.of());
    }
}

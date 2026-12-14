package com.simpleeconomy.api;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Committed player account state; timestamps are epoch milliseconds UTC. */
public record AccountSnapshot(UUID accountId, Optional<String> lastKnownName, long balance, long createdAt, long updatedAt) {

    public AccountSnapshot {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(lastKnownName, "lastKnownName");
        if (balance < 0) {
            throw new IllegalArgumentException("balance must not be negative: " + balance);
        }
    }
}

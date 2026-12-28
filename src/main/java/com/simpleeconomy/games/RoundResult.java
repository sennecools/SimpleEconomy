package com.simpleeconomy.games;

import java.util.Optional;
import java.util.UUID;

public record RoundResult(Status status, Optional<Round> round, Optional<UUID> who) {

    public enum Status {
        SUCCESS, DISABLED, INVALID_STAKE, INSUFFICIENT_FUNDS, NOT_FOUND, NOT_OPEN, STALE_ROUND,
        OTHER_PIG, FULL, NOT_ALLOWED, BUSY, UNAVAILABLE, FAILED
    }
}

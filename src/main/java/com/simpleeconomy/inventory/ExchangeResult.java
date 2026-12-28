package com.simpleeconomy.inventory;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Each inbox list holds the rows that now belong to that player: received items after DONE, their own after RETURNED. */
public record ExchangeResult<R>(ExchangeResult.Outcome outcome, ExchangeResult.Cause cause, Optional<R> rejection, boolean deliverNow,
        List<UUID> firstInbox, List<UUID> secondInbox) {
    public enum Outcome { DONE, NOTHING_MOVED, RETURNED, UNRESOLVED }

    public enum Cause { NONE, REJECTED, GATE, IN_PROGRESS, ITEMS_MISSING, PERSIST_FAILED, BUSY, UNAVAILABLE, FAILED }

    public ExchangeResult {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(cause, "cause");
        Objects.requireNonNull(rejection, "rejection");
        firstInbox = List.copyOf(firstInbox);
        secondInbox = List.copyOf(secondInbox);
    }
}

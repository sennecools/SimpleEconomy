package com.simpleeconomy.economy;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

public record HistoryEntry(Optional<UUID> transactionId, String kind, long delta, OptionalLong balanceAfter, String reason,
                           Optional<UUID> counterparty, long occurredAt) {

    public HistoryEntry {
        Objects.requireNonNull(transactionId, "transactionId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(balanceAfter, "balanceAfter");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(counterparty, "counterparty");
    }
}

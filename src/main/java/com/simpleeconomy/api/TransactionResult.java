package com.simpleeconomy.api;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Outcome of a ledger write; expected failures are statuses, never exceptional completion. */
public record TransactionResult(
        Status status,
        Optional<UUID> transactionId,
        TransactionType type,
        long amount,
        Map<UUID, Long> balancesAfter,
        boolean replayed) {

    public enum Status {
        SUCCESS,
        INVALID_AMOUNT,
        INVALID_REQUEST,
        ACCOUNT_NOT_FOUND,
        INSUFFICIENT_FUNDS,
        LIMIT_EXCEEDED,
        IDEMPOTENCY_CONFLICT,
        BUSY,
        UNAVAILABLE,
        FAILED
    }

    public TransactionResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(transactionId, "transactionId");
        Objects.requireNonNull(type, "type");
        balancesAfter = Map.copyOf(balancesAfter);
        if ((status == Status.SUCCESS) != transactionId.isPresent()) {
            throw new IllegalArgumentException("transactionId must be present exactly when status is SUCCESS");
        }
        if (status != Status.SUCCESS && (replayed || !balancesAfter.isEmpty())) {
            throw new IllegalArgumentException("only SUCCESS results carry balances or replay");
        }
    }

    public static TransactionResult rejected(Status status, TransactionType type, long amount) {
        if (status == Status.SUCCESS) {
            throw new IllegalArgumentException("rejected result cannot be SUCCESS");
        }
        return new TransactionResult(status, Optional.empty(), type, amount, Map.of(), false);
    }
}

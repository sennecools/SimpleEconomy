package com.simpleeconomy.economy;

import com.simpleeconomy.api.TransactionType;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record LedgerRequest(TransactionType type, String idempotencyKey, String reason, Optional<UUID> actor,
                            List<Posting> postings) {

    public LedgerRequest {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(actor, "actor");
        postings = List.copyOf(postings);
        if (idempotencyKey.isEmpty() || idempotencyKey.length() > 200) {
            throw new IllegalArgumentException("idempotencyKey must be 1..200 chars: " + idempotencyKey);
        }
    }
}

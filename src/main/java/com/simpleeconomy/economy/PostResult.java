package com.simpleeconomy.economy;

import com.simpleeconomy.api.TransactionResult;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public sealed interface PostResult {

    record Committed(UUID transactionId, long txSeq, Map<UUID, Long> balancesAfter, boolean replayed) implements PostResult {
        public Committed {
            Objects.requireNonNull(transactionId, "transactionId");
            balancesAfter = Map.copyOf(balancesAfter);
        }
    }

    record Rejected(TransactionResult.Status status, Optional<UUID> account) implements PostResult {
        public Rejected {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(account, "account");
            if (status == TransactionResult.Status.SUCCESS) {
                throw new IllegalArgumentException("a rejection cannot be SUCCESS");
            }
        }
    }
}

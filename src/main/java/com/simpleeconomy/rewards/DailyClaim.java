package com.simpleeconomy.rewards;

import com.simpleeconomy.api.TransactionResult;

import java.util.Objects;
import java.util.Optional;

public record DailyClaim(DailyClaim.Status status, int streak, long reward, long milestoneBonus,
                         Optional<TransactionResult> ledger) {

    public enum Status { CLAIMED, ALREADY_CLAIMED, BUSY, UNAVAILABLE, FAILED }

    public DailyClaim {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(ledger, "ledger");
    }

    static DailyClaim of(Status status) {
        return new DailyClaim(status, 0, 0, 0, Optional.empty());
    }
}

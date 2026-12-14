package com.simpleeconomy.rewards;

import com.simpleeconomy.api.TransactionResult;

import java.util.Objects;
import java.util.Optional;

public record CoinflipResult(CoinflipResult.Status status, Optional<CoinflipChallenge> challenge,
                             Optional<TransactionResult> ledger) {

    public enum Status {
        SUCCESS, DISABLED, INVALID_STAKE, INSUFFICIENT_FUNDS, TOO_MANY_OPEN, NOT_FOUND, NOT_OPEN,
        NOT_ALLOWED, BUSY, UNAVAILABLE, FAILED
    }

    public CoinflipResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(challenge, "challenge");
        Objects.requireNonNull(ledger, "ledger");
    }

    static CoinflipResult of(Status status) {
        return new CoinflipResult(status, Optional.empty(), Optional.empty());
    }
}

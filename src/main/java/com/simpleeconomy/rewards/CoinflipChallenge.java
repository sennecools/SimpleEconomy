package com.simpleeconomy.rewards;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

public record CoinflipChallenge(UUID challengeId, UUID creator, Optional<UUID> target, Optional<UUID> acceptor, long stake,
        CoinSide creatorSide, CoinflipState state, Optional<CoinSide> outcome, Optional<UUID> winner, long fee,
        long createdAt, long expiresAt, OptionalLong resolvedAt) {

    public CoinflipChallenge {
        Objects.requireNonNull(challengeId, "challengeId");
        Objects.requireNonNull(creator, "creator");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(acceptor, "acceptor");
        Objects.requireNonNull(creatorSide, "creatorSide");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(winner, "winner");
        Objects.requireNonNull(resolvedAt, "resolvedAt");
    }
}

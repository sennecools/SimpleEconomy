package com.simpleeconomy.games;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

/** The result is one-based, as saved: winning pig 1..4 or winning seat 1..2. */
public record Round(UUID id, Game game, RoundState state, int feeBps, long fee,
        OptionalInt result, Optional<EndReason> reason, List<Seat> seats) {

    public Round {
        seats = List.copyOf(seats);
    }
}

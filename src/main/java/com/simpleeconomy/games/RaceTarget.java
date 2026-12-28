package com.simpleeconomy.games;

import java.util.UUID;

public sealed interface RaceTarget {

    record Expected(UUID round) implements RaceTarget {}

    /** The caller makes the id of the new round. */
    record Open(UUID newRound) implements RaceTarget {}
}

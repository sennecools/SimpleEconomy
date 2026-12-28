package com.simpleeconomy.games;

import java.util.OptionalInt;
import java.util.UUID;

public record Untold(UUID round, Game game, OptionalInt result, Seat seat) {}

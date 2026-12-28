package com.simpleeconomy.games;

import java.util.Optional;
import java.util.UUID;

/** Seat number and choice are one-based, as saved: pig 1..4 in a race, seat 1..2 in Connect four. */
public record Seat(UUID account, int seatNo, int choice, long stake, SeatState state, long payout,
        Optional<EndReason> reason) {}

package com.simpleeconomy.ui;

import com.simpleeconomy.core.Money;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** What the lobby and the player choice need to know and do; main thread only. */
interface GamesHost {
    /** {@code closed} lasts until the next restart, {@code held} says that coins wait for it. */
    record Race(boolean enabled, boolean closed, boolean held, RaceView.Phase phase, int ticksLeft) {
    }

    /** Not {@code paid} means that only free games can start until the next restart. */
    record Four(boolean enabled, boolean paid, long minStake, long maxStake) {
    }

    record Person(UUID id, String name) {
    }

    Money money();

    boolean coinflip(ServerPlayer player);

    Race race();

    Four four();

    boolean playing(UUID player);

    void openRace(ServerPlayer player);

    /** False when this player has no game to go back to. */
    boolean openFour(ServerPlayer player);

    boolean invites(ServerPlayer player);

    void setInvites(ServerPlayer player, boolean on);

    /** Everybody else who is online, by name. */
    List<Person> others(ServerPlayer viewer);

    boolean online(UUID player);

    /** Empty when chat has taken over, else why nothing was sent; a stake of 0 asks for a free game. */
    Optional<String> ask(ServerPlayer sender, UUID target, long stake);
}

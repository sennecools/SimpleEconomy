package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.command.NoticePreferences;
import com.simpleeconomy.command.Permissions;
import com.simpleeconomy.config.GamesSettings;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.games.Game;
import net.minecraft.server.level.ServerPlayer;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

record LiveGamesHost(EconomyRuntime runtime) implements GamesHost {
    @Override
    public Money money() {
        return new Money(runtime.config().current().currency());
    }

    @Override
    public boolean coinflip(ServerPlayer player) {
        return runtime.config().current().coinflip().enabled() && Permissions.check(player, Permissions.COINFLIP);
    }

    @Override
    public Race race() {
        RaceView.Model race = runtime.games().race(Optional.empty());
        boolean closed = runtime.games().closed(Game.PIG_RACE);
        return new Race(runtime.config().current().games().pigRace().enabled(), closed,
                closed && !race.backers().isEmpty(), race.phase(), race.ticks());
    }

    @Override
    public Four four() {
        GamesSettings.ConnectFour settings = runtime.config().current().games().connectFour();
        return new Four(settings.enabled(), !runtime.games().closed(Game.CONNECT_FOUR), settings.minStake(),
                settings.maxStake());
    }

    @Override
    public boolean playing(UUID player) {
        return runtime.games().playing(player);
    }

    @Override
    public void openRace(ServerPlayer player) {
        runtime.games().openRace(player);
    }

    @Override
    public boolean openFour(ServerPlayer player) {
        return runtime.games().openFour(player);
    }

    @Override
    public boolean invites(ServerPlayer player) {
        return NoticePreferences.wantsGameInvites(runtime, player);
    }

    @Override
    public void setInvites(ServerPlayer player, boolean on) {
        NoticePreferences.setGameInvites(runtime, player, on);
    }

    @Override
    public List<Person> others(ServerPlayer viewer) {
        return runtime.server().getPlayerList().getPlayers().stream()
                .filter(player -> player != viewer)
                .map(player -> new Person(player.getUUID(), player.getScoreboardName()))
                .sorted(Comparator.comparing(Person::name, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    @Override
    public boolean online(UUID player) {
        return runtime.server().getPlayerList().getPlayer(player) != null;
    }

    @Override
    public Optional<String> ask(ServerPlayer sender, UUID target, long stake) {
        return runtime.gameInvites().ask(sender, target, stake);
    }
}

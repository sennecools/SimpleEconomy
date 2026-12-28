package com.simpleeconomy.ui;

import com.simpleeconomy.core.Money;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

final class FakeGamesHost implements GamesHost {
    record Asked(UUID target, long stake) {
    }

    final List<Person> people = new ArrayList<>();
    final Set<UUID> gone = new HashSet<>();
    final Set<UUID> busy = new HashSet<>();
    final List<Asked> asked = new ArrayList<>();
    final List<String> opened = new ArrayList<>();
    Race race = new Race(true, false, false, RaceView.Phase.IDLE, 0);
    Four four = new Four(true, true, 1_000, 10_000_000);
    boolean coinflip = true;
    boolean invites = true;
    boolean savesInvites = true;
    boolean ownGame;
    Optional<String> refusal = Optional.empty();

    static List<Person> crowd(int size) {
        List<Person> crowd = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            crowd.add(new Person(new UUID(7, i), "Player%02d".formatted(i)));
        }
        return crowd;
    }

    static ServerMenu menu(ServerPlayer player) {
        return assertInstanceOf(ServerMenu.class, player.containerMenu);
    }

    static ItemStack icon(ServerPlayer player, int slot) {
        return menu(player).getSlot(slot).getItem();
    }

    static void click(ServerPlayer player, int slot) {
        menu(player).clicked(slot, 0, ClickType.PICKUP, player);
    }

    static String name(ServerPlayer player, int slot) {
        return icon(player, slot).getHoverName().getString();
    }

    static List<String> lore(ServerPlayer player, int slot) {
        return icon(player, slot).get(DataComponents.LORE).lines().stream().map(Component::getString).toList();
    }

    static Tag tag(ServerPlayer player, int slot, String field) {
        return GameTags.read(icon(player, slot)).get(field);
    }

    static Set<Integer> slotsWithAct(ServerPlayer player) {
        Set<Integer> slots = new HashSet<>();
        for (int slot = 0; slot < 54; slot++) {
            if (tag(player, slot, "act") != null) {
                slots.add(slot);
            }
        }
        return slots;
    }

    @Override
    public Money money() {
        return new Money(Money.DEFAULT_CURRENCY);
    }

    @Override
    public boolean coinflip(ServerPlayer player) {
        return coinflip;
    }

    @Override
    public Race race() {
        return race;
    }

    @Override
    public Four four() {
        return four;
    }

    // A test player has no id.
    @Override
    public boolean playing(UUID player) {
        return player == null ? ownGame : busy.contains(player);
    }

    @Override
    public void openRace(ServerPlayer player) {
        opened.add("race");
    }

    @Override
    public boolean openFour(ServerPlayer player) {
        if (ownGame) {
            opened.add("four");
        }
        return ownGame;
    }

    @Override
    public boolean invites(ServerPlayer player) {
        return invites;
    }

    @Override
    public void setInvites(ServerPlayer player, boolean on) {
        if (savesInvites) {
            invites = on;
        }
    }

    @Override
    public List<Person> others(ServerPlayer viewer) {
        return people.stream().filter(person -> !gone.contains(person.id())).toList();
    }

    @Override
    public boolean online(UUID player) {
        return !gone.contains(player);
    }

    @Override
    public Optional<String> ask(ServerPlayer sender, UUID target, long stake) {
        asked.add(new Asked(target, stake));
        return refusal;
    }
}

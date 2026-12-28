package com.simpleeconomy.ui;

import com.simpleeconomy.ui.MenuTestKit.TestPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One game view in a real chest menu, as a player without Better-UI has it. */
final class GameViewKit {
    static final int SLOTS = 54;

    final TestPlayer player;
    final ServerMenu menu;

    GameViewKit(MenuView view) throws ReflectiveOperationException {
        player = TestPlayer.create();
        player.inventory.setItem(0, new ItemStack(Items.DIAMOND, 10));
        player.inventory.setItem(9, new ItemStack(Items.OAK_LOG, 64));
        ServerMenu.open(player, view);
        menu = (ServerMenu) player.containerMenu;
    }

    void redraw() {
        ServerMenu.redraw(player);
        assertSame(menu, player.containerMenu, "the container was replaced");
    }

    void click(int slot) {
        menu.clicked(slot, 0, ClickType.PICKUP, player);
    }

    ItemStack icon(int slot) {
        return menu.getSlot(slot).getItem();
    }

    CompoundTag tag(int slot) {
        return GameTags.read(icon(slot));
    }

    String name(int slot) {
        return icon(slot).get(DataComponents.CUSTOM_NAME).getString();
    }

    List<String> lore(int slot) {
        ItemStack icon = icon(slot);
        return icon.has(DataComponents.LORE)
                ? icon.get(DataComponents.LORE).lines().stream().map(Component::getString).toList() : List.of();
    }

    boolean glints(int slot) {
        return Boolean.TRUE.equals(icon(slot).get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE));
    }

    String act(int slot) {
        return string(tag(slot), "act");
    }

    /** Slot to act, for every slot that has one. */
    Map<Integer, String> acts() {
        Map<Integer, String> acts = new TreeMap<>();
        for (int slot = 0; slot < SLOTS; slot++) {
            if (tag(slot).contains("act")) {
                acts.put(slot, act(slot));
            }
        }
        return acts;
    }

    /** Every name and line of lore in the menu. */
    List<String> texts() {
        List<String> texts = new ArrayList<>();
        for (int slot = 0; slot < SLOTS; slot++) {
            texts.add(name(slot));
            texts.addAll(lore(slot));
        }
        return texts;
    }

    List<ItemStack> display() {
        List<ItemStack> display = new ArrayList<>();
        for (int slot = 0; slot < SLOTS; slot++) {
            display.add(icon(slot).copy());
        }
        return display;
    }

    Set<Integer> changedSince(List<ItemStack> before) {
        Set<Integer> changed = new TreeSet<>();
        for (int slot = 0; slot < SLOTS; slot++) {
            if (!ItemStack.matches(before.get(slot), icon(slot))) {
                changed.add(slot);
            }
        }
        return changed;
    }

    void assertItem(Item item, int... slots) {
        for (int slot : slots) {
            assertTrue(icon(slot).is(item), "slot " + slot + " is " + icon(slot) + ", expected " + item);
        }
    }

    void assertFiller(int... slots) {
        for (int slot : slots) {
            assertItem(Items.GRAY_STAINED_GLASS_PANE, slot);
            assertEquals("", name(slot), "slot " + slot);
            assertTrue(tag(slot).isEmpty(), "slot " + slot);
        }
    }

    /** Clocks and positions are only on the clock item: another item with them is sent again every frame. */
    void assertOnlyTheClockTicks(int clock) {
        for (int slot = 0; slot < SLOTS; slot++) {
            for (String field : List.of("ticks", "of", "grace", "pos")) {
                assertFalse(slot != clock && tag(slot).contains(field), field + " in slot " + slot);
            }
        }
    }

    void assertNoClickMovesAnItem() {
        List<ItemStack> contents = player.contents();
        for (int slot = 0; slot < SLOTS; slot++) {
            for (ClickType type : ClickType.values()) {
                for (int button : new int[] {0, 1, 2, 40}) {
                    menu.clicked(slot, button, type, player);
                    String click = type + " " + button + " on " + slot;
                    assertTrue(menu.getCarried().isEmpty(), click);
                    player.assertContents(contents, click);
                }
            }
            redraw();
        }
    }

    static String string(CompoundTag tag, String key) {
        //? if >=1.21.5 {
        /*return tag.getStringOr(key, "");
        *///?} else {
        return tag.getString(key);
        //?}
    }

    static long number(CompoundTag tag, String key) {
        //? if >=1.21.5 {
        /*return tag.getLongOr(key, 0);
        *///?} else {
        return tag.getLong(key);
        //?}
    }

    static List<Integer> numbers(CompoundTag tag, String key) {
        //? if >=1.21.5 {
        /*int[] values = tag.getIntArray(key).orElse(new int[0]);
        *///?} else {
        int[] values = tag.getIntArray(key);
        //?}
        return Arrays.stream(values).boxed().toList();
    }
}

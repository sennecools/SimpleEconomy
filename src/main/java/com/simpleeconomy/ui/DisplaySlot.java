package com.simpleeconomy.ui;

import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** A menu slot that only shows an icon. */
final class DisplaySlot extends Slot {
    private ItemStack icon = ItemStack.EMPTY;

    private DisplaySlot(Container container, Slot replaced) {
        super(container, replaced.getContainerSlot(), replaced.x, replaced.y);
        index = replaced.index;
    }

    /** Swaps the first slots of a menu for display slots with an empty container and returns those. */
    static List<DisplaySlot> replace(List<Slot> slots, int count) {
        Container container = new EmptyContainer(count);
        List<DisplaySlot> display = new ArrayList<>(count);
        for (int position = 0; position < count; position++) {
            DisplaySlot slot = new DisplaySlot(container, slots.get(position));
            slots.set(position, slot);
            display.add(slot);
        }
        return List.copyOf(display);
    }

    void show(ItemStack shown) {
        icon = shown.copyWithCount(Math.min(shown.getCount(), shown.getMaxStackSize()));
    }

    @Override
    public ItemStack getItem() {
        return icon.copy();
    }

    @Override
    public boolean mayPickup(Player player) {
        return false;
    }

    @Override
    public boolean mayPlace(ItemStack stack) {
        return false;
    }

    // Always full, so an equal stack never merges into the icon.
    @Override
    public int getMaxStackSize() {
        return Math.max(1, icon.getCount());
    }
}

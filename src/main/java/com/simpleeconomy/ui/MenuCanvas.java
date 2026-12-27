package com.simpleeconomy.ui;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.function.Consumer;

public interface MenuCanvas {
    void set(int slot, ItemStack icon, Consumer<MenuClick> onClick);

    void set(int slot, ItemStack icon);

    /** Only this overload accepts a shift-left click, and that click never reaches {@code onClick}. */
    void set(int slot, ItemStack icon, Consumer<MenuClick> onClick, Consumer<MenuClick> onShiftClick);

    /** Fills every slot that is still empty. */
    void fill(ItemStack filler);

    ServerPlayer viewer();
}

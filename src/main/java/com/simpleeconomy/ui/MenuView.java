package com.simpleeconomy.ui;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

public interface MenuView {
    Component title();

    int rows();

    void draw(MenuCanvas canvas);

    default void clickPlayerInventory(MenuClick click) {
    }

    default void closed(ServerPlayer player) {
    }
}

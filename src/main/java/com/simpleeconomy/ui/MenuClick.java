package com.simpleeconomy.ui;

import net.minecraft.server.level.ServerPlayer;

/** {@code slot} is the menu slot index, also for clicks in the player inventory. */
public record MenuClick(ServerPlayer player, int slot, ClickKind kind) {
}

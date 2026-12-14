package com.simpleeconomy.ui;

import com.simpleeconomy.api.AccountSnapshot;
import com.simpleeconomy.command.EconomyRuntime;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Optional;
import java.util.UUID;

final class HubSupport {
    private HubSupport() {
    }

    static Optional<EconomyRuntime> runtime(ServerPlayer player) {
        Optional<EconomyRuntime> runtime = EconomyRuntime.current();
        if (runtime.isEmpty()) {
            Feedback.error(player, Component.literal("Economy unavailable"));
        }
        return runtime;
    }

    static boolean viewing(ServerPlayer player, MenuView view) {
        return !player.hasDisconnected() && player.containerMenu instanceof ServerMenu menu && menu.view() == view;
    }

    static String name(EconomyRuntime runtime, UUID account) {
        ServerPlayer online = runtime.server().getPlayerList().getPlayer(account);
        if (online != null) {
            return online.getGameProfile().getName();
        }
        return runtime.economy().cache().get(account).flatMap(AccountSnapshot::lastKnownName).orElse("Unknown");
    }

    static Component text(String text, ChatFormatting color) {
        return Component.literal(text).withStyle(style -> style.withItalic(false).withColor(color));
    }
}

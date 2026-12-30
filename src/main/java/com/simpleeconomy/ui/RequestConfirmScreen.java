package com.simpleeconomy.ui;

import com.simpleeconomy.command.Permissions;
import com.simpleeconomy.request.ChatRequest;
import net.minecraft.ChatFormatting;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

/** The confirm before a request that can cost coins is accepted; it only shows terms, the accept checks them again. */
public final class RequestConfirmScreen extends ShopConfirmScreen {
    static final String TITLE = "Accept request?";

    private RequestConfirmScreen(ServerPlayer player, ChatRequest request, String sender, String balance, Runnable accept) {
        super(player, TITLE, runtime -> Icons.head(request.sender(), sender, ShopUi.text(sender, ChatFormatting.YELLOW),
                List.of(ShopUi.text(request.phrase(), ChatFormatting.WHITE),
                        ShopUi.text("Balance: " + balance, ChatFormatting.GOLD))), screen -> {
            // Closed first, so one screen accepts at most once and a refusal in chat can be read.
            player.closeContainer();
            accept.run();
        }, player::closeContainer);
    }

    public static void open(ServerPlayer player, ChatRequest request, String sender, String balance, Runnable accept) {
        new RequestConfirmScreen(player, request, sender, balance, accept).show();
    }

    @Override
    Permissions.Node permission() {
        return Permissions.GAMES;
    }
}

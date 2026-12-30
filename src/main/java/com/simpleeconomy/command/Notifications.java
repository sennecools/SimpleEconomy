package com.simpleeconomy.command;

import com.google.gson.JsonObject;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.inventory.InboxEvent;
import com.simpleeconomy.market.MarketEvent;
import com.simpleeconomy.rewards.CoinflipEvent;
import com.simpleeconomy.rewards.CoinflipState;
import com.simpleeconomy.ui.CoinflipAnimator;
import com.simpleeconomy.ui.Feedback;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Turns committed service events into player feedback on the server thread. */
final class Notifications {

    private final MinecraftServer server;
    private final Executor mainThread;
    private final EconomyService economy;
    private final SaleNotices saleNotices;

    Notifications(MinecraftServer server, Executor mainThread, EconomyService economy, SaleNotices saleNotices) {
        this.server = server;
        this.mainThread = mainThread;
        this.economy = economy;
        this.saleNotices = saleNotices;
    }

    void coinflip(CoinflipEvent event) {
        onServerThread(() -> {
            switch (event) {
                case CoinflipEvent.Settled settled -> CoinflipAnimator.play(server, settled.challenge());
                case CoinflipEvent.Refunded refunded -> {
                    // Cancellation is already answered by whoever cancelled; only expiry is unprompted.
                    if (refunded.challenge().state() == CoinflipState.EXPIRED) {
                        online(refunded.challenge().creator(), player -> Feedback.info(player, Component.literal(
                                "Your coinflip expired; " + economy.format(refunded.challenge().stake()) + " refunded.")));
                    }
                }
            }
        });
    }

    void market(MarketEvent event) {
        onServerThread(() -> {
            switch (event) {
                case MarketEvent.Sale sale -> saleNotices.sold(sale.seller());
                case MarketEvent.BuyOrderFilled filled -> listening(filled.buyer(), NoticePreferences.ORDERS, player ->
                        orderFilled(player, filled));
            }
        });
    }

    void inbox(InboxEvent event) {
        onServerThread(() -> {
            switch (event) {
                case InboxEvent.ItemsAdded added -> listening(added.account(), NoticePreferences.INBOX,
                        Notifications::itemsAdded);
            }
        });
    }

    private void orderFilled(ServerPlayer player, MarketEvent.BuyOrderFilled filled) {
        String icon = NoticeLines.icon(filled.item(), server.registryAccess());
        JsonObject card = NoticeLines.card(filled.quantity() + "x " + filled.displayName());
        card.addProperty("item", icon);
        card.addProperty("hint", "Collect it in /inbox");
        if (NoticePreferences.show(player, NoticePreferences.ORDERS, card)) {
            Feedback.chime(player);
        } else {
            Feedback.success(player, NoticeLines.orderFilled(filled.quantity(), filled.displayName(), icon));
        }
    }

    private static void itemsAdded(ServerPlayer player) {
        JsonObject card = NoticeLines.card("New items to collect");
        card.addProperty("hint", "Open /inbox");
        if (!NoticePreferences.show(player, NoticePreferences.INBOX, card)) {
            player.sendSystemMessage(NoticeLines.inbox());
        }
    }

    private void onServerThread(Runnable task) {
        mainThread.execute(() -> {
            if (server.isSameThread()) {
                task.run();
            }
        });
    }

    private void listening(UUID id, String kind, Consumer<ServerPlayer> action) {
        online(id, player -> {
            if (NoticePreferences.wants(player, kind)) {
                action.accept(player);
            }
        });
    }

    private void online(UUID id, Consumer<ServerPlayer> action) {
        ServerPlayer player = server.getPlayerList().getPlayer(id);
        if (player != null) {
            action.accept(player);
        }
    }
}

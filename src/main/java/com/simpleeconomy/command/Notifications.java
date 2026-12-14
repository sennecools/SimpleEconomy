package com.simpleeconomy.command;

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

    Notifications(MinecraftServer server, Executor mainThread, EconomyService economy) {
        this.server = server;
        this.mainThread = mainThread;
        this.economy = economy;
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
                case MarketEvent.Sale sale -> online(sale.seller(), player -> Feedback.success(player, Component.literal(
                        "Sold " + sale.quantity() + "x " + sale.displayName() + " for +" + economy.format(sale.netIncome()))));
                case MarketEvent.BuyOrderFilled filled -> online(filled.buyer(), player -> Feedback.success(player,
                        Component.literal("Your buy order received " + filled.quantity() + "x " + filled.displayName()
                                + ". Collect it in /inbox.")));
            }
        });
    }

    void inbox(InboxEvent event) {
        onServerThread(() -> {
            switch (event) {
                case InboxEvent.ItemsAdded added -> online(added.account(), player ->
                        Feedback.actionBar(player, Component.literal("New items in your /inbox")));
            }
        });
    }

    private void onServerThread(Runnable task) {
        mainThread.execute(() -> {
            if (server.isSameThread()) {
                task.run();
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

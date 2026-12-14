package com.simpleeconomy.command;

import com.simpleeconomy.SimpleEconomy;
import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.inventory.InboxEntry;
import com.simpleeconomy.ui.CoinflipAnimator;
import com.simpleeconomy.ui.Feedback;
import com.simpleeconomy.ui.InventoryEvents;
import com.simpleeconomy.ui.InventoryPort;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Game bus listeners: lifecycle, login, ticks, commands and permission nodes. */
public final class ServerEvents {

    private static final int EXPIRY_INTERVAL_TICKS = 20;
    private static final int INTEREST_INTERVAL_TICKS = 6000;

    @SubscribeEvent
    public void onPermissionNodes(PermissionGatherEvent.Nodes event) {
        Permissions.register(event);
    }

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        AccountCommands.register(event.getDispatcher());
        MenuCommands.register(event.getDispatcher());
        CoinflipCommands.register(event.getDispatcher());
        AdminCommands.register(event.getDispatcher());
    }

    @SubscribeEvent
    public void onServerStarting(ServerStartingEvent event) {
        try {
            EconomyRuntime.start(event.getServer());
            SimpleEconomy.LOGGER.info("SimpleEconomy started");
        } catch (Exception | LinkageError e) {
            SimpleEconomy.LOGGER.error("SimpleEconomy failed to start; the economy is unavailable", e);
        }
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        EconomyRuntime.current().ifPresent(EconomyRuntime::beginStopping);
    }

    @SubscribeEvent
    public void onServerStopped(ServerStoppedEvent event) {
        EconomyRuntime.current().ifPresent(EconomyRuntime::stop);
    }

    @SubscribeEvent
    public void onServerTickStart(ServerTickEvent.Pre event) {
        EconomyRuntime.current().ifPresent(EconomyRuntime::tick);
    }

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        EconomyRuntime runtime = EconomyRuntime.current().orElse(null);
        if (runtime == null || runtime.stopping()) {
            return;
        }
        CoinflipAnimator.tick(event.getServer());
        int tick = event.getServer().getTickCount();
        if (tick % EXPIRY_INTERVAL_TICKS == 0) {
            runtime.coinflip().expireDue().exceptionally(failure -> {
                SimpleEconomy.LOGGER.warn("Coinflip expiry failed", failure);
                return 0;
            });
        }
        if (tick % INTEREST_INTERVAL_TICKS == 0) {
            runtime.payInterest();
        }
    }

    @SubscribeEvent
    public void onPlayerClone(PlayerEvent.Clone event) {
        InventoryEvents.onClone(event);
    }

    @SubscribeEvent
    public void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            EconomyRuntime.current().ifPresent(runtime -> load(runtime, player));
        }
    }

    private static void load(EconomyRuntime runtime, ServerPlayer player) {
        runtime.economy().ensureAccount(player.getUUID(), player.getGameProfile().getName())
                .thenComposeAsync(account -> {
                    if (account.status() != TransactionResult.Status.SUCCESS) {
                        SimpleEconomy.LOGGER.warn("Could not load account of {}: {}",
                                player.getGameProfile().getName(), account.status());
                    }
                    if (!connected(runtime, player)) {
                        return CompletableFuture.completedFuture(List.<InboxEntry>of());
                    }
                    return runtime.handoffs().recover(InventoryPort.of(player))
                            .thenCompose(report -> runtime.handoffs().inbox(player.getUUID()));
                }, runtime.mainThread())
                .whenCompleteAsync((entries, failure) -> {
                    if (failure != null) {
                        SimpleEconomy.LOGGER.error("Login processing failed for {}", player.getGameProfile().getName(), failure);
                    } else if (!entries.isEmpty() && connected(runtime, player)) {
                        Feedback.info(player, CommandSupport.runLink(
                                "You have " + entries.size() + " item stack(s) waiting in /inbox", "/inbox"));
                    }
                }, runtime.mainThread());
    }

    private static boolean connected(EconomyRuntime runtime, ServerPlayer player) {
        return runtime.server().isSameThread() && !player.hasDisconnected();
    }
}

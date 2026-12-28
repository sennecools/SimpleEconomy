package com.simpleeconomy.command;

import com.mojang.brigadier.CommandDispatcher;
import com.simpleeconomy.SimpleEconomy;
import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.economy.AccountResult;
import com.simpleeconomy.inventory.InboxEntry;
import com.simpleeconomy.ui.CoinflipAnimator;
import com.simpleeconomy.ui.Feedback;
import com.simpleeconomy.ui.InventoryPort;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
//? if neoforge {
import com.simpleeconomy.ui.InventoryEvents;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;
//?} else {
/*import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
*///?}

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Platform listeners for lifecycle, login, ticks, commands and permission nodes, routed to shared handlers. */
public final class ServerEvents {

    private static final int EXPIRY_INTERVAL_TICKS = 20;
    private static final int INTEREST_INTERVAL_TICKS = 6000;

    //? if neoforge {
    @SubscribeEvent
    public void onPermissionNodes(PermissionGatherEvent.Nodes event) {
        Permissions.register(event);
    }

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        registerCommands(event.getDispatcher());
    }

    @SubscribeEvent
    public void onServerStarting(ServerStartingEvent event) {
        serverStarting(event.getServer());
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        serverStopping();
    }

    @SubscribeEvent
    public void onServerStopped(ServerStoppedEvent event) {
        serverStopped();
    }

    @SubscribeEvent
    public void onServerTickStart(ServerTickEvent.Pre event) {
        tickStart();
    }

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        tickEnd(event.getServer());
    }

    @SubscribeEvent
    public void onPlayerClone(PlayerEvent.Clone event) {
        InventoryEvents.onClone(event);
    }

    @SubscribeEvent
    public void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            playerJoined(player);
        }
    }

    @SubscribeEvent
    public void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            playerLeft(player);
        }
    }
    //?} else {
    /*public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) -> registerCommands(dispatcher));
        // SERVER_STARTED, like NeoForge's ServerStartingEvent, runs once the levels are loaded and before the first tick
        ServerLifecycleEvents.SERVER_STARTED.register(ServerEvents::serverStarting);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> serverStopping());
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> serverStopped());
        ServerTickEvents.START_SERVER_TICK.register(server -> tickStart());
        ServerTickEvents.END_SERVER_TICK.register(ServerEvents::tickEnd);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> playerJoined(handler.getPlayer()));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> playerLeft(handler.getPlayer()));
    }
    *///?}

    private static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        AccountCommands.register(dispatcher);
        MenuCommands.register(dispatcher);
        CoinflipCommands.register(dispatcher);
        GameCommands.register(dispatcher);
        RequestCommands.register(dispatcher);
        TradeCommands.register(dispatcher);
        AdminCommands.register(dispatcher);
    }

    private static void serverStarting(MinecraftServer server) {
        SimpleEconomy.attachServer(server);
        try {
            EconomyRuntime.start(server);
            SimpleEconomy.LOGGER.info("SimpleEconomy started");
        } catch (Exception | LinkageError e) {
            SimpleEconomy.LOGGER.error("SimpleEconomy failed to start; the economy is unavailable", e);
        }
    }

    private static void serverStopping() {
        EconomyRuntime.current().ifPresent(EconomyRuntime::beginStopping);
    }

    private static void serverStopped() {
        try {
            EconomyRuntime.current().ifPresent(EconomyRuntime::stop);
        } finally {
            SimpleEconomy.attachServer(null);
        }
    }

    private static void tickStart() {
        EconomyRuntime.current().ifPresent(EconomyRuntime::tick);
    }

    private static void tickEnd(MinecraftServer server) {
        EconomyRuntime runtime = EconomyRuntime.current().orElse(null);
        if (runtime == null || runtime.stopping()) {
            return;
        }
        CoinflipAnimator.tick(server);
        runtime.dailyReminders().tick(runtime);
        runtime.saleNotices().tick();
        runtime.requests().tick();
        runtime.trades().tick();
        runtime.games().tick();
        int tick = server.getTickCount();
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

    private static void playerJoined(ServerPlayer player) {
        EconomyRuntime.current().ifPresent(runtime -> {
            runtime.daily().connected(player.getUUID());
            load(runtime, player);
            runtime.dailyReminders().schedule(player.getUUID(), runtime.server().getTickCount());
            runtime.saleNotices().joined(player.getUUID());
        });
    }

    private static void playerLeft(ServerPlayer player) {
        // Fabric may report this from a network thread, so a quick rejoin can already have taken the place.
        EconomyRuntime.current().ifPresent(runtime -> runtime.mainThread().execute(() -> {
            ServerPlayer online = runtime.server().getPlayerList().getPlayer(player.getUUID());
            if (online == null || online == player) {
                runtime.daily().disconnected(player.getUUID());
                runtime.requests().disconnected(player.getUUID());
                runtime.games().left(player.getUUID());
            }
            runtime.trades().disconnected(player);
        }));
    }

    private static void load(EconomyRuntime runtime, ServerPlayer player) {
        String name = profileName(player);
        CompletableFuture<AccountResult> loaded = runtime.economy().ensureAccount(player.getUUID(), name);
        loaded
                .thenComposeAsync(account -> {
                    if (account.status() != TransactionResult.Status.SUCCESS) {
                        SimpleEconomy.LOGGER.warn("Could not load account of {}: {}", name, account.status());
                    }
                    if (!connected(runtime, player)) {
                        return CompletableFuture.completedFuture(List.<InboxEntry>of());
                    }
                    return runtime.handoffs().recover(InventoryPort.of(player))
                            .thenCompose(report -> runtime.handoffs().inbox(player.getUUID()));
                }, runtime.mainThread())
                .whenCompleteAsync((entries, failure) -> {
                    if (failure != null) {
                        SimpleEconomy.LOGGER.error("Login processing failed for {}", name, failure);
                    } else if (!entries.isEmpty() && connected(runtime, player)) {
                        Feedback.info(player, CommandSupport.runLink(
                                "You have " + entries.size() + " item stack(s) waiting in /inbox", "/inbox"));
                    }
                }, runtime.mainThread());
        // Its own chain, so that a problem in games never holds back the items above.
        loaded.thenAcceptAsync(account -> {
            if (account.status() == TransactionResult.Status.SUCCESS && connected(runtime, player)) {
                runtime.games().joined(player);
            }
        }, runtime.mainThread()).exceptionally(failure -> {
            SimpleEconomy.LOGGER.error("Finished games could not be shown to {}", name, failure);
            return null;
        });
    }

    private static String profileName(ServerPlayer player) {
        //? if >=1.21.9 {
        /*return player.getGameProfile().name();*/
        //?} else {
        return player.getGameProfile().getName();
        //?}
    }

    private static boolean connected(EconomyRuntime runtime, ServerPlayer player) {
        return runtime.server().isSameThread() && !player.hasDisconnected();
    }
}

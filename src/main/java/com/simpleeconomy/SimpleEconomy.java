package com.simpleeconomy;

import com.simpleeconomy.command.ServerEvents;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
//? if neoforge {
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
//?} else {
/*import com.simpleeconomy.ui.InventoryEvents;
import net.fabricmc.api.DedicatedServerModInitializer;
*///?}

// Dedicated only: a LAN host is loaded from level.dat, not the player file the item handoff journal relies on.
//? if neoforge {
@Mod(value = SimpleEconomy.MOD_ID, dist = Dist.DEDICATED_SERVER)
public final class SimpleEconomy {
//?} else {
/*public final class SimpleEconomy implements DedicatedServerModInitializer {
*///?}
    public static final String MOD_ID = "simpleeconomy";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static volatile MinecraftServer server;

    //? if neoforge {
    public SimpleEconomy() {
        NeoForge.EVENT_BUS.register(new ServerEvents());
    }
    //?} else {
    /*@Override
    public void onInitializeServer() {
        InventoryEvents.initialize();
        ServerEvents.register();
    }
    *///?}

    /** The running server, from just before the economy starts until the server has stopped; otherwise null. */
    public static MinecraftServer server() {
        return server;
    }

    /** Lifecycle hook for {@link ServerEvents} only. */
    public static void attachServer(MinecraftServer running) {
        server = running;
    }
}

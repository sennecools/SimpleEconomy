package com.simpleeconomy;

import com.simpleeconomy.command.ServerEvents;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Dedicated only: a LAN host is loaded from level.dat, not the player file the item handoff journal relies on.
@Mod(value = SimpleEconomy.MOD_ID, dist = Dist.DEDICATED_SERVER)
public final class SimpleEconomy {
    public static final String MOD_ID = "simpleeconomy";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public SimpleEconomy() {
        NeoForge.EVENT_BUS.register(new ServerEvents());
    }
}

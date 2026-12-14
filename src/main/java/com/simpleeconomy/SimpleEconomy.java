package com.simpleeconomy;

import com.simpleeconomy.command.ServerEvents;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(SimpleEconomy.MOD_ID)
public final class SimpleEconomy {
    public static final String MOD_ID = "simpleeconomy";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public SimpleEconomy() {
        NeoForge.EVENT_BUS.register(new ServerEvents());
    }
}

package com.simpleeconomy.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;

class CoinflipCommandsTest {

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void everyFormRuns() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        CoinflipCommands.register(dispatcher);

        for (String path : List.of("coinflip", "coinflip accept id", "coinflip review id", "coinflip decline id",
                "coinflip cancel id", "coinflip amount", "coinflip amount player", "coinflip amount heads",
                "coinflip amount tails player")) {
            CommandNode<CommandSourceStack> node = dispatcher.findNode(List.of(path.split(" ")));
            assertNotNull(node, path);
            assertNotNull(node.getCommand(), path);
        }
    }
}

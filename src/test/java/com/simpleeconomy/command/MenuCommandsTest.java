package com.simpleeconomy.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MenuCommandsTest {

    @Test
    void economyIsAnExecutableAliasOfMenu() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        MenuCommands.register(dispatcher);

        for (String name : new String[] {"menu", "economy"}) {
            CommandNode<CommandSourceStack> node = dispatcher.getRoot().getChild(name);
            assertNotNull(node, "/" + name + " is not registered");
            assertNotNull(node.getCommand(), "/" + name + " does not run without arguments");
            assertTrue(node.getChildren().isEmpty(), "/" + name + " takes arguments");
        }
    }
}

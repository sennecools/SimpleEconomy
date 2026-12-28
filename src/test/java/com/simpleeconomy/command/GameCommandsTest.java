package com.simpleeconomy.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
//? if neoforge {
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;
//?}

import java.util.List;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameCommandsTest {

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void everyFormRuns() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        GameCommands.register(dispatcher);

        for (String path : List.of("games", "race", "race leave", "race pig amount", "connect4", "connect4 player",
                "connect4 player stake", "connect4 accept player", "connect4 decline player", "connect4 cancel")) {
            CommandNode<CommandSourceStack> node = dispatcher.findNode(List.of(path.split(" ")));
            assertNotNull(node, path);
            assertNotNull(node.getCommand(), path);
        }
        assertNull(dispatcher.findNode(List.of("race", "pig")).getCommand(), "a pig without an amount runs");
    }

    @Test
    void pigsCountFromOneInAnyCase() {
        assertEquals(OptionalInt.of(1), GameCommands.pig("truffle"));
        assertEquals(OptionalInt.of(2), GameCommands.pig("Biscuit"));
        assertEquals(OptionalInt.of(3), GameCommands.pig("HAMLET"));
        assertEquals(OptionalInt.of(4), GameCommands.pig("turbo"));
        assertEquals(OptionalInt.empty(), GameCommands.pig("4"));
        assertEquals(OptionalInt.empty(), GameCommands.pig("piglet"));
    }

    //? if neoforge {
    @Test
    void theGamesNodeIsRegistered() {
        PermissionGatherEvent.Nodes event = new PermissionGatherEvent.Nodes();
        Permissions.register(event);

        assertTrue(event.getNodes().stream().anyMatch(node -> node.getNodeName().equals("simpleeconomy.games")));
    }
    //?}
}

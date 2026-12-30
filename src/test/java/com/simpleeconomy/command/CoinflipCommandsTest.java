package com.simpleeconomy.command;

import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import com.simpleeconomy.rewards.CoinSide;
import com.simpleeconomy.rewards.CoinflipChallenge;
import com.simpleeconomy.rewards.CoinflipState;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class CoinflipCommandsTest {

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void theInvitationCardCarriesTheStakeAndTheStoredTimes() {
        CoinflipChallenge challenge = new CoinflipChallenge(UUID.randomUUID(), new UUID(0, 1),
                Optional.of(new UUID(0, 2)), Optional.empty(), 500, CoinSide.HEADS, CoinflipState.OPEN,
                Optional.empty(), Optional.empty(), 0, 1_000, 61_000, OptionalLong.empty());

        JsonObject card = CoinflipCommands.details(new JsonObject(), challenge, 2_000, amount -> amount + " coins");

        assertEquals(challenge.challengeId().toString(), card.get("requestId").getAsString());
        assertEquals("500 coins", card.get("money").getAsString());
        assertEquals("500 coins", card.get("stake").getAsString());
        assertEquals("Coinflip", card.get("game").getAsString());
        assertEquals(1_000, card.get("createdAt").getAsLong());
        assertEquals(2_000, card.get("sentAt").getAsLong());
        assertEquals(61_000, card.get("expiresAt").getAsLong());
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

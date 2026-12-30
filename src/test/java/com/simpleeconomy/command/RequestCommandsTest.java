package com.simpleeconomy.command;

import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import com.simpleeconomy.request.ChatRequest;
import com.simpleeconomy.request.ChatRequestService;
import com.simpleeconomy.request.RequestLimits;
import com.simpleeconomy.request.RequestType;
import com.simpleeconomy.request.SendResult;
import com.simpleeconomy.request.SendStatus;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class RequestCommandsTest {

    private static final UUID ALEX = new UUID(0, 1);
    private static final UUID JADE = new UUID(0, 2);

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void lineShowsTheStoredPhraseAndButtonsCarryTheId() {
        ChatRequest request = new ChatRequest(UUID.randomUUID(), "trade", ALEX, JADE, "", "wants to trade with you.", 1);

        Component line = ChatRequests.requestLine("Alex", request);

        assertEquals("Alex wants to trade with you. [Accept] [Decline]", line.getString());
        assertEquals(List.of("/requests accept " + request.id(), "/requests decline " + request.id()), commands(line));
    }

    @Test
    void onlyTheTradeCardIsShorterThanItsChatPhrase() {
        assertEquals("Alex wants to trade", ChatRequests.cardText("trade", "Alex", "wants to trade with you."));
        assertEquals("Alex wants to play with you", ChatRequests.cardText("connect4", "Alex", "wants to play with you."));
    }

    @Test
    void theCardCarriesTheIdAndKeepsItsText() {
        ChatRequest request = request("trade", "");

        JsonObject card = ChatRequests.answerable(NoticeLines.card("Alex wants to trade"), request);

        assertEquals("Alex wants to trade", card.get("text").getAsString());
        assertEquals(request.id().toString(), card.get("requestId").getAsString());
    }

    @Test
    void aGameCardTellsTheGameTheStakeAndTheRealTimes() {
        ChatRequest request = new ChatRequest(UUID.randomUUID(), "connect4", ALEX, JADE, "stake=250", "wants to play.",
                90_000);

        JsonObject card = ChatRequests.details(NoticeLines.card("Alex wants to play"), request, 1_000_000, 30_000,
                amount -> amount + " coins");

        assertEquals("Alex wants to play", card.get("text").getAsString());
        assertEquals("Connect four", card.get("game").getAsString());
        assertEquals("250 coins", card.get("stake").getAsString());
        assertEquals(1_000_000, card.get("createdAt").getAsLong());
        assertEquals(1_000_000, card.get("sentAt").getAsLong());
        assertEquals(1_060_000, card.get("expiresAt").getAsLong());
    }

    @Test
    void aFreeGameIsFreeAndATradeNamesNoGame() {
        JsonObject free = ChatRequests.details(new JsonObject(), request("connect4", "stake=0"), 0, 0, Long::toString);
        JsonObject trade = ChatRequests.details(new JsonObject(), request("trade", ""), 0, 0, Long::toString);

        assertEquals("Free", free.get("stake").getAsString());
        assertFalse(trade.has("game"));
        assertFalse(trade.has("stake"));
    }

    @Test
    void theKeyAcceptsOnlyWhatIsKnownToBeFree() {
        assertEquals(ChatRequests.Review.ACCEPT, review(request("trade", "")));
        assertEquals(ChatRequests.Review.ACCEPT, review(request("connect4", "stake=0")));
        for (String terms : List.of("stake=1", "stake=100", "stake=-1", "stake=00", "stake=", "")) {
            assertEquals(ChatRequests.Review.CONFIRM, review(request("connect4", terms)), terms);
        }
        assertEquals(ChatRequests.Review.CONFIRM, review(request("unknown", "stake=0")));
    }

    @Test
    void theKeyDoesNothingForAnotherPlayerOrAClosedRequest() {
        ChatRequest request = request("connect4", "stake=0");

        assertEquals(ChatRequests.Review.GONE, ChatRequests.reviewOf(List.of(request), request.id(), ALEX));
        assertEquals(ChatRequests.Review.GONE, ChatRequests.reviewOf(List.of(request), UUID.randomUUID(), JADE));
        assertEquals(ChatRequests.Review.GONE, ChatRequests.reviewOf(List.of(), request.id(), JADE));
    }

    @Test
    void inviteBackShowsTheOpenRequest() {
        ChatRequestService service = new ChatRequestService(() -> 0, id -> true, (id, kind) -> true);
        service.register(new RequestType("game", "games.invite",
                () -> new RequestLimits(true, Duration.ofSeconds(60), Duration.ofSeconds(30))), request -> { });
        ChatRequest open = service.send("game", ALEX, JADE, "stake=100", "wants to play for 100 coins.")
                .request().orElseThrow();

        SendResult back = service.send("game", JADE, ALEX, "stake=5", "wants to play for 5 coins.");
        Component line = ChatRequests.requestLine("Alex", back.request().orElseThrow());

        assertEquals(SendStatus.REVERSE_OPEN, back.status());
        assertEquals("Alex wants to play for 100 coins. [Accept] [Decline]", line.getString());
        assertEquals(List.of("/requests accept " + open.id(), "/requests decline " + open.id()), commands(line));
    }

    @Test
    void declineOffersToStopThatType() {
        Component line = ChatRequests.declinedLine("trade");

        assertEquals("Declined. [Stop these requests]", line.getString());
        assertEquals(List.of("/requests mute trade"), commands(line));
    }

    @Test
    void waitRoundsUp() {
        assertEquals("1 second", ChatRequests.seconds(Duration.ZERO));
        assertEquals("1 second", ChatRequests.seconds(Duration.ofMillis(1000)));
        assertEquals("2 seconds", ChatRequests.seconds(Duration.ofMillis(1001)));
    }

    @Test
    void everyButtonHasACommand() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        RequestCommands.register(dispatcher);

        for (String path : List.of("accept id", "review id", "decline id", "mute type", "unmute type")) {
            CommandNode<CommandSourceStack> node = dispatcher.findNode(List.of(("requests " + path).split(" ")));
            assertNotNull(node, path);
            assertNotNull(node.getCommand(), path);
        }
    }

    private static ChatRequest request(String type, String terms) {
        return new ChatRequest(UUID.randomUUID(), type, ALEX, JADE, terms, "wants to play.", 1);
    }

    private static ChatRequests.Review review(ChatRequest request) {
        return ChatRequests.reviewOf(List.of(request), request.id(), JADE);
    }

    private static List<String> commands(Component line) {
        return line.getSiblings().stream()
                .map(part -> part.getStyle().getClickEvent())
                .filter(Objects::nonNull)
                .map(RequestCommandsTest::command)
                .toList();
    }

    private static String command(ClickEvent event) {
        //? if >=1.21.5 {
        /*return ((ClickEvent.RunCommand) event).command();
        *///?} else {
        return event.getValue();
        //?}
    }
}

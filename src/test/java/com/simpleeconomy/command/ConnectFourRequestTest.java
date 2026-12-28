package com.simpleeconomy.command;

import com.simpleeconomy.core.Money;
import com.simpleeconomy.request.AnswerStatus;
import com.simpleeconomy.request.ChatRequest;
import com.simpleeconomy.request.ChatRequestService;
import com.simpleeconomy.request.RequestLimits;
import com.simpleeconomy.request.RequestType;
import com.simpleeconomy.request.SendResult;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConnectFourRequestTest {

    private static final UUID ALEX = new UUID(0, 1);
    private static final UUID JADE = new UUID(0, 2);
    private static final Map<UUID, String> NAMES = Map.of(ALEX, "Alex", JADE, "Jade");
    private static final Optional<String> CHAT = Optional.empty();

    private final FakeHost host = new FakeHost();
    private final GameInvites invites = new GameInvites(host);
    private final ChatRequestService service = new ChatRequestService(() -> host.now, host::online,
            (player, kind) -> host.wantsInvites(player));
    private boolean enabled = true;

    ConnectFourRequestTest() {
        service.register(new RequestType(GameInvites.TYPE, NoticePreferences.GAMES_INVITE,
                () -> new RequestLimits(enabled, Duration.ofSeconds(60), Duration.ofSeconds(30))), invites.handler());
    }

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private final class FakeHost implements GameInvites.Host {
        private final Set<UUID> offline = new HashSet<>();
        private final Set<UUID> banned = new HashSet<>();
        private final Set<UUID> muted = new HashSet<>();
        private final Map<UUID, Long> coins = new HashMap<>();
        private final List<String> chat = new ArrayList<>();
        private final List<String> started = new ArrayList<>();
        private Optional<String> refusal = Optional.empty();
        private Money.Currency currency = labels("coin", "coins", "");
        private long now;

        @Override
        public boolean online(UUID player) {
            return !offline.contains(player);
        }

        @Override
        public boolean allowed(UUID player) {
            return !banned.contains(player);
        }

        @Override
        public boolean wantsInvites(UUID player) {
            return !muted.contains(player);
        }

        @Override
        public String name(UUID player) {
            return NAMES.get(player);
        }

        @Override
        public Money.Currency currency() {
            return currency;
        }

        @Override
        public boolean canPay(UUID player, long amount) {
            return coins.getOrDefault(player, Long.MAX_VALUE) >= amount;
        }

        @Override
        public Optional<ChatRequest> find(UUID sender, UUID target) {
            return service.find(GameInvites.TYPE, sender, target);
        }

        @Override
        public SendResult send(UUID sender, UUID target, String terms, String phrase, ChatRequests.SenderLines lines) {
            SendResult result = service.send(GameInvites.TYPE, sender, target, terms, phrase);
            switch (result.status()) {
                case SENT -> {
                    say(target, line(result));
                    say(sender, lines.sent().getString());
                }
                case REVERSE_OPEN -> say(sender, line(result));
                case ALREADY_OPEN -> say(sender, lines.alreadyOpen().apply(result.request().orElseThrow()).getString());
                default -> say(sender, ChatRequests.refusal(result, name(target)));
            }
            return result;
        }

        @Override
        public void refuse(UUID player, String reason) {
            say(player, reason);
        }

        @Override
        public Optional<String> refusal(UUID sender, UUID target, long stake) {
            return refusal;
        }

        @Override
        public void start(UUID sender, UUID target, long stake) {
            started.add(name(sender) + "-" + name(target) + ":" + stake);
        }

        private void say(UUID player, String text) {
            chat.add(name(player) + "< " + text);
        }

        private String line(SendResult result) {
            ChatRequest request = result.request().orElseThrow();
            return ChatRequests.requestLine(name(request.sender()), request).getString();
        }
    }

    @Test
    void acceptStartsOnceOnTheStakeFromTheLine() {
        assertEquals(CHAT, invites.ask(ALEX, JADE, 100));
        assertEquals(List.of("Jade< Alex wants to play Connect four for 100 coins. [Accept] [Decline]",
                "Alex< You asked Jade to play Connect four for 100 coins. [Cancel]"), host.chat);
        assertEquals(List.of(), host.started);

        UUID id = open(ALEX, JADE).id();
        assertEquals(AnswerStatus.DONE, service.accept(id, JADE).status());
        assertEquals(AnswerStatus.GONE, service.accept(id, JADE).status());
        assertEquals(List.of("Alex-Jade:100"), host.started);
    }

    @Test
    void currencyFormattingNeverBreaksARequestOrChangesTheStake() {
        Map<Money.Currency, String> shown = Map.of(
                labels("coin", "\u00a76coins\u00a7r", ""), "100 coins",
                labels("coin", "\u00a76", ""), "100 coins",
                labels("coin", "gold\u2028coins", ""), "100 goldcoins",
                labels("coin", "coins", "\u00a7"), "100 coins",
                labels("coin", "coins", "\u00a7a$"), "$100");
        shown.forEach((currency, price) -> {
            host.currency = currency;
            host.chat.clear();

            assertEquals(CHAT, invites.ask(ALEX, JADE, 100));
            assertEquals("Jade< Alex wants to play Connect four for " + price + ". [Accept] [Decline]", host.chat.get(0));
            assertEquals("stake=100", open(ALEX, JADE).terms());
            service.accept(open(ALEX, JADE).id(), JADE);
        });
        assertEquals(shown.size(), host.started.size());
    }

    @Test
    void aFreeGameNamesNoCoins() {
        invites.ask(ALEX, JADE, 0);
        service.accept(open(ALEX, JADE).id(), JADE);

        assertEquals("Jade< Alex wants to play Connect four for free. [Accept] [Decline]", host.chat.get(0));
        assertEquals(List.of("Alex-Jade:0"), host.started);
    }

    @Test
    void askingBackShowsTheOpenRequestWhateverTheStake() {
        invites.ask(JADE, ALEX, 5000);
        UUID id = open(JADE, ALEX).id();
        host.chat.clear();
        // Would refuse 5 as a new stake.
        host.refusal = Optional.of("The stake is too low.");

        for (long stake : new long[] {5, 5000}) {
            assertEquals(CHAT, invites.ask(ALEX, JADE, stake));
        }

        String line = "Alex< Jade wants to play Connect four for 5000 coins. [Accept] [Decline]";
        assertEquals(List.of(line, line), host.chat);
        assertEquals(List.of(), host.started);
        assertEquals(id, open(JADE, ALEX).id());
    }

    @Test
    void aSecondStakeNeverReplacesTheFirst() {
        invites.ask(ALEX, JADE, 100);
        host.chat.clear();

        assertEquals(CHAT, invites.ask(ALEX, JADE, 900));
        assertEquals(List.of("Alex< You already asked Jade, for 100 coins. [Cancel]"), host.chat);
        service.accept(open(ALEX, JADE).id(), JADE);
        assertEquals(List.of("Alex-Jade:100"), host.started);
    }

    @Test
    void anOldLineCannotAcceptANewRequest() {
        invites.ask(ALEX, JADE, 100);
        UUID old = open(ALEX, JADE).id();
        service.withdraw(GameInvites.TYPE, ALEX);
        host.now += 30_000;
        invites.ask(ALEX, JADE, 900);

        assertEquals(AnswerStatus.GONE, service.accept(old, JADE).status());
        assertEquals(List.of(), host.started);
        assertEquals("stake=900", open(ALEX, JADE).terms());
    }

    @Test
    void aRematchNeedsANewAccept() {
        invites.ask(ALEX, JADE, 100);
        UUID first = open(ALEX, JADE).id();
        service.accept(first, JADE);

        assertEquals(CHAT, invites.ask(ALEX, JADE, 100));
        assertEquals(CHAT, invites.ask(JADE, ALEX, 100));
        assertEquals(AnswerStatus.GONE, service.accept(first, JADE).status());
        assertEquals(1, host.started.size());

        service.accept(open(ALEX, JADE).id(), JADE);
        assertEquals(2, host.started.size());
    }

    @Test
    void declineAndExpiryStartNothingAndMakeTheSenderWait() {
        invites.ask(ALEX, JADE, 100);
        service.decline(open(ALEX, JADE).id(), JADE);
        assertEquals(Optional.of("Wait 30 seconds before you ask Jade again."), invites.ask(ALEX, JADE, 100));

        host.now += 30_000;
        invites.ask(ALEX, JADE, 100);
        UUID id = open(ALEX, JADE).id();
        host.now += 60_000;
        assertEquals(AnswerStatus.GONE, service.accept(id, JADE).status());
        assertEquals(List.of(), host.started);
    }

    @Test
    void bothPlayersNeedThePermissionAlsoOnAccept() {
        host.banned.add(JADE);
        assertEquals(Optional.of("Jade is not allowed to play games."), invites.ask(ALEX, JADE, 0));
        host.banned.clear();
        invites.ask(ALEX, JADE, 0);
        UUID id = open(ALEX, JADE).id();

        for (UUID player : List.of(ALEX, JADE)) {
            host.banned.add(player);
            assertEquals(AnswerStatus.REFUSED, service.accept(id, JADE).status());
            host.banned.clear();
        }
        assertEquals(List.of(), host.started);
        assertEquals(AnswerStatus.DONE, service.accept(id, JADE).status());
    }

    @Test
    void aRefusalOfTheGamesKeepsTheRequestOpen() {
        invites.ask(ALEX, JADE, 100);
        host.refusal = Optional.of("Alex is in another game.");

        assertEquals("Alex is in another game.", service.accept(open(ALEX, JADE).id(), JADE).message());
        assertEquals(List.of(), host.started);
        host.refusal = Optional.empty();
        assertEquals(AnswerStatus.DONE, service.accept(open(ALEX, JADE).id(), JADE).status());
    }

    @Test
    void whatCannotStartIsNotSent() {
        host.coins.put(ALEX, 99L);
        assertRefused("You do not have 100 coins.", ALEX, JADE);
        host.coins.clear();
        host.refusal = Optional.of("Connect four is closed.");
        assertRefused("Connect four is closed.", ALEX, JADE);
        host.refusal = Optional.empty();
        assertRefused("You cannot play against yourself.", ALEX, ALEX);
        host.offline.add(JADE);
        assertRefused("Jade is not online.", ALEX, JADE);
        host.offline.clear();
        enabled = false;
        assertRefused("These requests are turned off.", ALEX, JADE);
    }

    @Test
    void aMutedPlayerSeesNothing() {
        host.muted.add(JADE);

        assertRefused("Jade is not taking requests right now.", ALEX, JADE);
    }

    @Test
    void theRaceLineFollowsTheSwitchAndThePermission() {
        assertTrue(invites.wants(JADE));
        host.muted.add(JADE);
        assertFalse(invites.wants(JADE));
        host.muted.clear();
        host.banned.add(JADE);
        assertFalse(invites.wants(JADE));
        host.banned.clear();
        host.offline.add(JADE);
        assertFalse(invites.wants(JADE));
    }

    private static Money.Currency labels(String singular, String plural, String symbol) {
        return new Money.Currency(singular, plural, symbol, true, 0, false, true);
    }

    private ChatRequest open(UUID sender, UUID target) {
        return service.find(GameInvites.TYPE, sender, target).orElseThrow();
    }

    private void assertRefused(String reason, UUID sender, UUID target) {
        host.chat.clear();
        assertEquals(Optional.of(reason), invites.ask(sender, target, 100));
        assertEquals(List.of(NAMES.get(sender) + "< " + reason), host.chat);
        assertTrue(service.open(sender).isEmpty());
    }
}

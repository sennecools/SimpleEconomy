package com.simpleeconomy.request;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatRequestServiceTest {

    private static final long EXPIRY = 60_000;
    private static final long COOLDOWN = 30_000;
    private static final String TYPE = "connect4";
    private static final String AUTO = "auto";
    private static final String KIND = "games.invite";
    private static final String TERMS = "stake=100";
    private static final String PHRASE = "wants to play for 100 points.";

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final UUID carol = UUID.randomUUID();
    private final UUID dave = UUID.randomUUID();
    private final UUID erin = UUID.randomUUID();
    private final Set<UUID> online = new HashSet<>(List.of(alice, bob, carol, dave, erin));
    private final Set<UUID> muted = new HashSet<>();
    private final List<String> askedKinds = new ArrayList<>();
    private final Handler handler = new Handler();
    private RequestLimits limits = new RequestLimits(true, Duration.ofMillis(EXPIRY), Duration.ofMillis(COOLDOWN));
    private long now = 1_000;
    private ChatRequestService service;

    @BeforeEach
    void create() {
        service = new ChatRequestService(() -> now, online::contains, (player, kind) -> {
            askedKinds.add(kind);
            return !muted.contains(player);
        });
        service.register(new RequestType(TYPE, KIND, () -> limits), handler);
        service.register(new RequestType(AUTO, KIND, () -> limits, true), handler);
    }

    @Test
    void sendOpensOneRequestWithFixedText() {
        SendResult sent = send(alice, bob);

        assertEquals(SendStatus.SENT, sent.status());
        ChatRequest request = sent.request().orElseThrow();
        assertEquals(new ChatRequest(request.id(), TYPE, alice, bob, TERMS, PHRASE, now + EXPIRY), request);
        assertEquals(Optional.of(request), service.find(TYPE, alice, bob));
        assertEquals(Optional.empty(), service.find(TYPE, bob, alice));
        assertEquals(Optional.empty(), service.find(AUTO, alice, bob));
        assertEquals(List.of(request), service.open(alice));
        assertEquals(List.of(request), service.open(bob));
        assertEquals(List.of(), service.open(carol));
        assertEquals(List.of(KIND), askedKinds);
    }

    @Test
    void openReturnsACopy() {
        ChatRequest request = sent(alice, bob);
        List<ChatRequest> before = service.open(alice);
        service.withdraw(TYPE, alice);
        assertEquals(List.of(request), before);
    }

    @Test
    void sendRefusesSelfOfflineDisabledAndMuted() {
        assertEquals(SendStatus.SELF, send(alice, alice).status());
        online.remove(bob);
        assertEquals(SendStatus.OFFLINE, send(alice, bob).status());
        assertEquals(SendStatus.OFFLINE, send(bob, alice).status());
        online.add(bob);
        muted.add(bob);
        assertEquals(SendStatus.NOT_TAKING, send(alice, bob).status());
        muted.clear();
        enabled(false);
        assertEquals(SendStatus.DISABLED, send(alice, bob).status());
        assertEquals(List.of(), service.open(alice));
        assertEquals(List.of(), handler.calls);
    }

    @Test
    void aSenderHasAtMostThreeOpenRequestsOverAllTypes() {
        ChatRequest first = sent(alice, bob);
        sent(alice, carol);
        assertEquals(SendStatus.SENT, service.send(AUTO, alice, dave, TERMS, PHRASE).status());
        assertEquals(SendStatus.TOO_MANY, send(alice, erin).status());
        assertEquals(SendStatus.SENT, send(erin, alice).status());

        service.accept(first.id(), bob);
        assertEquals(SendStatus.SENT, send(alice, dave).status());
    }

    @Test
    void theSameSenderAgainKeepsTheOldTermsAndPhrase() {
        ChatRequest first = sent(alice, bob);
        SendResult again = service.send(TYPE, alice, bob, "stake=5", "wants to play for 5 points.");
        assertEquals(SendStatus.ALREADY_OPEN, again.status());
        assertEquals(Optional.of(first), again.request());
        assertEquals(List.of(first), service.open(bob));
    }

    @Test
    void anOldIdNeverAcceptsANewerRequest() {
        ChatRequest old = sent(alice, bob);
        service.withdraw(TYPE, alice);
        now += COOLDOWN;
        ChatRequest newer = sent(alice, bob);

        assertNotEquals(old.id(), newer.id());
        assertEquals(AnswerStatus.GONE, service.accept(old.id(), bob).status());
        assertEquals(AnswerStatus.GONE, service.decline(old.id(), bob).status());
        assertEquals(List.of(newer), service.open(bob));
        assertEquals(List.of(), handler.accepted);
    }

    @Test
    void badTermsAndPhrasesAreRefused() {
        List<String> bad = List.of("", "   ", "x".repeat(201), "two\nlines", "two\rlines", "tab\there", "\u00a7cred",
                "line\u2028separator", "paragraph\u2029separator", "next\u0085line", "delete\u007f");
        for (String phrase : bad) {
            assertThrows(IllegalArgumentException.class, () -> service.send(TYPE, alice, bob, TERMS, phrase), phrase);
        }
        assertThrows(IllegalArgumentException.class, () -> service.send(TYPE, alice, bob, "x".repeat(1_025), PHRASE));
        assertThrows(IllegalArgumentException.class, () -> service.send("unknown", alice, bob, TERMS, PHRASE));
        assertEquals(List.of(), service.open(alice));

        assertEquals(SendStatus.SENT, service.send(TYPE, alice, bob, "x".repeat(1_024), "x".repeat(200)).status());
        assertEquals(SendStatus.SENT, service.send(TYPE, alice, carol, "", "x").status());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aReverseInviteNeverAcceptsByDefault(boolean equalTerms) {
        ChatRequest first = sent(alice, bob);
        SendResult back = service.send(TYPE, bob, alice, equalTerms ? TERMS : "stake=5", equalTerms ? PHRASE : "wants 5.");

        assertEquals(SendStatus.REVERSE_OPEN, back.status());
        assertEquals(Optional.of(first), back.request());
        assertEquals(Optional.empty(), back.answer());
        assertEquals(List.of(), handler.calls);
        assertEquals(List.of(first), service.open(bob));

        assertEquals(AnswerStatus.DONE, service.accept(first.id(), bob).status());
        assertEquals(List.of(first), handler.accepted);
    }

    @Test
    void autoMatchAcceptsEqualTermsAndPhrase() {
        ChatRequest first = service.send(AUTO, alice, bob, TERMS, PHRASE).request().orElseThrow();
        SendResult back = service.send(AUTO, bob, alice, TERMS, PHRASE);

        assertEquals(SendStatus.MATCHED, back.status());
        assertEquals(Optional.of(first), back.request());
        assertEquals(AnswerStatus.DONE, back.answer().orElseThrow().status());
        assertEquals(List.of(first), handler.accepted);
        assertEquals(List.of(), service.open(alice));
    }

    @Test
    void autoMatchNeedsBothTermsAndPhrase() {
        ChatRequest first = service.send(AUTO, alice, bob, TERMS, PHRASE).request().orElseThrow();
        assertEquals(SendStatus.REVERSE_OPEN, service.send(AUTO, bob, alice, "stake=5", PHRASE).status());
        assertEquals(SendStatus.REVERSE_OPEN, service.send(AUTO, bob, alice, TERMS, "wants 5.").status());
        assertEquals(List.of(), handler.calls);
        assertEquals(List.of(first), service.open(alice));
    }

    @Test
    void aRefusedMatchStaysOpen() {
        ChatRequest first = service.send(AUTO, alice, bob, TERMS, PHRASE).request().orElseThrow();
        handler.refusal = request -> Optional.of("Too far away.");
        SendResult back = service.send(AUTO, bob, alice, TERMS, PHRASE);

        assertEquals(SendStatus.MATCHED, back.status());
        assertEquals(new AnswerResult(AnswerStatus.REFUSED, Optional.of(first), "Too far away."), back.answer().orElseThrow());
        assertEquals(List.of(first), service.open(alice));
        assertEquals(List.of(), handler.accepted);
    }

    @Test
    void aMatchWhoseHandlerThrowsFailsAndStaysClosed() {
        service.send(AUTO, alice, bob, TERMS, PHRASE);
        handler.onAccept = request -> {
            throw new IllegalStateException("test");
        };
        SendResult back = service.send(AUTO, bob, alice, TERMS, PHRASE);
        assertEquals(SendStatus.MATCHED, back.status());
        assertEquals(AnswerStatus.FAILED, back.answer().orElseThrow().status());
        assertEquals(List.of(), service.open(alice));
    }

    @Test
    void doubleAcceptRunsOnceAndSetsNoCooldown() {
        ChatRequest request = sent(alice, bob);
        AnswerResult done = service.accept(request.id(), bob);
        assertEquals(AnswerStatus.DONE, done.status());
        assertEquals(Optional.of(request), done.request());
        assertEquals(AnswerStatus.GONE, service.accept(request.id(), bob).status());
        assertEquals(List.of("accept"), handler.calls);
        assertEquals(SendStatus.SENT, send(alice, bob).status());
    }

    @Test
    void onlyTheTargetAnswers() {
        ChatRequest request = sent(alice, bob);
        for (UUID actor : List.of(alice, carol)) {
            assertEquals(AnswerStatus.NOT_YOURS, service.accept(request.id(), actor).status());
            assertEquals(AnswerStatus.NOT_YOURS, service.decline(request.id(), actor).status());
        }
        assertEquals(AnswerStatus.GONE, service.accept(UUID.randomUUID(), bob).status());
        assertEquals(List.of(request), service.open(bob));
        assertEquals(List.of(), handler.calls);
    }

    @Test
    void acceptIsRefusedWhileOfflineOrDisabledAndTheRequestStaysOpen() {
        ChatRequest request = sent(alice, bob);
        online.remove(alice);
        assertEquals(AnswerStatus.REFUSED, service.accept(request.id(), bob).status());
        online.add(alice);
        enabled(false);
        assertEquals(AnswerStatus.REFUSED, service.accept(request.id(), bob).status());
        assertEquals(0, handler.refusalChecks);
        enabled(true);
        assertEquals(AnswerStatus.DONE, service.accept(request.id(), bob).status());
    }

    @Test
    void declineStartsACooldownForThatDirectionThatSurvivesARelog() {
        ChatRequest request = sent(alice, bob);
        AnswerResult declined = service.decline(request.id(), bob);
        assertEquals(AnswerStatus.DONE, declined.status());
        assertEquals(Optional.of(request), declined.request());
        assertEquals(List.of("DECLINED"), handler.calls);

        service.disconnected(alice);
        now += COOLDOWN - 1;
        service.tick();
        SendResult early = send(alice, bob);
        assertEquals(SendStatus.COOLDOWN, early.status());
        assertEquals(Duration.ofMillis(1), early.retryAfter());
        assertEquals(SendStatus.SENT, send(alice, carol).status());
        assertEquals(SendStatus.SENT, service.send(AUTO, alice, bob, TERMS, PHRASE).status());

        now++;
        assertEquals(SendStatus.SENT, send(alice, bob).status());
    }

    @Test
    void theDecliningPlayerCanInviteBackAtOnce() {
        service.decline(sent(alice, bob).id(), bob);
        assertEquals(SendStatus.SENT, send(bob, alice).status());
    }

    @Test
    void withdrawExpiryAndDisconnectStartTheCooldownToo() {
        sent(alice, bob);
        service.withdraw(TYPE, alice);
        assertEquals(SendStatus.COOLDOWN, send(alice, bob).status());

        sent(alice, carol);
        service.disconnected(carol);
        assertEquals(SendStatus.COOLDOWN, send(alice, carol).status());

        sent(alice, dave);
        now += EXPIRY;
        SendResult expired = send(alice, dave);
        assertEquals(SendStatus.COOLDOWN, expired.status());
        assertEquals(Duration.ofMillis(COOLDOWN), expired.retryAfter());
        assertEquals(List.of("WITHDRAWN", "DISCONNECTED", "EXPIRED"), handler.calls);
    }

    @Test
    void aLateNoticedExpiryCountsItsCooldownFromTheExpiry() {
        sent(alice, bob);
        now += EXPIRY + COOLDOWN;
        assertEquals(SendStatus.SENT, send(alice, bob).status());
        assertEquals(List.of("EXPIRED"), handler.calls);
    }

    @Test
    void withdrawEndsOnlyThatTypeOfThatSender() {
        ChatRequest mine = sent(alice, bob);
        ChatRequest otherType = service.send(AUTO, alice, bob, TERMS, PHRASE).request().orElseThrow();
        ChatRequest received = sent(carol, alice);
        service.withdraw(TYPE, alice);
        assertEquals(List.of(mine), handler.ended);
        assertEquals(List.of(otherType, received), service.open(alice));
    }

    @Test
    void disconnectEndsSentAndReceivedRequests() {
        ChatRequest out = sent(alice, bob);
        ChatRequest in = sent(carol, alice);
        ChatRequest other = sent(carol, bob);
        service.disconnected(alice);
        assertEquals(List.of(out, in), handler.ended);
        assertEquals(List.of(other), service.open(carol));
    }

    @Test
    void acceptWorksOneMillisecondBeforeExpiryWithoutATick() {
        ChatRequest request = sent(alice, bob);
        now = request.expiresAtMillis() - 1;
        assertEquals(AnswerStatus.DONE, service.accept(request.id(), bob).status());
    }

    @Test
    void acceptAtExpiryIsGoneAndEndsOnceWithoutATick() {
        ChatRequest request = sent(alice, bob);
        now = request.expiresAtMillis();
        assertEquals(AnswerStatus.GONE, service.accept(request.id(), bob).status());
        assertEquals(AnswerStatus.GONE, service.accept(request.id(), bob).status());
        service.tick();
        assertEquals(List.of("EXPIRED"), handler.calls);
    }

    @Test
    void findOpenDeclineAndWithdrawUseTheClockToo() {
        List<Consumer<ChatRequest>> lookups = List.of(
                request -> assertEquals(Optional.empty(), service.find(TYPE, alice, bob)),
                request -> assertEquals(List.of(), service.open(bob)),
                request -> assertEquals(AnswerStatus.GONE, service.decline(request.id(), bob).status()),
                request -> service.withdraw(TYPE, alice),
                request -> service.disconnected(alice));
        for (Consumer<ChatRequest> lookup : lookups) {
            handler.calls.clear();
            ChatRequest request = sent(alice, bob);
            now = request.expiresAtMillis();
            lookup.accept(request);
            assertEquals(List.of("EXPIRED"), handler.calls);
            now += COOLDOWN;
        }
    }

    @Test
    void anExpiryDuringTheRefusalCheckIsGone() {
        ChatRequest request = sent(alice, bob);
        handler.refusal = checked -> {
            now = checked.expiresAtMillis();
            return Optional.empty();
        };
        assertEquals(AnswerStatus.GONE, service.accept(request.id(), bob).status());
        assertEquals(List.of("EXPIRED"), handler.calls);
    }

    @Test
    void aThrowingRefusalKeepsTheRequestOpen() {
        ChatRequest request = sent(alice, bob);
        handler.refusal = checked -> {
            throw new IllegalStateException("secret detail");
        };
        AnswerResult refused = service.accept(request.id(), bob);
        assertEquals(AnswerStatus.REFUSED, refused.status());
        assertFalse(refused.message().isBlank());
        assertFalse(refused.message().contains("secret"));

        handler.refusal = checked -> Optional.empty();
        assertEquals(AnswerStatus.DONE, service.accept(request.id(), bob).status());
    }

    @Test
    void aRefusalThatWithdrawsItsOwnRequestIsGone() {
        ChatRequest request = sent(alice, bob);
        handler.refusal = checked -> {
            service.withdraw(TYPE, alice);
            return Optional.of("Not now.");
        };
        assertEquals(AnswerStatus.GONE, service.accept(request.id(), bob).status());
        assertEquals(List.of("WITHDRAWN"), handler.calls);
    }

    @Test
    void aRefusalThatStopsTheServiceIsGone() {
        ChatRequest request = sent(alice, bob);
        handler.refusal = checked -> {
            service.stop();
            return Optional.empty();
        };
        assertEquals(AnswerStatus.GONE, service.accept(request.id(), bob).status());
        assertEquals(List.of("STOPPED"), handler.calls);
    }

    @Test
    void aRefusalThatAcceptsOrSendsDoesNotLoop() {
        ChatRequest request = service.send(AUTO, alice, bob, TERMS, PHRASE).request().orElseThrow();
        List<AnswerStatus> nested = new ArrayList<>();
        handler.refusal = checked -> {
            nested.add(service.accept(checked.id(), bob).status());
            nested.add(service.send(AUTO, bob, alice, TERMS, PHRASE).answer().orElseThrow().status());
            return Optional.empty();
        };
        assertEquals(AnswerStatus.DONE, service.accept(request.id(), bob).status());
        assertEquals(List.of(AnswerStatus.REFUSED, AnswerStatus.REFUSED), nested);
        assertEquals(List.of("accept"), handler.calls);
    }

    @Test
    void aThrowingAcceptFailsAndTheRequestStaysClosed() {
        ChatRequest request = sent(alice, bob);
        handler.onAccept = accepted -> {
            throw new IllegalStateException("test");
        };
        AnswerResult failed = service.accept(request.id(), bob);
        assertEquals(AnswerStatus.FAILED, failed.status());
        assertEquals(Optional.of(request), failed.request());
        assertEquals(AnswerStatus.GONE, service.accept(request.id(), bob).status());
        assertEquals(List.of("accept"), handler.calls);
    }

    @Test
    void acceptMayReenterTheService() {
        ChatRequest request = sent(alice, bob);
        List<Object> nested = new ArrayList<>();
        handler.onAccept = accepted -> {
            nested.add(service.accept(accepted.id(), bob).status());
            nested.add(send(alice, bob).status());
            service.withdraw(TYPE, alice);
            service.stop();
            nested.add(send(alice, carol).status());
        };
        assertEquals(AnswerStatus.DONE, service.accept(request.id(), bob).status());
        assertEquals(List.of(AnswerStatus.GONE, SendStatus.SENT, SendStatus.DISABLED), nested);
        assertEquals(List.of("accept", "WITHDRAWN"), handler.calls);
    }

    @Test
    void aHandlerThatFailsLaterDoesNotReopenTheRequest() {
        ChatRequest request = sent(alice, bob);
        List<Runnable> later = new ArrayList<>();
        handler.onAccept = accepted -> later.add(() -> {
            throw new IllegalStateException("queue is full");
        });
        assertEquals(AnswerStatus.DONE, service.accept(request.id(), bob).status());
        assertThrows(IllegalStateException.class, later.get(0)::run);
        service.tick();
        assertEquals(List.of(), service.open(alice));
        assertEquals(AnswerStatus.GONE, service.accept(request.id(), bob).status());
        assertEquals(List.of("accept"), handler.calls);
    }

    @ParameterizedTest
    @EnumSource(EndReason.class)
    void aThrowingEndCallbackDoesNotStopTheOthers(EndReason reason) {
        ChatRequest first = sent(alice, bob);
        ChatRequest second = sent(alice, carol);
        ChatRequest third = sent(alice, dave);
        handler.onEnd = (request, why) -> {
            if (request.equals(first)) {
                throw new IllegalStateException("test");
            }
        };
        assertDoesNotThrow(() -> {
            switch (reason) {
                case DECLINED -> {
                    assertEquals(AnswerStatus.DONE, service.decline(first.id(), bob).status());
                    service.decline(second.id(), carol);
                    service.decline(third.id(), dave);
                }
                case EXPIRED -> {
                    now += EXPIRY;
                    service.tick();
                }
                case WITHDRAWN -> service.withdraw(TYPE, alice);
                case DISCONNECTED -> service.disconnected(alice);
                case STOPPED -> service.stop();
            }
        });
        assertEquals(List.of(first, second, third), handler.ended);
        assertEquals(List.of(reason.name(), reason.name(), reason.name()), handler.calls);
        assertEquals(List.of(), service.open(alice));
    }

    @Test
    void endCallbacksMayReenterAndEachRequestEndsOnce() {
        ChatRequest first = sent(alice, bob);
        ChatRequest second = sent(alice, carol);
        ChatRequest third = sent(alice, dave);
        List<Object> nested = new ArrayList<>();
        handler.onEnd = (request, why) -> {
            if (request.equals(first)) {
                nested.add(service.accept(first.id(), bob).status());
                nested.add(send(alice, bob).status());
                service.withdraw(TYPE, alice);
                service.tick();
            }
        };
        now += EXPIRY;
        service.tick();
        assertEquals(List.of(AnswerStatus.GONE, SendStatus.COOLDOWN), nested);
        assertEquals(3, handler.ended.size());
        assertEquals(Set.of(first, second, third), new HashSet<>(handler.ended));
        assertEquals(List.of("EXPIRED", "EXPIRED", "EXPIRED"), handler.calls);
    }

    @Test
    void aRequestSentFromAnEndCallbackSurvivesTheWalk() {
        sent(alice, bob);
        handler.onEnd = (request, why) -> sent(alice, carol);
        service.withdraw(TYPE, alice);
        assertEquals(List.of("WITHDRAWN"), handler.calls);
        assertTrue(service.find(TYPE, alice, carol).isPresent());
    }

    @Test
    void stopEndsEverythingAndStartsNothing() {
        ChatRequest first = sent(alice, bob);
        ChatRequest second = sent(carol, dave);
        List<Object> nested = new ArrayList<>();
        handler.onEnd = (request, why) -> {
            if (request.equals(first)) {
                nested.add(service.accept(second.id(), dave).status());
                nested.add(send(alice, erin).status());
                service.stop();
            }
        };
        service.stop();
        service.stop();
        assertEquals(List.of(AnswerStatus.GONE, SendStatus.DISABLED), nested);
        assertEquals(List.of("STOPPED", "STOPPED"), handler.calls);
        assertEquals(List.of(first, second), handler.ended);
        assertEquals(SendStatus.DISABLED, send(alice, bob).status());
    }

    @Test
    void registerRefusesADuplicateId() {
        assertThrows(IllegalArgumentException.class, () -> register(TYPE, "other.kind"));
    }

    @Test
    void typesMayShareANoticeKind() {
        assertDoesNotThrow(() -> register("race", KIND));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "4connect", "_race", "Race", "tic-tac", "a.b", "abcdefghijklmnopqrstuvwxyzabcdefg"})
    void registerRefusesABadId(String id) {
        assertThrows(IllegalArgumentException.class, () -> register(id, KIND));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "trade", "connect4.request", "Trade.request", "trade.", ".request", "a.b.c",
            "abcdefghijklmnopqrstuvwxyz.abcdef"})
    void registerRefusesAKindBetterUiCannotStore(String kind) {
        assertThrows(IllegalArgumentException.class, () -> register("race", kind));
    }

    @Test
    void registerAcceptsTheLongestIdAndKind() {
        assertDoesNotThrow(() -> register("a".repeat(32), "abcdefghijklmnopqrstuvwxyz.abcde"));
    }

    private void register(String id, String kind) {
        service.register(new RequestType(id, kind, () -> limits), handler);
    }

    private void enabled(boolean enabled) {
        limits = new RequestLimits(enabled, limits.expiry(), limits.cooldown());
    }

    private SendResult send(UUID sender, UUID target) {
        return service.send(TYPE, sender, target, TERMS, PHRASE);
    }

    private ChatRequest sent(UUID sender, UUID target) {
        SendResult result = send(sender, target);
        assertEquals(SendStatus.SENT, result.status());
        return result.request().orElseThrow();
    }

    private static final class Handler implements RequestHandler {
        private final List<String> calls = new ArrayList<>();
        private final List<ChatRequest> accepted = new ArrayList<>();
        private final List<ChatRequest> ended = new ArrayList<>();
        private int refusalChecks;
        private Function<ChatRequest, Optional<String>> refusal = request -> Optional.empty();
        private Consumer<ChatRequest> onAccept = request -> { };
        private BiConsumer<ChatRequest, EndReason> onEnd = (request, reason) -> { };

        @Override
        public void onAccept(ChatRequest request) {
            calls.add("accept");
            accepted.add(request);
            onAccept.accept(request);
        }

        @Override
        public Optional<String> refusal(ChatRequest request) {
            refusalChecks++;
            return refusal.apply(request);
        }

        @Override
        public void onEnd(ChatRequest request, EndReason reason) {
            calls.add(reason.name());
            ended.add(request);
            onEnd.accept(request, reason);
        }
    }
}

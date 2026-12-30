package com.simpleeconomy.command;

import com.google.gson.JsonObject;
import com.simpleeconomy.request.AnswerResult;
import com.simpleeconomy.request.AnswerStatus;
import com.simpleeconomy.request.ChatRequest;
import com.simpleeconomy.request.ChatRequestService;
import com.simpleeconomy.request.EndReason;
import com.simpleeconomy.request.RequestHandler;
import com.simpleeconomy.request.RequestType;
import com.simpleeconomy.request.SendResult;
import com.simpleeconomy.storage.StorageException;
import com.simpleeconomy.ui.Feedback;
import com.simpleeconomy.ui.RequestConfirmScreen;
import com.simpleeconomy.ui.TradeSessions;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.stream.Collectors;

/** Requests between two players and every chat line about them; server thread only. */
public final class ChatRequests {

    private final EconomyRuntime runtime;
    private final RequestMutes mutes;
    private final ChatRequestService service;
    private final Map<String, RequestType> types = new LinkedHashMap<>();

    ChatRequests(EconomyRuntime runtime) throws StorageException {
        this.runtime = runtime;
        mutes = new RequestMutes(runtime);
        service = new ChatRequestService(ChatRequests::monotonicMillis, id -> player(id).isPresent(), mutes::wants);
    }

    /** The sender hears about decline, expiry and a target who left from here, so handlers do not repeat that. */
    public void register(RequestType type, RequestHandler handler) {
        service.register(type, new Announced(handler));
        types.put(type.id(), type);
    }

    /** What the sender reads instead of the general lines. */
    record SenderLines(Component sent, Function<ChatRequest, Component> alreadyOpen) {
    }

    /** Sends the request and tells both players what happened. */
    public SendResult send(String type, ServerPlayer sender, ServerPlayer target, String terms, String phrase) {
        String name = target.getScoreboardName();
        return send(type, sender, target, terms, phrase, new SenderLines(
                Component.literal("Request sent to " + name + "."),
                open -> Component.literal("You already sent " + name + " a request. Wait for an answer.")));
    }

    SendResult send(String type, ServerPlayer sender, ServerPlayer target, String terms, String phrase,
            SenderLines lines) {
        SendResult result = service.send(type, sender.getUUID(), target.getUUID(), terms, phrase);
        switch (result.status()) {
            case SENT -> {
                ChatRequest request = result.request().orElseThrow();
                Feedback.info(target, line(request));
                JsonObject card = answerable(invitation(sender, cardText(type, sender.getScoreboardName(), phrase)),
                        request);
                NoticePreferences.show(target, types.get(type).noticeKind(), details(card, request,
                        runtime.clock().millis(), monotonicMillis(), runtime.economy()::format));
                Feedback.success(sender, lines.sent());
            }
            case MATCHED -> answered(sender, result.answer().orElseThrow());
            case REVERSE_OPEN -> Feedback.info(sender, line(result.request().orElseThrow()));
            case ALREADY_OPEN -> Feedback.error(sender, lines.alreadyOpen().apply(result.request().orElseThrow()));
            case DISABLED, SELF, OFFLINE, NOT_TAKING, COOLDOWN, TOO_MANY ->
                    error(sender, refusal(result, target.getScoreboardName()));
        }
        return result;
    }

    /** A trade is named shortly on the narrow card; the chat line keeps the whole phrase. */
    static String cardText(String type, String sender, String phrase) {
        return sender + " " + (type.equals(TradeSessions.REQUEST_TYPE) ? "wants to trade" : phrase.replaceFirst("\\.$", ""));
    }

    /** The notice beside a chat line that holds the buttons. */
    static JsonObject invitation(ServerPlayer sender, String text) {
        JsonObject card = NoticeLines.card(text);
        card.addProperty("head", sender.getUUID().toString());
        card.addProperty("hint", "Open the chat to accept");
        return card;
    }

    /** Lets the client answer this request from the notice itself. */
    static JsonObject answerable(JsonObject card, ChatRequest request) {
        card.addProperty("requestId", request.id().toString());
        return card;
    }

    /** Only for a request that was just made, so it counts as created when its card is sent. */
    static JsonObject details(JsonObject card, ChatRequest request, long sentAt, long monotonicNow,
            LongFunction<String> money) {
        if (request.type().equals(GameInvites.TYPE)) {
            game(card, "Connect four", GameInvites.stake(request), money);
        }
        return timed(card, sentAt, sentAt, sentAt + request.expiresAtMillis() - monotonicNow);
    }

    static JsonObject game(JsonObject card, String game, long stake, LongFunction<String> money) {
        card.addProperty("game", game);
        card.addProperty("stake", stake == 0 ? "Free" : money.apply(stake));
        return card;
    }

    /** All in server Unix milliseconds; the client counts down from the distance between them. */
    static JsonObject timed(JsonObject card, long createdAt, long sentAt, long expiresAt) {
        card.addProperty("createdAt", createdAt);
        card.addProperty("sentAt", sentAt);
        card.addProperty("expiresAt", expiresAt);
        return card;
    }

    /** Why nothing was sent, when no other request is in the way. */
    static String refusal(SendResult result, String target) {
        return switch (result.status()) {
            case DISABLED -> "These requests are turned off.";
            case SELF -> "You cannot send yourself a request.";
            case OFFLINE -> target + " is not online.";
            case NOT_TAKING -> target + " is not taking requests right now.";
            case COOLDOWN -> "Wait " + seconds(result.retryAfter()) + " before you ask " + target + " again.";
            case TOO_MANY -> "You have too many open requests. Wait for an answer first.";
            case SENT, MATCHED, REVERSE_OPEN, ALREADY_OPEN ->
                    throw new IllegalArgumentException("Not refused: " + result.status());
        };
    }

    public AnswerResult accept(UUID requestId, ServerPlayer actor) {
        AnswerResult result = service.accept(requestId, actor.getUUID());
        answered(actor, result);
        return result;
    }

    enum Review { GONE, ACCEPT, CONFIRM }

    /** The accept key: it accepts what is free, and only opens the confirm for everything else. */
    void review(UUID requestId, ServerPlayer actor) {
        List<ChatRequest> open = service.open(actor.getUUID());
        switch (reviewOf(open, requestId, actor.getUUID())) {
            case GONE -> error(actor, "That request is no longer open.");
            case ACCEPT -> accept(requestId, actor);
            case CONFIRM -> {
                ChatRequest request = pending(open, requestId, actor.getUUID()).orElseThrow();
                RequestConfirmScreen.open(actor, request, CommandSupport.nameOf(runtime, request.sender()),
                        runtime.economy().format(runtime.economy().getBalance(actor.getUUID())),
                        () -> accept(requestId, actor));
            }
        }
    }

    static Review reviewOf(List<ChatRequest> open, UUID requestId, UUID actor) {
        return pending(open, requestId, actor)
                .map(request -> costsNothing(request) ? Review.ACCEPT : Review.CONFIRM).orElse(Review.GONE);
    }

    private static Optional<ChatRequest> pending(List<ChatRequest> open, UUID requestId, UUID actor) {
        return open.stream().filter(request -> request.id().equals(requestId) && request.target().equals(actor)).findFirst();
    }

    // Anything not known to be free asks first; a trade only opens its window, which has its own confirm.
    private static boolean costsNothing(ChatRequest request) {
        return request.type().equals(TradeSessions.REQUEST_TYPE)
                || request.type().equals(GameInvites.TYPE) && request.terms().equals("stake=0");
    }

    public AnswerResult decline(UUID requestId, ServerPlayer actor) {
        AnswerResult result = service.decline(requestId, actor.getUUID());
        if (result.status() == AnswerStatus.DONE) {
            actor.sendSystemMessage(declinedLine(result.request().orElseThrow().type()));
        } else {
            answered(actor, result);
        }
        return result;
    }

    public Optional<ChatRequest> find(String type, UUID sender, UUID target) {
        return service.find(type, sender, target);
    }

    public List<ChatRequest> open(UUID player) {
        return service.open(player);
    }

    public void withdraw(String type, UUID sender) {
        service.withdraw(type, sender);
    }

    /** The notice kinds of all registered types; types may share one. */
    Set<String> noticeKinds() {
        return types.values().stream().map(RequestType::noticeKind).collect(Collectors.toUnmodifiableSet());
    }

    Set<String> typeIds() {
        return Set.copyOf(types.keySet());
    }

    /** False if there is no such type. */
    boolean take(ServerPlayer player, String typeId, boolean on) {
        RequestType type = types.get(typeId);
        if (type == null) {
            return false;
        }
        mutes.set(player, type.noticeKind(), on);
        return true;
    }

    RequestMutes mutes() {
        return mutes;
    }

    void tick() {
        service.tick();
    }

    void disconnected(UUID player) {
        service.disconnected(player);
    }

    void stop() {
        service.stop();
    }

    private static long monotonicMillis() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }

    static Component requestLine(String senderName, ChatRequest request) {
        return Component.literal(senderName + " " + request.phrase() + " ")
                .append(Feedback.button("[Accept]", "/requests accept " + request.id(), "Accept this request",
                        ChatFormatting.GREEN))
                .append(" ")
                .append(Feedback.button("[Decline]", "/requests decline " + request.id(), "Decline this request",
                        ChatFormatting.RED));
    }

    static Component declinedLine(String typeId) {
        return Component.literal("Declined. ").withStyle(ChatFormatting.GRAY)
                .append(Feedback.button("[Stop these requests]", "/requests mute " + typeId,
                        "Turn off all requests of this kind", ChatFormatting.YELLOW));
    }

    /** Whole seconds, rounded up, so that a wait never reads as zero. */
    static String seconds(Duration left) {
        long whole = Math.max(1, (left.toMillis() + 999) / 1000);
        return whole == 1 ? "1 second" : whole + " seconds";
    }

    private Component line(ChatRequest request) {
        return requestLine(CommandSupport.nameOf(runtime, request.sender()), request);
    }

    private void answered(ServerPlayer actor, AnswerResult result) {
        switch (result.status()) {
            case DONE -> {
                // The handler shows what it started.
            }
            case GONE -> error(actor, "That request is no longer open.");
            case NOT_YOURS -> error(actor, "That request is not for you.");
            case REFUSED -> error(actor, result.message());
            case FAILED -> result.request().ifPresent(request -> {
                tell(request.sender(), "That request could not be started.");
                tell(request.target(), "That request could not be started.");
            });
        }
    }

    private void tell(UUID id, String message) {
        player(id).ifPresent(player -> error(player, message));
    }

    private Optional<ServerPlayer> player(UUID id) {
        return Optional.ofNullable(runtime.server().getPlayerList().getPlayer(id));
    }

    private static void error(ServerPlayer player, String message) {
        Feedback.error(player, Component.literal(message));
    }

    private final class Announced implements RequestHandler {

        private final RequestHandler handler;

        private Announced(RequestHandler handler) {
            this.handler = handler;
        }

        @Override
        public void onAccept(ChatRequest request) {
            handler.onAccept(request);
        }

        @Override
        public Optional<String> refusal(ChatRequest request) {
            return handler.refusal(request);
        }

        @Override
        public void onEnd(ChatRequest request, EndReason reason) {
            String target = CommandSupport.nameOf(runtime, request.target());
            switch (reason) {
                case DECLINED -> tell(request.sender(), target + " declined your request.");
                case EXPIRED -> tell(request.sender(), target + " did not answer your request.");
                case DISCONNECTED -> tell(request.sender(), target + " left. Your request is gone.");
                case WITHDRAWN, STOPPED -> {
                    // Nobody is waiting for an answer.
                }
            }
            handler.onEnd(request, reason);
        }
    }
}

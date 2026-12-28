package com.simpleeconomy.request;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Open requests between two players, in memory only. Server thread only; handlers may call every method. */
public final class ChatRequestService {

    private static final Logger LOG = LoggerFactory.getLogger(ChatRequestService.class);
    private static final Pattern TYPE_ID = Pattern.compile("[a-z][a-z0-9_]{0,31}");
    private static final Pattern NOTICE_KIND = Pattern.compile("[a-z_]+\\.[a-z_]+");
    private static final int MAX_NOTICE_KIND = 32;
    private static final int MAX_TERMS = 1_024;
    private static final int MAX_PHRASE = 200;
    private static final int MAX_OPEN_PER_SENDER = 3;

    private final LongSupplier monotonicMillis;
    private final Predicate<UUID> online;
    private final BiPredicate<UUID, String> wants;
    private final Map<String, Registration> types = new HashMap<>();
    private final Map<UUID, Entry> open = new LinkedHashMap<>();
    private final Map<CooldownKey, Long> cooldowns = new HashMap<>();
    private final Set<UUID> askingRefusal = new HashSet<>();
    private boolean stopped;

    private record Registration(RequestType type, RequestHandler handler) {}

    private record Entry(ChatRequest request, Registration registration, long cooldownMillis) {}

    private record CooldownKey(String type, UUID sender, UUID target) {}

    /** wants: whether this player takes requests of this notice kind. */
    public ChatRequestService(LongSupplier monotonicMillis, Predicate<UUID> online, BiPredicate<UUID, String> wants) {
        this.monotonicMillis = Objects.requireNonNull(monotonicMillis, "monotonicMillis");
        this.online = Objects.requireNonNull(online, "online");
        this.wants = Objects.requireNonNull(wants, "wants");
    }

    public void register(RequestType type, RequestHandler handler) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(handler, "handler");
        if (!TYPE_ID.matcher(type.id()).matches()) {
            throw new IllegalArgumentException("Invalid request type id: " + type.id());
        }
        // Better-UI cannot store a switch for any other kind.
        if (type.noticeKind().length() > MAX_NOTICE_KIND || !NOTICE_KIND.matcher(type.noticeKind()).matches()) {
            throw new IllegalArgumentException("Invalid notice kind: " + type.noticeKind());
        }
        if (types.putIfAbsent(type.id(), new Registration(type, handler)) != null) {
            throw new IllegalArgumentException("Request type is already registered: " + type.id());
        }
    }

    /** Throws IllegalArgumentException for an unknown type, or for terms or a phrase outside the limits. */
    public SendResult send(String type, UUID sender, UUID target, String terms, String phrase) {
        Objects.requireNonNull(sender, "sender");
        Objects.requireNonNull(target, "target");
        Registration registration = types.get(Objects.requireNonNull(type, "type"));
        if (registration == null) {
            throw new IllegalArgumentException("Unknown request type: " + type);
        }
        checkTerms(terms);
        checkPhrase(phrase);

        long now = expireDue();
        RequestLimits limits = registration.type().limits().get();
        if (stopped || !limits.enabled()) {
            return result(SendStatus.DISABLED);
        }
        if (sender.equals(target)) {
            return result(SendStatus.SELF);
        }
        if (!online.test(sender) || !online.test(target)) {
            return result(SendStatus.OFFLINE);
        }
        Optional<ChatRequest> same = lookup(type, sender, target);
        if (same.isPresent()) {
            return result(SendStatus.ALREADY_OPEN, same);
        }
        Optional<ChatRequest> reverse = lookup(type, target, sender);
        if (reverse.isPresent()) {
            ChatRequest other = reverse.get();
            if (registration.type().autoMatch() && other.terms().equals(terms) && other.phrase().equals(phrase)) {
                AnswerResult answer = accept(other.id(), sender);
                return new SendResult(SendStatus.MATCHED, reverse, Duration.ZERO, Optional.of(answer));
            }
            return result(SendStatus.REVERSE_OPEN, reverse);
        }
        if (!wants.test(target, registration.type().noticeKind())) {
            return result(SendStatus.NOT_TAKING);
        }
        Long cooldownEnd = cooldowns.get(new CooldownKey(type, sender, target));
        if (cooldownEnd != null && cooldownEnd > now) {
            return new SendResult(SendStatus.COOLDOWN, Optional.empty(), Duration.ofMillis(cooldownEnd - now), Optional.empty());
        }
        if (open.values().stream().filter(entry -> entry.request().sender().equals(sender)).count() >= MAX_OPEN_PER_SENDER) {
            return result(SendStatus.TOO_MANY);
        }
        ChatRequest request = new ChatRequest(UUID.randomUUID(), type, sender, target, terms, phrase,
                now + limits.expiry().toMillis());
        open.put(request.id(), new Entry(request, registration, limits.cooldown().toMillis()));
        return result(SendStatus.SENT, Optional.of(request));
    }

    public AnswerResult accept(UUID requestId, UUID actor) {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(actor, "actor");
        expireDue();
        Entry entry = open.get(requestId);
        // While stopping, a callback must not start something new from a request that is about to end.
        if (entry == null || stopped) {
            return gone();
        }
        ChatRequest request = entry.request();
        if (!request.target().equals(actor)) {
            return notYours();
        }
        if (!online.test(request.sender()) || !online.test(request.target())) {
            return refused(request, "That player is not online.");
        }
        if (!entry.registration().type().limits().get().enabled()) {
            return refused(request, "This is turned off right now.");
        }
        if (!askingRefusal.add(requestId)) {
            return refused(request, "This request is already being answered.");
        }
        RequestHandler handler = entry.registration().handler();
        Optional<String> refusal;
        try {
            refusal = Objects.requireNonNull(handler.refusal(request), "refusal");
        } catch (Exception | LinkageError e) {
            LOG.error("Refusal check of {} request {} failed", request.type(), requestId, e);
            refusal = Optional.of("This cannot start right now. Please try again.");
        } finally {
            askingRefusal.remove(requestId);
        }
        expireDue();
        if (open.get(requestId) != entry || stopped) {
            return gone();
        }
        if (refusal.isPresent()) {
            return refused(request, refusal.get());
        }
        open.remove(requestId);
        try {
            handler.onAccept(request);
        } catch (Exception | LinkageError e) {
            LOG.error("Starting {} request {} failed", request.type(), requestId, e);
            return new AnswerResult(AnswerStatus.FAILED, Optional.of(request),
                    "Something went wrong. Please send a new request.");
        }
        return new AnswerResult(AnswerStatus.DONE, Optional.of(request), "");
    }

    public AnswerResult decline(UUID requestId, UUID actor) {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(actor, "actor");
        long now = expireDue();
        Entry entry = open.get(requestId);
        if (entry == null) {
            return gone();
        }
        if (!entry.request().target().equals(actor)) {
            return notYours();
        }
        end(entry, EndReason.DECLINED, now);
        return new AnswerResult(AnswerStatus.DONE, Optional.of(entry.request()), "");
    }

    public Optional<ChatRequest> find(String type, UUID sender, UUID target) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(sender, "sender");
        Objects.requireNonNull(target, "target");
        expireDue();
        return lookup(type, sender, target);
    }

    /** Requests this player sent or received, oldest first. */
    public List<ChatRequest> open(UUID player) {
        Objects.requireNonNull(player, "player");
        expireDue();
        return open.values().stream().map(Entry::request).filter(request -> involves(request, player)).toList();
    }

    public void withdraw(String type, UUID sender) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(sender, "sender");
        endAll(request -> request.type().equals(type) && request.sender().equals(sender), EndReason.WITHDRAWN);
    }

    public void disconnected(UUID player) {
        Objects.requireNonNull(player, "player");
        endAll(request -> involves(request, player), EndReason.DISCONNECTED);
    }

    public void tick() {
        long now = expireDue();
        cooldowns.values().removeIf(cooldownEnd -> cooldownEnd <= now);
    }

    public void stop() {
        stopped = true;
        endAll(request -> true, EndReason.STOPPED);
    }

    private long expireDue() {
        long now = monotonicMillis.getAsLong();
        for (Entry entry : List.copyOf(open.values())) {
            long expiresAt = entry.request().expiresAtMillis();
            if (expiresAt <= now) {
                end(entry, EndReason.EXPIRED, expiresAt);
            }
        }
        return now;
    }

    private void endAll(Predicate<ChatRequest> matching, EndReason reason) {
        long now = expireDue();
        for (Entry entry : List.copyOf(open.values())) {
            if (matching.test(entry.request())) {
                end(entry, reason, now);
            }
        }
    }

    /** Does nothing when a callback already ended this request. */
    private void end(Entry entry, EndReason reason, long endedAt) {
        ChatRequest request = entry.request();
        if (!open.remove(request.id(), entry)) {
            return;
        }
        cooldowns.put(new CooldownKey(request.type(), request.sender(), request.target()), endedAt + entry.cooldownMillis());
        try {
            entry.registration().handler().onEnd(request, reason);
        } catch (Exception | LinkageError e) {
            LOG.error("End callback of {} request {} failed ({})", request.type(), request.id(), reason, e);
        }
    }

    private Optional<ChatRequest> lookup(String type, UUID sender, UUID target) {
        return open.values().stream().map(Entry::request)
                .filter(request -> request.type().equals(type) && request.sender().equals(sender)
                        && request.target().equals(target))
                .findFirst();
    }

    private static boolean involves(ChatRequest request, UUID player) {
        return request.sender().equals(player) || request.target().equals(player);
    }

    private static void checkTerms(String terms) {
        if (Objects.requireNonNull(terms, "terms").length() > MAX_TERMS) {
            throw new IllegalArgumentException("Terms are longer than " + MAX_TERMS + " characters");
        }
    }

    private static void checkPhrase(String phrase) {
        if (Objects.requireNonNull(phrase, "phrase").isBlank() || phrase.length() > MAX_PHRASE) {
            throw new IllegalArgumentException("A phrase needs 1 to " + MAX_PHRASE + " characters");
        }
        if (phrase.chars().anyMatch(ChatRequestService::isForbidden)) {
            throw new IllegalArgumentException("A phrase is one line without control or formatting characters");
        }
    }

    private static boolean isForbidden(int character) {
        int category = Character.getType(character);
        return character == '\u00a7' || category == Character.CONTROL
                || category == Character.LINE_SEPARATOR || category == Character.PARAGRAPH_SEPARATOR;
    }

    private static SendResult result(SendStatus status) {
        return result(status, Optional.empty());
    }

    private static SendResult result(SendStatus status, Optional<ChatRequest> request) {
        return new SendResult(status, request, Duration.ZERO, Optional.empty());
    }

    private static AnswerResult gone() {
        return new AnswerResult(AnswerStatus.GONE, Optional.empty(), "That request is no longer open.");
    }

    private static AnswerResult notYours() {
        return new AnswerResult(AnswerStatus.NOT_YOURS, Optional.empty(), "That request is not for you.");
    }

    private static AnswerResult refused(ChatRequest request, String message) {
        return new AnswerResult(AnswerStatus.REFUSED, Optional.of(request), message);
    }
}

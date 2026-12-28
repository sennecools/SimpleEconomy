package com.simpleeconomy.command;

import com.simpleeconomy.config.GamesSettings;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.request.ChatRequest;
import com.simpleeconomy.request.RequestHandler;
import com.simpleeconomy.request.RequestLimits;
import com.simpleeconomy.request.RequestType;
import com.simpleeconomy.request.SendResult;
import com.simpleeconomy.ui.Feedback;
import com.simpleeconomy.ui.GameSessions;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Requests to play Connect four and who gets invite lines; a request holds no coins. Server thread only. */
public final class GameInvites implements GameSessions.Invites {

    static final String TYPE = "connect4";

    private static final String STAKE = "stake=";
    private static final Pattern FORBIDDEN = Pattern.compile("\u00a7.?|[\\p{Cc}\\p{Zl}\\p{Zp}]");

    /** The players, the open requests and the running games. */
    interface Host {
        boolean online(UUID player);

        boolean allowed(UUID player);

        boolean wantsInvites(UUID player);

        String name(UUID player);

        Money.Currency currency();

        boolean canPay(UUID player, long amount);

        Optional<ChatRequest> find(UUID sender, UUID target);

        SendResult send(UUID sender, UUID target, String terms, String phrase, ChatRequests.SenderLines lines);

        void refuse(UUID player, String reason);

        Optional<String> refusal(UUID sender, UUID target, long stake);

        void start(UUID sender, UUID target, long stake);
    }

    private final Host host;

    /** Registers the request type; the running games are only read when a request is sent or answered. */
    public GameInvites(EconomyRuntime runtime) {
        this(new LiveHost(runtime));
        runtime.requests().register(new RequestType(TYPE, NoticePreferences.GAMES_INVITE, () -> {
            GamesSettings.ConnectFour settings = runtime.config().current().games().connectFour();
            return new RequestLimits(settings.enabled(), Duration.ofSeconds(settings.requestSeconds()),
                    Duration.ofSeconds(settings.cooldownSeconds()));
        }), handler());
    }

    GameInvites(Host host) {
        this.host = host;
    }

    /** Empty when chat has taken over, else why nothing was sent, which chat says too; a stake of 0 is a free game. */
    public Optional<String> ask(ServerPlayer sender, UUID target, long stake) {
        return ask(sender.getUUID(), target, stake);
    }

    @Override
    public boolean wants(UUID player) {
        return host.online(player) && host.allowed(player) && host.wantsInvites(player);
    }

    @Override
    public void rematch(ServerPlayer from, UUID to, long stake) {
        ask(from, to, stake);
    }

    Optional<String> ask(UUID sender, UUID target, long stake) {
        Optional<String> refusal = beforeSending(sender, target, stake);
        if (refusal.isPresent()) {
            host.refuse(sender, refusal.get());
            return refusal;
        }
        String name = host.name(target);
        SendResult result = host.send(sender, target, STAKE + stake,
                "wants to play Connect four " + price(stake) + ".", new ChatRequests.SenderLines(
                        withCancel("You asked " + name + " to play Connect four " + price(stake) + ". "),
                        open -> withCancel("You already asked " + name + ", " + price(stake(open)) + ". ")));
        return switch (result.status()) {
            case SENT, MATCHED, REVERSE_OPEN, ALREADY_OPEN -> Optional.empty();
            case DISABLED, SELF, OFFLINE, NOT_TAKING, COOLDOWN, TOO_MANY ->
                    Optional.of(ChatRequests.refusal(result, name));
        };
    }

    RequestHandler handler() {
        return new RequestHandler() {
            @Override
            public void onAccept(ChatRequest request) {
                host.start(request.sender(), request.target(), stake(request));
            }

            @Override
            public Optional<String> refusal(ChatRequest request) {
                return cannotPlay(request.sender(), request.target(), stake(request));
            }
        };
    }

    private Optional<String> beforeSending(UUID sender, UUID target, long stake) {
        if (sender.equals(target)) {
            return Optional.of("You cannot play against yourself.");
        }
        if (!host.online(target)) {
            return Optional.of(host.name(target) + " is not online.");
        }
        // An open request is shown again, whatever the new stake is.
        if (host.find(sender, target).isPresent() || host.find(target, sender).isPresent()) {
            return Optional.empty();
        }
        return cannotPlay(sender, target, stake)
                .or(() -> host.canPay(sender, stake) ? Optional.empty()
                        : Optional.of("You do not have " + coins(stake) + "."));
    }

    private Optional<String> cannotPlay(UUID sender, UUID target, long stake) {
        for (UUID player : new UUID[] {sender, target}) {
            if (!host.allowed(player)) {
                return Optional.of(host.name(player) + " is not allowed to play games.");
            }
        }
        return host.refusal(sender, target, stake);
    }

    private String price(long stake) {
        return stake == 0 ? "for free" : "for " + coins(stake);
    }

    private String coins(long amount) {
        // The labels, not the result: behind a bare section sign the first digit would go too.
        Money.Currency currency = host.currency();
        return new Money(new Money.Currency(
                label(currency.singular(), Money.DEFAULT_CURRENCY.singular()),
                label(currency.plural(), Money.DEFAULT_CURRENCY.plural()),
                label(currency.symbol(), ""),
                currency.symbolFirst(), currency.decimals(), currency.grouping(), currency.hideZeroFraction()))
                .format(amount);
    }

    /** Without what a request phrase forbids. */
    private static String label(String text, String ifEmpty) {
        String plain = FORBIDDEN.matcher(text).replaceAll("").strip();
        return plain.isEmpty() ? ifEmpty : plain;
    }

    private static long stake(ChatRequest request) {
        if (!request.terms().startsWith(STAKE)) {
            throw new IllegalArgumentException("Not the terms of a Connect four request: " + request.terms());
        }
        return Long.parseLong(request.terms().substring(STAKE.length()));
    }

    private static Component withCancel(String text) {
        return Component.literal(text).append(Feedback.button("[Cancel]", "/connect4 cancel",
                "Withdraw your request", ChatFormatting.YELLOW));
    }

    private record LiveHost(EconomyRuntime runtime) implements Host {

        @Override
        public boolean online(UUID player) {
            return find(player).isPresent();
        }

        @Override
        public boolean allowed(UUID player) {
            return find(player).filter(online -> Permissions.check(online, Permissions.GAMES)).isPresent();
        }

        @Override
        public boolean wantsInvites(UUID player) {
            return runtime.requests().mutes().wants(player, NoticePreferences.GAMES_INVITE);
        }

        @Override
        public String name(UUID player) {
            return CommandSupport.nameOf(runtime, player);
        }

        @Override
        public Money.Currency currency() {
            return runtime.config().current().currency();
        }

        @Override
        public boolean canPay(UUID player, long amount) {
            // The database decides when the game starts, so an account that is not loaded yet may ask.
            return runtime.economy().cache().get(player).map(account -> account.balance() >= amount).orElse(true);
        }

        @Override
        public Optional<ChatRequest> find(UUID sender, UUID target) {
            return runtime.requests().find(TYPE, sender, target);
        }

        @Override
        public SendResult send(UUID sender, UUID target, String terms, String phrase, ChatRequests.SenderLines lines) {
            return runtime.requests().send(TYPE, find(sender).orElseThrow(), find(target).orElseThrow(), terms, phrase,
                    lines);
        }

        @Override
        public void refuse(UUID player, String reason) {
            find(player).ifPresent(online -> Feedback.error(online, Component.literal(reason)));
        }

        @Override
        public Optional<String> refusal(UUID sender, UUID target, long stake) {
            return runtime.games().fourRefusal(sender, target, stake);
        }

        @Override
        public void start(UUID sender, UUID target, long stake) {
            runtime.games().startFour(sender, target, stake);
        }

        private Optional<ServerPlayer> find(UUID player) {
            return Optional.ofNullable(runtime.server().getPlayerList().getPlayer(player));
        }
    }
}

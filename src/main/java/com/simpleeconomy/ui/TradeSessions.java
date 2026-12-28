package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.command.Permissions;
import com.simpleeconomy.config.TradeSettings;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.inventory.ExchangeResult;
import com.simpleeconomy.inventory.ExchangeSide;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.request.ChatRequest;
import com.simpleeconomy.request.RequestHandler;
import com.simpleeconomy.request.RequestLimits;
import com.simpleeconomy.request.RequestType;
import com.simpleeconomy.trade.TradeMoney;
import com.simpleeconomy.trade.TradeOffer;
import com.simpleeconomy.trade.TradeSession;
import com.simpleeconomy.trade.TradeTerms;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Every running trade with its menus, chat lines and exchange; server thread only. */
public final class TradeSessions {

    public static final String REQUEST_TYPE = "trade";
    private static final String NOTICE_KIND = "trade.request";
    private static final String PHRASE = "wants to trade with you.";
    private static final String CANCELLED = "Trade cancelled. Nothing was moved.";
    private static final String WAITING_IN_INBOX = "Your items are waiting in /inbox.";
    private static final int TICKS_PER_SECOND = 20;
    private static final int MAIN_SLOTS = 36;
    // Changed items blink, which only shows when the menu is drawn again.
    private static final int REDRAW_TICKS = 5;
    private static final Logger LOG = LoggerFactory.getLogger(TradeSessions.class);

    private final Services services;
    // Both players of a trade point to it until its result is in.
    private final Map<UUID, Trade> trades = new HashMap<>();
    private boolean stopped;
    private int ticks;

    public TradeSessions(EconomyRuntime runtime) {
        this(new RuntimeServices(runtime));
        RequestType type = new RequestType(REQUEST_TYPE, NOTICE_KIND, () -> {
            TradeSettings settings = services.settings();
            return new RequestLimits(settings.enabled(), Duration.ofSeconds(settings.requestSeconds()),
                    Duration.ofSeconds(settings.cooldownSeconds()));
        });
        runtime.requests().register(type, new RequestHandler() {
            @Override
            public Optional<String> refusal(ChatRequest request) {
                return problem(services.online(request.target()), services.online(request.sender()));
            }

            @Override
            public void onAccept(ChatRequest request) {
                start(services.online(request.sender()), services.online(request.target()));
            }
        });
    }

    TradeSessions(Services services) {
        this.services = Objects.requireNonNull(services, "services");
    }

    /** What a trade needs from the server and the economy. */
    interface Services {
        TradeSettings settings();

        ServerPlayer online(UUID player);

        String name(ServerPlayer player);

        boolean permitted(ServerPlayer player);

        boolean creativeOrSpectator(ServerPlayer player);

        long balance(UUID player);

        String format(long amount);

        String formatPlain(long amount);

        OptionalLong parse(String text);

        void send(ServerPlayer sender, ServerPlayer target);

        /** False if the player had no open trade request. */
        boolean withdraw(UUID sender);

        ShopView screen(ServerPlayer player, Link link, boolean confirm);

        CompletableFuture<ExchangeResult<TradeMoney.Refusal>> exchange(UUID exchangeId, ExchangeSide first,
                ExchangeSide second, BooleanSupplier enterSettling, TradeMoney money);

        /** Recover first clears the marker that a player who rejoined was loaded with; the ids may be empty then. */
        void deliver(ServerPlayer player, List<UUID> inboxIds, boolean recoverFirst);

        Executor mainThread();
    }

    public void request(ServerPlayer sender, ServerPlayer target) {
        Optional<String> problem = sender == target ? Optional.empty() : problem(sender, target);
        if (problem.isPresent()) {
            error(sender, problem.get());
        } else {
            services.send(sender, target);
        }
    }

    /** Ends the trade of this player, or else withdraws their requests. */
    public void cancel(ServerPlayer player) {
        Trade trade = trades.get(player.getUUID());
        if (trade == null) {
            if (services.withdraw(player.getUUID())) {
                Feedback.info(player, Component.literal("Your trade request is withdrawn."));
            } else {
                error(player, "You have no trade to cancel.");
            }
            return;
        }
        switch (trade.session.cancel(player.getUUID())) {
            case TOO_LATE -> error(player, "Too late to cancel. The trade is being finished.");
            case IGNORED -> error(player, "That trade is already cancelled.");
            default -> {
                // Both heard it through cancelled().
            }
        }
    }

    /** Opens the trade that waits for this player. */
    public void open(ServerPlayer player) {
        Trade trade = trades.get(player.getUUID());
        if (trade == null) {
            error(player, "You have no trade to open.");
        } else if (trade.session.state() != TradeSession.State.WAITING) {
            error(player, "Your trade is already running.");
        } else if (!free(player)) {
            error(player, "Close your menu first, then use /trade open.");
        } else {
            trade.session.join(player.getUUID());
        }
    }

    public void tick() {
        boolean blink = ++ticks % REDRAW_TICKS == 0;
        for (Trade trade : running()) {
            trade.session.tick();
            if (blink && trade.session.state() == TradeSession.State.EDITING) {
                trade.redraw();
            }
        }
    }

    /** Compares the player object, so a quick rejoin still ends the trade of the old connection. */
    public void disconnected(ServerPlayer player) {
        Trade trade = trades.get(player.getUUID());
        if (trade != null && trade.side(player.getUUID()).player == player) {
            trade.session.disconnected(player.getUUID());
        }
    }

    /** No trade can start or take items after this; one that is settling still gets its result. */
    public void stop() {
        stopped = true;
        running().forEach(trade -> trade.session.stop());
    }

    boolean trading(UUID player) {
        return trades.containsKey(player);
    }

    void start(ServerPlayer sender, ServerPlayer accepter) {
        Optional<String> problem = problem(accepter, sender);
        if (problem.isPresent()) {
            error(accepter, problem.get());
            error(sender, "The trade could not start.");
            return;
        }
        Trade trade = new Trade(new Side(sender, services.name(sender)), new Side(accepter, services.name(accepter)),
                services.settings());
        trades.put(trade.first.id, trade);
        trades.put(trade.second.id, trade);
        invite(trade, trade.second, "Your trade with " + trade.first.name + " is ready. ");
        invite(trade, trade.first, trade.second.name + " accepted. ");
    }

    private void invite(Trade trade, Side side, String waiting) {
        // Opening for the first player can already have ended the trade.
        if (trades.get(side.id) != trade) {
            return;
        }
        if (free(side.player)) {
            trade.session.join(side.id);
        } else {
            Feedback.info(side.player, Component.literal(waiting)
                    .append(Feedback.button("[Open trade]", "/trade open", "Open the trade", ChatFormatting.GREEN)));
        }
    }

    private static boolean free(ServerPlayer player) {
        return player.containerMenu == player.inventoryMenu && player.containerMenu.getCarried().isEmpty();
    }

    /** Why these two cannot trade now, worded for the actor. */
    private Optional<String> problem(ServerPlayer actor, ServerPlayer other) {
        if (stopped || !services.settings().enabled()) {
            return Optional.of("Trading is turned off.");
        }
        if (!services.permitted(actor)) {
            return Optional.of("You do not have permission to trade.");
        }
        if (services.creativeOrSpectator(actor)) {
            return Optional.of("You cannot trade in creative or spectator mode.");
        }
        if (trading(actor.getUUID())) {
            return Optional.of("You are already trading. Use /trade open or /trade cancel.");
        }
        if (trading(other.getUUID())) {
            return Optional.of(services.name(other) + " is already trading.");
        }
        if (!services.permitted(other) || services.creativeOrSpectator(other)) {
            return Optional.of(services.name(other) + " cannot trade right now.");
        }
        return Optional.empty();
    }

    private List<Trade> running() {
        return List.copyOf(new LinkedHashSet<>(trades.values()));
    }

    private void tell(Side side, String message, boolean good) {
        ServerPlayer current = services.online(side.id);
        if (current == null) {
            return;
        }
        if (good) {
            Feedback.success(current, Component.literal(message));
        } else {
            error(current, message);
        }
    }

    private static void error(ServerPlayer player, String message) {
        Feedback.error(player, Component.literal(message));
    }

    /** One player of a trade and the one menu that is expected of them. */
    private static final class Side {
        final UUID id;
        final ServerPlayer player;
        final String name;
        final TradeItems items;
        long token;
        AbstractContainerMenu container;
        ShopView view;

        Side(ServerPlayer player, String name) {
            this.id = player.getUUID();
            this.player = player;
            this.name = name;
            this.items = new TradeItems(player);
        }

        boolean showing(long expected) {
            return container != null && token == expected && player.containerMenu == container
                    && (view == null || container instanceof ServerMenu menu && menu.view() == view);
        }
    }

    private final class Trade implements TradeSession.Host {
        final Side first;
        final Side second;
        final int itemPlaces;
        final TradeSession session;

        Trade(Side first, Side second, TradeSettings settings) {
            this.first = first;
            this.second = second;
            this.itemPlaces = settings.itemPlaces();
            this.session = new TradeSession(first.id, second.id, itemPlaces, settings.requestSeconds() * TICKS_PER_SECOND, this);
        }

        Side side(UUID player) {
            return first.id.equals(player) ? first : second;
        }

        Side other(Side side) {
            return side == first ? second : first;
        }

        long balance(UUID player) {
            return services.balance(player);
        }

        @Override
        public void open(UUID player, TradeSession.Menu menu, long token) {
            Side side = side(player);
            side.token = token;
            side.container = null;
            side.view = null;
            if (menu == TradeSession.Menu.PROMPT) {
                openPrompt(side, token);
                return;
            }
            ShopView view = services.screen(side.player, new Link(this, side, token), menu == TradeSession.Menu.CONFIRM);
            view.show();
            // Opening can run other code, which may have moved on to a newer menu.
            if (side.token == token && side.player.containerMenu instanceof ServerMenu opened && opened.view() == view) {
                side.view = view;
                side.container = opened;
            }
        }

        private void openPrompt(Side side, long token) {
            long offered = session.offer(side.id).coins();
            AbstractContainerMenu before = side.player.containerMenu;
            AnvilInputMenu.open(side.player, ShopUi.text("Your coins"), offered > 0 ? services.formatPlain(offered) : "",
                    text -> amount(side, text).isPresent() ? Optional.empty()
                            : Optional.of(ShopUi.text("Enter an amount, at most " + services.format(services.balance(side.id)),
                                    ChatFormatting.RED)),
                    text -> amount(side, text).ifPresent(coins ->
                            answer(side, session.submitCoins(side.id, token, coins, services.balance(side.id)))),
                    () -> session.cancelPrompt(side.id, token));
            AbstractContainerMenu opened = side.player.containerMenu;
            if (side.token == token && opened != before && opened instanceof AnvilMenu) {
                side.container = opened;
            }
        }

        private OptionalLong amount(Side side, String text) {
            OptionalLong value = services.parse(text);
            return value.isPresent() && value.getAsLong() <= services.balance(side.id) ? value : OptionalLong.empty();
        }

        @Override
        public TradeSession.Presence presence(UUID player, long token) {
            Side side = side(player);
            if (services.online(side.id) != side.player) {
                return TradeSession.Presence.OTHER;
            }
            if (side.showing(token)) {
                return TradeSession.Presence.EXPECTED;
            }
            return side.player.containerMenu == side.player.inventoryMenu
                    ? TradeSession.Presence.INVENTORY : TradeSession.Presence.OTHER;
        }

        @Override
        public void close(UUID player, long token) {
            Side side = side(player);
            if (side.showing(token)) {
                side.player.closeContainer();
            }
        }

        @Override
        public boolean allowed(UUID player) {
            ServerPlayer live = side(player).player;
            return !stopped && services.settings().enabled() && services.online(player) == live && live.isAlive()
                    && !services.creativeOrSpectator(live) && services.permitted(live);
        }

        @Override
        public int available(UUID player, TradeOffer.Line line) {
            return side(player).items.available(line);
        }

        @Override
        public int taxBps() {
            return services.settings().taxBps();
        }

        @Override
        public void redraw() {
            for (Side side : List.of(first, second)) {
                if (side.view != null) {
                    side.view.refresh();
                }
            }
        }

        @Override
        public void cancelled(TradeSession.CancelReason reason) {
            tell(first, CANCELLED, false);
            tell(second, CANCELLED, false);
        }

        @Override
        public void released() {
            trades.remove(first.id, this);
            trades.remove(second.id, this);
        }

        @Override
        public void exchange(UUID exchangeId, TradeTerms terms) {
            CompletableFuture<ExchangeResult<TradeMoney.Refusal>> future;
            try {
                future = services.exchange(exchangeId,
                        new ExchangeSide(InventoryPort.of(first.player), terms.firstOffer().takes()),
                        new ExchangeSide(InventoryPort.of(second.player), terms.secondOffer().takes()),
                        () -> session.enterSettling(exchangeId), terms.money());
            } catch (RuntimeException | LinkageError e) {
                future = CompletableFuture.failedFuture(e);
            }
            future.whenCompleteAsync((result, failure) -> {
                if (failure != null) {
                    LOG.error("Trade {} between {} and {} ended without a result", exchangeId, first.id, second.id, failure);
                }
                finish(exchangeId, terms, failure == null ? result : withoutResult());
            }, services.mainThread());
        }

        // Until the gate opened nothing can have been taken, and a failed exchange can no longer pass it.
        private ExchangeResult<TradeMoney.Refusal> withoutResult() {
            ExchangeResult.Outcome outcome = session.state() == TradeSession.State.SETTLING
                    ? ExchangeResult.Outcome.UNRESOLVED : ExchangeResult.Outcome.NOTHING_MOVED;
            return new ExchangeResult<>(outcome, ExchangeResult.Cause.FAILED, Optional.empty(), false, List.of(), List.of());
        }

        private void finish(UUID exchangeId, TradeTerms terms, ExchangeResult<TradeMoney.Refusal> result) {
            TradeSession.Next next;
            try {
                next = session.result(exchangeId, result);
            } catch (RuntimeException | LinkageError e) {
                // The exchange is over, so a broken menu must not keep both players locked or without their message.
                LOG.error("Trade {} could not close its menus", exchangeId, e);
                released();
                next = TradeSession.Next.CLOSED;
            }
            switch (next) {
                case EDITING -> {
                    for (Side side : List.of(first, second)) {
                        tell(side, "The trade did not go through: " + reason(side, result) + ". Nothing was moved.", false);
                    }
                }
                case CLOSED -> {
                    if (result.outcome() == ExchangeResult.Outcome.DONE) {
                        log(exchangeId, terms);
                    }
                    tryReport(first, terms, result, result.firstInbox());
                    tryReport(second, terms, result, result.secondInbox());
                }
                case ALREADY_CANCELLED -> {
                    // Both players already heard it.
                }
                case IGNORED -> LOG.error("Trade {} got a result it did not expect: {} {}", exchangeId, result.outcome(), result.cause());
            }
        }

        // A failing message for one player must not cost the other theirs.
        private void tryReport(Side side, TradeTerms terms, ExchangeResult<TradeMoney.Refusal> result, List<UUID> rows) {
            try {
                report(side, terms, result, rows);
            } catch (RuntimeException e) {
                LOG.error("Could not tell {} how their trade ended: {}", side.id, result.outcome(), e);
            }
        }

        private void report(Side side, TradeTerms terms, ExchangeResult<TradeMoney.Refusal> result, List<UUID> rows) {
            ServerPlayer current = services.online(side.id);
            boolean settled = result.deliverNow() && !stopped && current != null;
            boolean deliver = settled && current.isAlive() && !rows.isEmpty();
            // Someone who gave items and rejoined still carries their marker, also when no items come back.
            boolean recoverFirst = settled && current != side.player;
            switch (result.outcome()) {
                case DONE -> {
                    tell(side, "Trade done with " + other(side).name + ".", true);
                    if (current != null) {
                        current.sendSystemMessage(ShopUi.text("You gave: " + describe(side, terms.gives(side.id),
                                terms.gives(side.id).coins()), ChatFormatting.GRAY));
                        current.sendSystemMessage(ShopUi.text("You got: " + describe(other(side), terms.gets(side.id),
                                terms.coinsReceived(side.id)), ChatFormatting.GRAY));
                        if (!deliver && !rows.isEmpty()) {
                            current.sendSystemMessage(ShopUi.text(WAITING_IN_INBOX, ChatFormatting.YELLOW));
                        }
                    }
                }
                case NOTHING_MOVED -> tell(side, CANCELLED, false);
                case RETURNED -> {
                    String items = rows.isEmpty() ? "Nothing of yours moved."
                            : deliver ? "Your items are back." : "Your items are in your /inbox.";
                    tell(side, "The trade did not go through: " + reason(side, result) + ". " + items, false);
                }
                case UNRESOLVED -> tell(side, "The trade could not be finished yet. Your items are safe, see /inbox. "
                        + "If something is missing there, join again after the next restart.", false);
            }
            if (deliver || recoverFirst) {
                try {
                    services.deliver(current, deliver ? rows : List.of(), recoverFirst);
                } catch (RuntimeException e) {
                    LOG.error("Could not deliver the items of a trade to {}; they stay in the inbox", side.id, e);
                    if (deliver) {
                        tell(side, WAITING_IN_INBOX, false);
                    }
                }
            }
        }

        private String reason(Side viewer, ExchangeResult<TradeMoney.Refusal> result) {
            if (result.rejection().isPresent()) {
                TradeMoney.Refusal refusal = result.rejection().get();
                boolean own = refusal.player().equals(viewer.id);
                String name = side(refusal.player()).name;
                return switch (refusal.reason()) {
                    case INSUFFICIENT_FUNDS -> own ? "you do not have enough coins" : name + " does not have enough coins";
                    case LIMIT_EXCEEDED -> own ? "your balance would get too high" : "the balance of " + name + " would get too high";
                };
            }
            return switch (result.cause()) {
                case IN_PROGRESS -> "another item transfer is still in progress";
                case ITEMS_MISSING -> "an item is no longer there";
                case PERSIST_FAILED -> "the items could not be saved";
                case BUSY -> "the economy is busy";
                case UNAVAILABLE -> "the economy is unavailable";
                case NONE, REJECTED, GATE, FAILED -> "something went wrong";
            };
        }

        private String describe(Side giver, TradeOffer offer, long coins) {
            List<String> parts = new ArrayList<>();
            quantities(offer).forEach((item, count) -> parts.add(count + "x " + giver.items.name(item)));
            if (coins > 0) {
                parts.add(services.format(coins));
            }
            return parts.isEmpty() ? "nothing" : String.join(", ", parts);
        }

        private static Map<ItemKey, Long> quantities(TradeOffer offer) {
            Map<ItemKey, Long> quantities = new LinkedHashMap<>();
            offer.lines().forEach(line -> quantities.merge(line.item(), (long) line.count(), Long::sum));
            return quantities;
        }

        private void log(UUID exchangeId, TradeTerms terms) {
            LOG.info("Trade {} done: {} gave {}, {} gave {}", exchangeId, first.id, summary(terms.firstOffer(), terms.money().firstTax()),
                    second.id, summary(terms.secondOffer(), terms.money().secondTax()));
        }

        private static String summary(TradeOffer offer, long tax) {
            List<String> items = new ArrayList<>();
            quantities(offer).forEach((item, count) -> items.add(count + "x " + item.itemId()));
            return items + " and " + offer.coins() + " coins (tax " + tax + ")";
        }

        private void answer(Side side, TradeSession.Reply reply) {
            switch (reply) {
                case BLOCKED -> error(side.player, "Wait a moment and check both offers first.");
                case WAITING -> error(side.player, other(side).name + " has not opened the trade yet.");
                case NOTHING_OFFERED -> error(side.player, "Nothing is offered yet.");
                case CHANGED -> error(side.player, "The offers changed. Check them again.");
                case NO_PLACE -> error(side.player, "Your side of the trade is full.");
                case TOO_MUCH_DATA -> error(side.player, "Those items hold too much data to trade.");
                case NOT_ENOUGH_COINS -> error(side.player, "You do not have that many coins.");
                case DONE, IGNORED, CANCELLED, TOO_LATE -> {
                    // The menu shows it, or it was a late click.
                }
            }
        }
    }

    /** What one opened trade menu may read and do; it goes dead as soon as another menu is expected. */
    static final class Link {
        private final Trade trade;
        private final Side side;
        private final long token;

        private Link(Trade trade, Side side, long token) {
            this.trade = trade;
            this.side = side;
            this.token = token;
        }

        TradeSession session() {
            return trade.session;
        }

        UUID viewer() {
            return side.id;
        }

        UUID other() {
            return trade.other(side).id;
        }

        String otherName() {
            return trade.other(side).name;
        }

        long balance() {
            return trade.balance(side.id);
        }

        TradeItems items(UUID owner) {
            return trade.side(owner).items;
        }

        int itemPlaces() {
            return trade.itemPlaces;
        }

        boolean otherTyping() {
            return trade.session.menu(other()) == TradeSession.Menu.PROMPT;
        }

        boolean active() {
            return side.token == token && trade.session.state() != TradeSession.State.CLOSED;
        }

        /** Inventory slot 0..35; the whole stack, or one more of it. */
        void offer(int inventorySlot, boolean wholeStack) {
            if (!usable() || inventorySlot < 0 || inventorySlot >= MAIN_SLOTS) {
                return;
            }
            ItemStack live = side.player.getInventory().getItem(inventorySlot);
            TradeOffer offer = trade.session.offer(side.id);
            boolean offered = offer.inSlot(inventorySlot).isPresent();
            // An offered slot that now holds something else is taken off by the live check first.
            if (live.isEmpty() || offered && side.items.available(inventorySlot) == 0) {
                return;
            }
            TradeItems.Check check = side.items.check(inventorySlot, offer.lines().stream()
                    .filter(line -> line.slot() != inventorySlot).map(TradeOffer.Line::item).toList());
            if (check.key().isEmpty()) {
                error(side.player, check.refusal());
                return;
            }
            if (!offered) {
                side.items.remember(inventorySlot);
            }
            TradeSession.Reply reply = wholeStack
                    ? trade.session.offerStack(side.id, token, inventorySlot, check.key().get(), live.getCount())
                    : trade.session.offerOne(side.id, token, inventorySlot, check.key().get(), live.getCount());
            if (trade.session.offer(side.id).inSlot(inventorySlot).isEmpty()) {
                side.items.forget(inventorySlot);
            }
            trade.answer(side, reply);
        }

        void takeBack(int place) {
            act(() -> trade.session.takeBack(side.id, token, place));
        }

        void promptCoins() {
            act(() -> trade.session.openPrompt(side.id, token));
        }

        void clearCoins() {
            act(() -> trade.session.clearCoins(side.id, token));
        }

        void ready() {
            act(() -> trade.session.ready(side.id, token));
        }

        void unready() {
            act(() -> trade.session.unready(side.id, token));
        }

        void confirm() {
            act(() -> trade.session.confirm(side.id, token));
        }

        void back() {
            act(() -> trade.session.back(side.id, token));
        }

        void cancel() {
            act(() -> trade.session.cancelClick(side.id, token));
        }

        /** Not checked against the container, which is already gone here. */
        void closed() {
            trade.session.closed(side.id, token);
        }

        private boolean usable() {
            return active() && side.showing(token);
        }

        private void act(Supplier<TradeSession.Reply> click) {
            if (usable()) {
                trade.answer(side, click.get());
            }
        }
    }

    private record RuntimeServices(EconomyRuntime runtime) implements Services {
        @Override
        public TradeSettings settings() {
            return runtime.config().current().trade();
        }

        @Override
        public ServerPlayer online(UUID player) {
            return runtime.server().getPlayerList().getPlayer(player);
        }

        @Override
        public String name(ServerPlayer player) {
            return player.getScoreboardName();
        }

        @Override
        public boolean permitted(ServerPlayer player) {
            return Permissions.check(player, Permissions.TRADE);
        }

        @Override
        public boolean creativeOrSpectator(ServerPlayer player) {
            return player.isCreative() || player.isSpectator();
        }

        @Override
        public long balance(UUID player) {
            return runtime.economy().getBalance(player);
        }

        @Override
        public String format(long amount) {
            return runtime.economy().format(amount);
        }

        @Override
        public String formatPlain(long amount) {
            return money().formatPlain(amount);
        }

        @Override
        public OptionalLong parse(String text) {
            return money().parse(text);
        }

        private Money money() {
            return new Money(runtime.config().current().currency());
        }

        @Override
        public void send(ServerPlayer sender, ServerPlayer target) {
            runtime.requests().send(REQUEST_TYPE, sender, target, "", PHRASE);
        }

        @Override
        public boolean withdraw(UUID sender) {
            boolean open = runtime.requests().open(sender).stream()
                    .anyMatch(request -> request.type().equals(REQUEST_TYPE) && request.sender().equals(sender));
            runtime.requests().withdraw(REQUEST_TYPE, sender);
            return open;
        }

        @Override
        public ShopView screen(ServerPlayer player, Link link, boolean confirm) {
            return confirm ? new TradeConfirmScreen(player, link) : new TradeScreen(player, link);
        }

        @Override
        public CompletableFuture<ExchangeResult<TradeMoney.Refusal>> exchange(UUID exchangeId, ExchangeSide first,
                ExchangeSide second, BooleanSupplier enterSettling, TradeMoney money) {
            return runtime.handoffs().exchange(exchangeId, first, second, enterSettling,
                    money.work(exchangeId, runtime.economy().ledger(), runtime.config()::current));
        }

        @Override
        public void deliver(ServerPlayer player, List<UUID> inboxIds, boolean recoverFirst) {
            if (!recoverFirst) {
                ShopUi.deliver(runtime, player, inboxIds);
                return;
            }
            // They may have rejoined once more meanwhile, and then that player object needs its own recovery.
            ShopUi.await(player, runtime.handoffs().recover(InventoryPort.of(player)), () -> { },
                    (current, report) -> deliver(current, inboxIds, current != player));
        }

        @Override
        public Executor mainThread() {
            return runtime.mainThread();
        }
    }
}

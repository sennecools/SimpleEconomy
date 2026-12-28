package com.simpleeconomy.trade;

import com.simpleeconomy.inventory.ExchangeResult;
import com.simpleeconomy.inventory.ItemDataLimits;
import com.simpleeconomy.inventory.ItemKey;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** The rules of one trade between two players. Server thread only; the host may call back at any moment. */
public final class TradeSession {

    public static final int CHANGE_BLOCK_TICKS = 60;
    public static final int CONFIRM_BLOCK_TICKS = 20;
    public static final int CHECK_TICKS = 5;
    public static final int PROMPT_GRACE_TICKS = 10;

    private static final int TICKS_PER_SECOND = 20;

    public enum State { WAITING, EDITING, CONFIRMING, EXCHANGING, SETTLING, CLOSED }

    public enum Menu { NONE, TRADE, CONFIRM, PROMPT }

    public enum Presence { EXPECTED, INVENTORY, OTHER }

    public enum CancelReason { NOT_OPENED, MENU_LOST, NOT_ALLOWED, CLOSED, CLICKED, COMMAND, DISCONNECTED, STOPPED }

    /** IGNORED is a stale or impossible event and needs no message. */
    public enum Reply {
        DONE, IGNORED, WAITING, BLOCKED, NOTHING_OFFERED, CHANGED, NO_PLACE, TOO_MUCH_DATA, NOT_ENOUGH_COINS, CANCELLED, TOO_LATE
    }

    public enum Next { IGNORED, EDITING, CLOSED, ALREADY_CANCELLED }

    /** One difference with what the viewer last agreed to. Coins have the place COINS and no item. */
    public record Change(UUID owner, int place, Optional<ItemKey> item, long before, long after) {
        public static final int COINS = -1;
    }

    /** The Minecraft side of one session. */
    public interface Host {
        /** Remembers the container for this token only if the player really has it afterwards. */
        void open(UUID player, Menu menu, long token);

        Presence presence(UUID player, long token);

        /** Closes the container of this token if the player still has it, and never another one. */
        void close(UUID player, long token);

        /** Trade is on, the server runs on, and this is the same living player with permission and a normal game mode. */
        boolean allowed(UUID player);

        /** Items in the slot of the line, or 0 when it no longer holds the same item. */
        int available(UUID player, TradeOffer.Line line);

        int taxBps();

        /** Draws the open menus again; opens none. */
        void redraw();

        /** Must lead to exactly one call of result, also when it fails. */
        void exchange(UUID exchangeId, TradeTerms terms);

        void cancelled(CancelReason reason);

        /** Both players are free for another trade. */
        void released();
    }

    private static final class Side {
        private final UUID player;
        private TradeOffer offer = TradeOffer.EMPTY;
        private Menu menu = Menu.NONE;
        private long token;
        private long shownToken;
        private long openedAt;
        private long promptGoneAt = -1;
        private boolean ready;
        private boolean confirmed;
        private TradeOffer seenOwn = TradeOffer.EMPTY;
        private TradeOffer seenOther = TradeOffer.EMPTY;

        private Side(UUID player) {
            this.player = Objects.requireNonNull(player, "player");
        }
    }

    private final Side first;
    private final Side second;
    private final int itemPlaces;
    private final int openTicks;
    private final Host host;

    private State state = State.WAITING;
    private long ticks;
    private long lastToken;
    private long revision;
    private long readyFrom;
    private TradeTerms terms;
    private UUID exchangeId;
    private boolean settlingDrawn;

    public TradeSession(UUID first, UUID second, int itemPlaces, int openTicks, Host host) {
        this.first = new Side(first);
        this.second = new Side(second);
        this.host = Objects.requireNonNull(host, "host");
        if (first.equals(second)) {
            throw new IllegalArgumentException("a player cannot trade with themselves: " + first);
        }
        if (itemPlaces < 1 || itemPlaces > TradeOffer.MAX_PLACES) {
            throw new IllegalArgumentException("itemPlaces must be within 1.." + TradeOffer.MAX_PLACES + ": " + itemPlaces);
        }
        if (openTicks <= 0) {
            throw new IllegalArgumentException("openTicks must be positive: " + openTicks);
        }
        this.itemPlaces = itemPlaces;
        this.openTicks = openTicks;
    }

    public State state() {
        return state;
    }

    public UUID other(UUID player) {
        return otherSide(side(player)).player;
    }

    /** The menu this player should have open; NONE until they joined. */
    public Menu menu(UUID player) {
        return side(player).menu;
    }

    public TradeOffer offer(UUID player) {
        return side(player).offer;
    }

    public boolean isReady(UUID player) {
        return side(player).ready;
    }

    public boolean hasConfirmed(UUID player) {
        return side(player).confirmed;
    }

    /** Ticks until Ready opens again after a change. */
    public int readyIn() {
        return (int) Math.max(0, readyFrom - ticks);
    }

    /** Ticks until this player may confirm. */
    public int confirmIn(UUID player) {
        return state == State.CONFIRMING ? (int) Math.max(0, side(player).openedAt + CONFIRM_BLOCK_TICKS - ticks) : 0;
    }

    public Optional<TradeTerms> terms() {
        return Optional.ofNullable(terms);
    }

    public long revision() {
        return revision;
    }

    /** Changes of both players since the viewer last pressed Ready. */
    public List<Change> changes(UUID viewer) {
        Side own = side(viewer);
        Side other = otherSide(own);
        List<Change> changes = new ArrayList<>();
        addChanges(changes, other.player, own.seenOther, other.offer);
        addChanges(changes, own.player, own.seenOwn, own.offer);
        return List.copyOf(changes);
    }

    /** Opens the trade menu of a player who has not joined yet. */
    public Reply join(UUID player) {
        Side side = side(player);
        if (state != State.WAITING || side.menu != Menu.NONE) {
            return Reply.IGNORED;
        }
        expect(side, Menu.TRADE);
        if (!show(side)) {
            return missed();
        }
        if (otherSide(side).menu != Menu.NONE) {
            state = State.EDITING;
        }
        host.redraw();
        return Reply.DONE;
    }

    public void tick() {
        if (state == State.CLOSED) {
            return;
        }
        ticks++;
        if (state == State.SETTLING) {
            if (!settlingDrawn) {
                settlingDrawn = true;
                host.redraw();
            }
            return;
        }
        if (state == State.WAITING && ticks >= openTicks) {
            cancel(CancelReason.NOT_OPENED);
            return;
        }
        if (ticks % CHECK_TICKS == 0 && !checkPlayers()) {
            return;
        }
        if (countdownMoved()) {
            host.redraw();
        }
    }

    /** The /trade cancel command. */
    public Reply cancel(UUID player) {
        side(player);
        if (state == State.SETTLING) {
            return Reply.TOO_LATE;
        }
        if (state == State.CLOSED) {
            return Reply.IGNORED;
        }
        cancel(CancelReason.COMMAND);
        return Reply.DONE;
    }

    public void disconnected(UUID player) {
        side(player);
        cancel(CancelReason.DISCONNECTED);
    }

    public void stop() {
        cancel(CancelReason.STOPPED);
    }

    public Reply offerStack(UUID player, long token, int slot, ItemKey item, int available) {
        return offerItems(player, token, slot, item, available, true);
    }

    public Reply offerOne(UUID player, long token, int slot, ItemKey item, int available) {
        return offerItems(player, token, slot, item, available, false);
    }

    public Reply takeBack(UUID player, long token, int place) {
        Side side = side(player);
        Reply refusal = refuseEdit(side, token);
        if (refusal != null) {
            return refusal;
        }
        if (side.offer.at(place).isEmpty()) {
            return Reply.IGNORED;
        }
        change(side, side.offer.without(place));
        return Reply.DONE;
    }

    public Reply clearCoins(UUID player, long token) {
        Side side = side(player);
        Reply refusal = refuseEdit(side, token);
        if (refusal != null) {
            return refusal;
        }
        change(side, side.offer.withCoins(0));
        return Reply.DONE;
    }

    /** Takes back the own Ready mark, so the trade cannot move on behind the prompt. */
    public Reply openPrompt(UUID player, long token) {
        Side side = side(player);
        Reply refusal = refuseEdit(side, token);
        if (refusal != null) {
            return refusal;
        }
        side.ready = false;
        return reopen(side, Menu.PROMPT);
    }

    public Reply submitCoins(UUID player, long token, long amount, long balance) {
        Side side = side(player);
        if (!isPrompt(side, token)) {
            return Reply.IGNORED;
        }
        boolean accepted = amount >= 0 && amount <= balance;
        if (accepted) {
            change(side, side.offer.withCoins(amount));
        }
        Reply reopened = reopen(side, Menu.TRADE);
        return reopened == Reply.DONE && !accepted ? Reply.NOT_ENOUGH_COINS : reopened;
    }

    public Reply cancelPrompt(UUID player, long token) {
        Side side = side(player);
        return isPrompt(side, token) ? reopen(side, Menu.TRADE) : Reply.IGNORED;
    }

    public Reply ready(UUID player, long token) {
        Side side = side(player);
        Reply refusal = refuseEdit(side, token);
        if (refusal != null) {
            return refusal;
        }
        if (side.ready) {
            return Reply.IGNORED;
        }
        if (dropMissingItems()) {
            host.redraw();
            return Reply.CHANGED;
        }
        if (readyIn() > 0) {
            return Reply.BLOCKED;
        }
        if (first.offer.isEmpty() && second.offer.isEmpty()) {
            return Reply.NOTHING_OFFERED;
        }
        Side other = otherSide(side);
        side.ready = true;
        side.seenOwn = side.offer;
        side.seenOther = other.offer;
        if (!other.ready) {
            host.redraw();
            return Reply.DONE;
        }
        if (!requireBoth()) {
            return Reply.CANCELLED;
        }
        terms = TradeTerms.freeze(first.player, first.offer, second.player, second.offer, host.taxBps());
        return moveBoth(State.CONFIRMING, Menu.CONFIRM);
    }

    public Reply unready(UUID player, long token) {
        Side side = side(player);
        Reply refusal = refuseEdit(side, token);
        if (refusal != null) {
            return refusal;
        }
        side.ready = false;
        host.redraw();
        return Reply.DONE;
    }

    public Reply confirm(UUID player, long token) {
        Side side = side(player);
        if (state != State.CONFIRMING || !isCurrent(side, token) || side.confirmed) {
            return Reply.IGNORED;
        }
        if (dropMissingItems()) {
            Reply moved = backToEditing();
            return moved == Reply.DONE ? Reply.CHANGED : moved;
        }
        if (confirmIn(player) > 0) {
            return Reply.BLOCKED;
        }
        if (otherSide(side).confirmed && !requireBoth()) {
            return Reply.CANCELLED;
        }
        side.confirmed = true;
        if (!otherSide(side).confirmed) {
            host.redraw();
            return Reply.DONE;
        }
        UUID id = UUID.randomUUID();
        exchangeId = id;
        state = State.EXCHANGING;
        host.exchange(id, terms);
        // The result may already be in, and then the menus are drawn or closed.
        if (state == State.EXCHANGING) {
            host.redraw();
        }
        return Reply.DONE;
    }

    public Reply back(UUID player, long token) {
        Side side = side(player);
        if (state != State.CONFIRMING || !isCurrent(side, token)) {
            return Reply.IGNORED;
        }
        return backToEditing();
    }

    public Reply cancelClick(UUID player, long token) {
        Side side = side(player);
        if (state == State.CLOSED || state == State.SETTLING || !isCurrent(side, token)) {
            return Reply.IGNORED;
        }
        cancel(CancelReason.CLICKED);
        return Reply.DONE;
    }

    /** The trade or confirm menu of this token is gone. */
    public void closed(UUID player, long token) {
        Side side = side(player);
        if (state == State.CLOSED || state == State.SETTLING || side.menu == Menu.PROMPT || !isExpected(side, token)) {
            return;
        }
        // It is closing right now, so the host must not close it a second time.
        side.shownToken = 0;
        cancel(CancelReason.CLOSED);
    }

    /** Runs right before the first item is taken; after true nothing can cancel this trade. */
    public boolean enterSettling(UUID id) {
        if (state != State.EXCHANGING || !Objects.requireNonNull(id, "id").equals(exchangeId)
                || !bothPresent() || hasMissingItems(first) || hasMissingItems(second)) {
            return false;
        }
        state = State.SETTLING;
        return true;
    }

    public Next result(UUID id, ExchangeResult<?> result) {
        Objects.requireNonNull(result, "result");
        if (!Objects.requireNonNull(id, "id").equals(exchangeId)) {
            return Next.IGNORED;
        }
        exchangeId = null;
        if (state == State.CLOSED) {
            host.released();
            return Next.ALREADY_CANCELLED;
        }
        settlingDrawn = false;
        if (mayTryAgain(result) && bothPresent()) {
            dropMissingItems();
            moveBoth(State.EDITING, Menu.TRADE);
            return state == State.CLOSED ? Next.ALREADY_CANCELLED : Next.EDITING;
        }
        close();
        host.released();
        return Next.CLOSED;
    }

    private static boolean mayTryAgain(ExchangeResult<?> result) {
        if (result.outcome() != ExchangeResult.Outcome.NOTHING_MOVED) {
            return false;
        }
        return switch (result.cause()) {
            case REJECTED, IN_PROGRESS, BUSY, ITEMS_MISSING -> true;
            case NONE, GATE, PERSIST_FAILED, UNAVAILABLE, FAILED -> false;
        };
    }

    private Reply offerItems(UUID player, long token, int slot, ItemKey item, int available, boolean wholeStack) {
        Objects.checkIndex(slot, TradeOffer.INVENTORY_SLOTS);
        Objects.requireNonNull(item, "item");
        Side side = side(player);
        Reply refusal = refuseEdit(side, token);
        if (refusal != null) {
            return refusal;
        }
        if (available <= 0) {
            return Reply.IGNORED;
        }
        Optional<TradeOffer.Line> old = side.offer.inSlot(slot);
        int place = old.map(TradeOffer.Line::place).orElseGet(() -> freePlace(side.offer));
        if (place < 0) {
            return Reply.NO_PLACE;
        }
        int offered = old.filter(line -> line.item().equals(item)).map(TradeOffer.Line::count).orElse(0);
        int count = wholeStack ? available : Math.min(offered + 1, available);
        TradeOffer next = side.offer.with(new TradeOffer.Line(place, slot, item, count));
        if (!ItemDataLimits.accepts(next.lines().stream().map(TradeOffer.Line::item).toList())) {
            return Reply.TOO_MUCH_DATA;
        }
        change(side, next);
        return Reply.DONE;
    }

    private int freePlace(TradeOffer offer) {
        for (int place = 0; place < itemPlaces; place++) {
            if (offer.at(place).isEmpty()) {
                return place;
            }
        }
        return -1;
    }

    /** Null when this player may edit now. */
    private Reply refuseEdit(Side side, long token) {
        if (!isCurrent(side, token) || side.menu != Menu.TRADE) {
            return Reply.IGNORED;
        }
        return switch (state) {
            case EDITING -> null;
            case WAITING -> Reply.WAITING;
            case CONFIRMING, EXCHANGING, SETTLING, CLOSED -> Reply.IGNORED;
        };
    }

    private void change(Side side, TradeOffer next) {
        if (setOffer(side, next)) {
            host.redraw();
        }
    }

    private boolean setOffer(Side side, TradeOffer next) {
        if (next.equals(side.offer)) {
            return false;
        }
        side.offer = next;
        revision++;
        readyFrom = ticks + CHANGE_BLOCK_TICKS;
        first.ready = false;
        second.ready = false;
        return true;
    }

    /** Removes or lowers every line whose items are no longer in their slot. */
    private boolean dropMissingItems() {
        TradeOffer firstLive = liveOffer(first);
        TradeOffer secondLive = liveOffer(second);
        return setOffer(first, firstLive) | setOffer(second, secondLive);
    }

    private boolean hasMissingItems(Side side) {
        return !liveOffer(side).equals(side.offer);
    }

    private TradeOffer liveOffer(Side side) {
        TradeOffer live = side.offer;
        for (TradeOffer.Line line : side.offer.lines()) {
            int available = host.available(side.player, line);
            if (available <= 0) {
                live = live.without(line.place());
            } else if (available < line.count()) {
                live = live.with(new TradeOffer.Line(line.place(), line.slot(), line.item(), available));
            }
        }
        return live;
    }

    /** False when the trade ended or both menus were just replaced. */
    private boolean checkPlayers() {
        if (!host.allowed(first.player) || !host.allowed(second.player)) {
            cancel(CancelReason.NOT_ALLOWED);
            return false;
        }
        if (isGone(first) || isGone(second)) {
            cancel(CancelReason.MENU_LOST);
            return false;
        }
        // While exchanging the terms are fixed; enterSettling refuses when an item is gone.
        if (state != State.EDITING && state != State.CONFIRMING || !dropMissingItems()) {
            return true;
        }
        if (state == State.CONFIRMING) {
            backToEditing();
            return false;
        }
        host.redraw();
        return true;
    }

    private boolean isGone(Side side) {
        if (side.menu == Menu.NONE) {
            return false;
        }
        Presence presence = host.presence(side.player, side.token);
        if (presence == Presence.EXPECTED) {
            side.promptGoneAt = -1;
            return false;
        }
        // The prompt reports Escape in a later task, so an empty screen may still be on its way back.
        if (side.menu != Menu.PROMPT || presence == Presence.OTHER) {
            return true;
        }
        if (side.promptGoneAt < 0) {
            side.promptGoneAt = ticks;
        }
        return ticks - side.promptGoneAt >= PROMPT_GRACE_TICKS;
    }

    private boolean countdownMoved() {
        long left = switch (state) {
            case EDITING -> readyFrom - ticks;
            case CONFIRMING -> Math.max(first.openedAt, second.openedAt) + CONFIRM_BLOCK_TICKS - ticks;
            case WAITING, EXCHANGING, SETTLING, CLOSED -> -1;
        };
        return left >= 0 && left % TICKS_PER_SECOND == 0;
    }

    private boolean bothPresent() {
        return isHere(first) && isHere(second);
    }

    private boolean isHere(Side side) {
        return host.allowed(side.player) && host.presence(side.player, side.token) == Presence.EXPECTED;
    }

    /** Before a step that moves both players: a missing one cancels instead. */
    private boolean requireBoth() {
        if (bothPresent()) {
            return true;
        }
        cancel(CancelReason.MENU_LOST);
        return false;
    }

    private Reply backToEditing() {
        return requireBoth() ? moveBoth(State.EDITING, Menu.TRADE) : Reply.CANCELLED;
    }

    private Reply moveBoth(State next, Menu menu) {
        state = next;
        for (Side side : List.of(first, second)) {
            side.ready = false;
            side.confirmed = false;
            expect(side, menu);
        }
        if (next == State.EDITING) {
            terms = null;
        }
        if (!show(first) || !show(second)) {
            return missed();
        }
        host.redraw();
        return Reply.DONE;
    }

    private Reply reopen(Side side, Menu menu) {
        expect(side, menu);
        if (!show(side)) {
            return missed();
        }
        host.redraw();
        return Reply.DONE;
    }

    /** A step that was overtaken while its menu opened. */
    private Reply missed() {
        return state == State.CLOSED ? Reply.CANCELLED : Reply.IGNORED;
    }

    /** The new token comes before the new menu, so the closing of the old menu counts for nothing. */
    private void expect(Side side, Menu menu) {
        side.menu = menu;
        side.token = ++lastToken;
        side.promptGoneAt = -1;
    }

    /** False when the menu did not open or the trade moved on while it opened. */
    private boolean show(Side side) {
        long token = side.token;
        Menu menu = side.menu;
        host.open(side.player, menu, token);
        if (state == State.CLOSED) {
            host.close(side.player, token);
            return false;
        }
        if (side.token != token) {
            return false;
        }
        if (host.presence(side.player, token) != Presence.EXPECTED) {
            cancel(CancelReason.MENU_LOST);
            return false;
        }
        side.shownToken = token;
        side.openedAt = ticks;
        return true;
    }

    private boolean isExpected(Side side, long token) {
        return state != State.CLOSED && side.menu != Menu.NONE && side.token == token;
    }

    private boolean isCurrent(Side side, long token) {
        return isExpected(side, token) && host.presence(side.player, token) == Presence.EXPECTED;
    }

    // The container is already gone when a prompt reports back, so only the token and the state decide.
    private boolean isPrompt(Side side, long token) {
        return state == State.EDITING && side.menu == Menu.PROMPT && isExpected(side, token);
    }

    private void cancel(CancelReason reason) {
        if (state == State.CLOSED || state == State.SETTLING) {
            return;
        }
        boolean awaitsResult = state == State.EXCHANGING;
        close();
        host.cancelled(reason);
        if (!awaitsResult) {
            host.released();
        }
    }

    private void close() {
        state = State.CLOSED;
        for (Side side : List.of(first, second)) {
            if (side.shownToken != 0) {
                host.close(side.player, side.shownToken);
            }
        }
    }

    private void addChanges(List<Change> changes, UUID owner, TradeOffer before, TradeOffer after) {
        if (before.coins() != after.coins()) {
            changes.add(new Change(owner, Change.COINS, Optional.empty(), before.coins(), after.coins()));
        }
        for (int place = 0; place < itemPlaces; place++) {
            Optional<TradeOffer.Line> old = before.at(place);
            Optional<TradeOffer.Line> now = after.at(place);
            if (old.isPresent() && now.isPresent() && old.get().item().equals(now.get().item())) {
                if (old.get().count() != now.get().count()) {
                    changes.add(new Change(owner, place, now.map(TradeOffer.Line::item), old.get().count(), now.get().count()));
                }
                continue;
            }
            if (old.isPresent()) {
                changes.add(new Change(owner, place, old.map(TradeOffer.Line::item), old.get().count(), 0));
            }
            if (now.isPresent()) {
                changes.add(new Change(owner, place, now.map(TradeOffer.Line::item), 0, now.get().count()));
            }
        }
    }

    private Side side(UUID player) {
        if (first.player.equals(player)) {
            return first;
        }
        if (second.player.equals(player)) {
            return second;
        }
        throw new IllegalArgumentException("not in this trade: " + player);
    }

    private Side otherSide(Side side) {
        return side == first ? second : first;
    }
}

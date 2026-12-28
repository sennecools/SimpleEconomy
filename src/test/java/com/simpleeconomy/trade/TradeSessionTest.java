package com.simpleeconomy.trade;

import com.simpleeconomy.inventory.ExchangeResult;
import com.simpleeconomy.inventory.ExchangeResult.Cause;
import com.simpleeconomy.inventory.ExchangeResult.Outcome;
import com.simpleeconomy.inventory.ItemDataLimits;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.trade.TradeSession.CancelReason;
import com.simpleeconomy.trade.TradeSession.Change;
import com.simpleeconomy.trade.TradeSession.Menu;
import com.simpleeconomy.trade.TradeSession.Next;
import com.simpleeconomy.trade.TradeSession.Presence;
import com.simpleeconomy.trade.TradeSession.Reply;
import com.simpleeconomy.trade.TradeSession.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TradeSessionTest {

    private static final int OPEN_TICKS = 1_200;
    private static final ItemKey DIAMOND = new ItemKey("minecraft:diamond", "{id:\"minecraft:diamond\",count:1}", 3955);
    private static final ItemKey PAPER = new ItemKey("minecraft:paper", "{id:\"minecraft:paper\",count:1}", 3955);

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private FakeHost host;
    private TradeSession session;

    private enum Ending { CLOSE_MENU, COMMAND, DISCONNECT, NOT_ALLOWED, STOP }

    @BeforeEach
    void create() {
        host = new FakeHost();
        session = newSession(host, TradeOffer.MAX_PLACES);
    }

    @Test
    void refusesOneselfAndBadLimits() {
        assertThrows(IllegalArgumentException.class, () -> new TradeSession(alice, alice, 9, OPEN_TICKS, host));
        assertThrows(IllegalArgumentException.class, () -> new TradeSession(alice, bob, 0, OPEN_TICKS, host));
        assertThrows(IllegalArgumentException.class, () -> new TradeSession(alice, bob, 10, OPEN_TICKS, host));
        assertThrows(IllegalArgumentException.class, () -> new TradeSession(alice, bob, 9, 0, host));
        assertThrows(IllegalArgumentException.class, () -> session.offer(UUID.randomUUID()));
    }

    @Test
    void startsWhenBothHaveOpenedTheMenu() {
        assertEquals(Reply.DONE, session.join(bob));
        assertEquals(State.WAITING, session.state());
        assertEquals(Menu.NONE, session.menu(alice));
        assertEquals(Reply.WAITING, session.offerStack(bob, token(bob), 0, PAPER, 1));
        assertEquals(Reply.IGNORED, session.join(bob));

        assertEquals(Reply.DONE, session.join(alice));
        assertEquals(State.EDITING, session.state());
        assertEquals(Reply.IGNORED, session.join(alice));
        assertEquals(alice, session.other(bob));
    }

    @Test
    void endsWhenSomebodyNeverOpensTheMenu() {
        session.join(bob);
        ticks(OPEN_TICKS - 1);
        assertEquals(State.WAITING, session.state());
        ticks(1);
        assertCancelled(CancelReason.NOT_OPENED);
        assertEquals(Presence.INVENTORY, host.presence(bob, token(bob)));
        assertEquals(Reply.IGNORED, session.join(alice));
    }

    @Test
    void offersWholeStacksAndSingleItems() {
        start();
        assertEquals(Reply.DONE, offerOne(alice, 4, DIAMOND, 3));
        assertEquals(Reply.DONE, offerOne(alice, 4, DIAMOND, 3));
        assertEquals(new TradeOffer(0, List.of(new TradeOffer.Line(0, 4, DIAMOND, 2))), session.offer(alice));
        assertEquals(Reply.DONE, offerStack(alice, 4, DIAMOND, 3));
        long revision = session.revision();
        assertEquals(Reply.DONE, offerOne(alice, 4, DIAMOND, 3));
        assertEquals(3, session.offer(alice).at(0).orElseThrow().count());
        assertEquals(revision, session.revision());
        assertEquals(Reply.IGNORED, session.offerStack(alice, token(alice), 5, PAPER, 0));

        assertEquals(Reply.DONE, offerOne(alice, 4, PAPER, 10));
        assertEquals(new TradeOffer.Line(0, 4, PAPER, 1), session.offer(alice).at(0).orElseThrow());
        assertTrue(session.offer(bob).isEmpty());
    }

    @Test
    void linesKeepTheirPlace() {
        host = new FakeHost();
        session = newSession(host, 2);
        start();
        offerStack(alice, 0, DIAMOND, 1);
        offerStack(alice, 1, PAPER, 1);
        assertEquals(Reply.NO_PLACE, offerStack(alice, 2, PAPER, 1));
        assertEquals(Reply.DONE, session.takeBack(alice, token(alice), 0));
        assertEquals(Reply.IGNORED, session.takeBack(alice, token(alice), 0));
        assertEquals(1, session.offer(alice).inSlot(1).orElseThrow().place());
        assertEquals(Reply.DONE, offerStack(alice, 2, PAPER, 5));
        assertEquals(0, session.offer(alice).inSlot(2).orElseThrow().place());
    }

    @Test
    void refusesTooMuchItemData() {
        start();
        ItemKey limit = new ItemKey("a:b", "x".repeat(ItemDataLimits.MAX_ITEM_BYTES), 1);
        ItemKey over = new ItemKey("a:b", "x".repeat(ItemDataLimits.MAX_ITEM_BYTES + 1), 1);
        assertEquals(Reply.TOO_MUCH_DATA, offerStack(alice, 0, over, 1));
        for (int slot = 0; slot < 4; slot++) {
            assertEquals(Reply.DONE, offerStack(alice, slot, limit, 1));
        }
        assertEquals(Reply.TOO_MUCH_DATA, offerStack(alice, 4, limit, 1));
        assertEquals(4, session.offer(alice).lines().size());
        assertEquals(Reply.DONE, offerStack(bob, 4, limit, 1));
    }

    @Test
    void everyChangeClearsReadyAndBlocksIt() {
        start();
        offerStack(bob, 1, PAPER, 8);
        List<Runnable> changes = List.of(
                () -> offerStack(alice, 0, DIAMOND, 32),
                () -> offerOne(alice, 2, DIAMOND, 5),
                () -> session.takeBack(alice, token(alice), 1),
                () -> setCoins(alice, 500),
                () -> session.clearCoins(alice, token(alice)),
                () -> {
                    host.put(alice, 0, DIAMOND, 16);
                    ticks(TradeSession.CHECK_TICKS);
                });
        for (Runnable change : changes) {
            ticks(TradeSession.CHANGE_BLOCK_TICKS);
            assertEquals(Reply.DONE, session.ready(bob, token(bob)));
            assertTrue(session.isReady(bob));
            long revision = session.revision();

            change.run();

            assertEquals(revision + 1, session.revision());
            assertFalse(session.isReady(bob));
            assertEquals(Reply.BLOCKED, session.ready(bob, token(bob)));
        }
    }

    @Test
    void readyOpensAfterSixtyTicks() {
        start();
        offerStack(alice, 0, DIAMOND, 1);
        assertEquals(60, session.readyIn());
        ticks(59);
        assertEquals(1, session.readyIn());
        assertEquals(Reply.BLOCKED, session.ready(bob, token(bob)));
        ticks(1);
        assertEquals(Reply.DONE, session.ready(bob, token(bob)));
        assertEquals(Reply.IGNORED, session.ready(bob, token(bob)));
        assertEquals(Reply.DONE, session.unready(bob, token(bob)));
        assertFalse(session.isReady(bob));
    }

    @Test
    void countdownIsDrawnEverySecond() {
        start();
        offerStack(alice, 0, DIAMOND, 1);
        host.redraws = 0;
        ticks(100);
        assertEquals(3, host.redraws);
    }

    @Test
    void nothingOfferedCannotBeReady() {
        start();
        assertEquals(Reply.NOTHING_OFFERED, session.ready(alice, token(alice)));
        setCoins(bob, 1);
        ticks(TradeSession.CHANGE_BLOCK_TICKS);
        assertEquals(Reply.DONE, session.ready(alice, token(alice)));
    }

    @Test
    void readySeesALoweredStackAtOnce() {
        start();
        offerStack(alice, 0, DIAMOND, 32);
        ticks(TradeSession.CHANGE_BLOCK_TICKS);
        host.put(alice, 0, DIAMOND, 16);
        assertEquals(Reply.CHANGED, session.ready(bob, token(bob)));
        assertFalse(session.isReady(bob));
        assertEquals(16, session.offer(alice).at(0).orElseThrow().count());
    }

    @Test
    void anotherItemInTheSlotRemovesTheLine() {
        start();
        offerStack(alice, 0, DIAMOND, 32);
        host.put(alice, 0, PAPER, 64);
        host.put(alice, 9, DIAMOND, 32);
        ticks(TradeSession.CHECK_TICKS);
        assertTrue(session.offer(alice).isEmpty());
        assertEquals(State.EDITING, session.state());
    }

    @Test
    void changesStayUntilThatViewerIsReady() {
        start();
        offerStack(alice, 0, DIAMOND, 32);
        setCoins(bob, 700);
        Change diamonds = new Change(alice, 0, Optional.of(DIAMOND), 0, 32);
        Change coins = new Change(bob, Change.COINS, Optional.empty(), 0, 700);
        assertEquals(List.of(diamonds, coins), session.changes(bob));
        assertEquals(List.of(coins, diamonds), session.changes(alice));

        ticks(TradeSession.CHANGE_BLOCK_TICKS);
        session.ready(bob, token(bob));
        assertEquals(List.of(), session.changes(bob));
        assertEquals(List.of(coins, diamonds), session.changes(alice));

        host.put(alice, 0, DIAMOND, 16);
        ticks(TradeSession.CHECK_TICKS);
        assertEquals(List.of(new Change(alice, 0, Optional.of(DIAMOND), 32, 16)), session.changes(bob));
        host.put(alice, 0, PAPER, 5);
        offerStack(alice, 0, PAPER, 5);
        assertEquals(List.of(new Change(alice, 0, Optional.of(DIAMOND), 32, 0),
                new Change(alice, 0, Optional.of(PAPER), 0, 5)), session.changes(bob));
    }

    @Test
    void bothReadyFreezesTheTerms() {
        host.taxBps = 500;
        start();
        offerStack(alice, 3, DIAMOND, 32);
        setCoins(alice, 5_000);
        setCoins(bob, 10_019);
        long oldAlice = token(alice);
        long oldBob = token(bob);
        bothReady();
        host.taxBps = 9_000;

        assertEquals(State.CONFIRMING, session.state());
        assertNotEquals(oldAlice, token(alice));
        assertNotEquals(oldBob, token(bob));
        assertEquals(Menu.CONFIRM, session.menu(alice));
        TradeTerms terms = session.terms().orElseThrow();
        assertEquals(session.offer(alice), terms.gives(alice));
        assertEquals(session.offer(alice), terms.gets(bob));
        assertEquals(500, terms.taxOnReceived(alice));
        assertEquals(9_519, terms.coinsReceived(alice));
        assertEquals(250, terms.taxOnReceived(bob));
        assertEquals(4_750, terms.coinsReceived(bob));
        assertEquals(OptionalInt.of(3), terms.gives(alice).takes().getFirst().preferredSlot());
        assertThrows(IllegalArgumentException.class, () -> terms.gives(UUID.randomUUID()));
    }

    @Test
    void confirmOpensAfterTwentyTicksAndCountsOnce() {
        confirming();
        ticks(19);
        assertEquals(1, session.confirmIn(alice));
        assertEquals(Reply.BLOCKED, session.confirm(alice, token(alice)));
        ticks(1);
        assertEquals(Reply.DONE, session.confirm(alice, token(alice)));
        assertEquals(Reply.IGNORED, session.confirm(alice, token(alice)));
        assertTrue(session.hasConfirmed(alice));
        assertEquals(State.CONFIRMING, session.state());
        assertEquals(List.of(), host.exchanges);

        assertEquals(Reply.DONE, session.confirm(bob, token(bob)));
        assertEquals(Reply.IGNORED, session.confirm(bob, token(bob)));
        assertEquals(State.EXCHANGING, session.state());
        assertEquals(1, host.exchanges.size());
        assertEquals(session.terms().orElseThrow(), host.terms);
        assertEquals(Reply.IGNORED, session.back(alice, token(alice)));
    }

    @Test
    void backClearsBothMarksAndTheConfirms() {
        confirming();
        ticks(TradeSession.CONFIRM_BLOCK_TICKS);
        session.confirm(bob, token(bob));
        long oldConfirm = token(bob);
        assertEquals(Reply.DONE, session.back(alice, token(alice)));
        assertEquals(State.EDITING, session.state());
        assertEquals(Optional.empty(), session.terms());
        assertFalse(session.isReady(alice) || session.isReady(bob) || session.hasConfirmed(bob));
        assertEquals(Menu.TRADE, session.menu(bob));
        assertEquals(Reply.IGNORED, session.confirm(bob, oldConfirm));

        bothReady();
        assertFalse(session.hasConfirmed(bob));
        ticks(TradeSession.CONFIRM_BLOCK_TICKS);
        assertEquals(Reply.IGNORED, session.confirm(bob, oldConfirm));
        assertEquals(Reply.DONE, session.confirm(bob, token(bob)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aLoweredStackLeavesTheConfirmMenu(boolean byClick) {
        confirming();
        ticks(TradeSession.CONFIRM_BLOCK_TICKS);
        session.confirm(alice, token(alice));
        host.put(alice, 0, DIAMOND, 10);
        if (byClick) {
            assertEquals(Reply.CHANGED, session.confirm(bob, token(bob)));
        } else {
            ticks(TradeSession.CHECK_TICKS);
        }
        assertEquals(State.EDITING, session.state());
        assertEquals(List.of(), host.exchanges);
        assertEquals(List.of(new Change(alice, 0, Optional.of(DIAMOND), 32, 10)), session.changes(bob));
        assertEquals(Reply.BLOCKED, session.ready(bob, token(bob)));
    }

    @Test
    void staleTokensDoNothing() {
        start();
        offerStack(alice, 0, DIAMOND, 32);
        long oldTrade = token(alice);
        bothReady();
        long confirm = token(alice);
        assertIgnored(oldTrade);
        assertEquals(State.CONFIRMING, session.state());
        session.back(bob, token(bob));
        assertIgnored(oldTrade);
        assertIgnored(confirm);
        assertEquals(State.EDITING, session.state());
        assertEquals(List.of(), host.cancelled);
    }

    @Test
    void clicksNeedTheMenuToBeOpen() {
        start();
        long token = token(alice);
        host.foreignMenu(alice);
        assertEquals(Reply.IGNORED, session.offerStack(alice, token, 0, DIAMOND, 1));
        assertEquals(Reply.IGNORED, session.ready(alice, token));
        assertEquals(Reply.IGNORED, session.cancelClick(alice, token));
        assertEquals(State.EDITING, session.state());
    }

    @Test
    void aReplacedMenuEndsTheTradeInsteadOfMovingOn() {
        start();
        setCoins(alice, 5);
        ticks(TradeSession.CHANGE_BLOCK_TICKS);
        session.ready(alice, token(alice));
        host.foreignMenu(alice);
        assertEquals(Reply.CANCELLED, session.ready(bob, token(bob)));
        assertCancelled(CancelReason.MENU_LOST);
        assertEquals(Presence.OTHER, host.presence(alice, token(alice)));

        restart();
        confirming();
        host.foreignMenu(alice);
        assertEquals(Reply.CANCELLED, session.back(bob, token(bob)));
        assertCancelled(CancelReason.MENU_LOST);

        restart();
        confirming();
        ticks(TradeSession.CONFIRM_BLOCK_TICKS);
        session.confirm(alice, token(alice));
        host.foreignMenu(alice);
        assertEquals(Reply.CANCELLED, session.confirm(bob, token(bob)));
        assertCancelled(CancelReason.MENU_LOST);
        assertEquals(List.of(), host.exchanges);
        assertEquals(Presence.OTHER, host.presence(alice, token(alice)));
    }

    @Test
    void presenceCheckFindsALostMenu() {
        start();
        host.foreignMenu(bob);
        ticks(TradeSession.CHECK_TICKS);
        assertCancelled(CancelReason.MENU_LOST);
        assertEquals(Presence.OTHER, host.presence(bob, token(bob)));
        assertEquals(Presence.INVENTORY, host.presence(alice, token(alice)));
    }

    @Test
    void aMenuThatDoesNotOpenEndsTheTrade() {
        host.blocked.add(alice);
        assertEquals(Reply.CANCELLED, session.join(alice));
        assertCancelled(CancelReason.MENU_LOST);

        for (UUID stuck : List.of(alice, bob)) {
            restart();
            start();
            setCoins(alice, 5);
            ticks(TradeSession.CHANGE_BLOCK_TICKS);
            session.ready(alice, token(alice));
            host.blocked.add(stuck);
            assertEquals(Reply.CANCELLED, session.ready(bob, token(bob)));
            assertCancelled(CancelReason.MENU_LOST);
            assertEquals(Presence.INVENTORY, host.presence(alice, 0));
            assertEquals(Presence.INVENTORY, host.presence(bob, 0));
        }
    }

    @Test
    void aTradeThatEndsWhileAMenuOpensLeavesNoMenuBehind() {
        host.onOpen = () -> session.stop();
        assertEquals(Reply.CANCELLED, session.join(alice));
        assertCancelled(CancelReason.STOPPED);
        assertEquals(Presence.INVENTORY, host.presence(alice, 0));
    }

    @Test
    void cancelClickWorksUntilSettling() {
        exchanging();
        assertEquals(Reply.DONE, session.cancelClick(alice, token(alice)));
        assertEquals(List.of(CancelReason.CLICKED), host.cancelled);
        assertFalse(session.enterSettling(host.exchanges.getFirst()));
    }

    @Test
    void promptTakesBackOnlyTheOwnReady() {
        start();
        setCoins(bob, 5);
        ticks(TradeSession.CHANGE_BLOCK_TICKS);
        session.ready(alice, token(alice));
        assertEquals(Reply.DONE, session.openPrompt(bob, token(bob)));
        assertTrue(session.isReady(alice));
        assertEquals(Menu.PROMPT, session.menu(bob));
        session.openPrompt(alice, token(alice));
        assertFalse(session.isReady(alice));
    }

    @Test
    void promptChecksTheBalance() {
        start();
        session.openPrompt(alice, token(alice));
        assertEquals(Reply.NOT_ENOUGH_COINS, session.submitCoins(alice, token(alice), 101, 100));
        assertEquals(Menu.TRADE, session.menu(alice));
        assertEquals(0, session.offer(alice).coins());
        session.openPrompt(alice, token(alice));
        assertEquals(Reply.NOT_ENOUGH_COINS, session.submitCoins(alice, token(alice), -1, 100));
        session.openPrompt(alice, token(alice));
        assertEquals(Reply.DONE, session.submitCoins(alice, token(alice), 100, 100));
        assertEquals(100, session.offer(alice).coins());
        assertEquals(State.EDITING, session.state());
    }

    @Test
    void escapeFromThePromptReturnsToTheTrade() {
        for (int offset = 0; offset < TradeSession.CHECK_TICKS; offset++) {
            for (int delay = 0; delay < TradeSession.PROMPT_GRACE_TICKS; delay++) {
                restart();
                start();
                ticks(offset);
                session.openPrompt(alice, token(alice));
                long prompt = token(alice);
                host.escape(alice);
                ticks(delay);
                assertEquals(Reply.DONE, session.cancelPrompt(alice, prompt), "offset " + offset + ", delay " + delay);
                assertEquals(Menu.TRADE, session.menu(alice));
                ticks(3 * TradeSession.PROMPT_GRACE_TICKS);
                assertEquals(State.EDITING, session.state());
            }
        }
    }

    @Test
    void aPromptThatNeverAnswersEndsTheTrade() {
        start();
        session.openPrompt(alice, token(alice));
        host.escape(alice);
        ticks(TradeSession.CHECK_TICKS + TradeSession.PROMPT_GRACE_TICKS - 1);
        assertEquals(State.EDITING, session.state());
        ticks(1);
        assertCancelled(CancelReason.MENU_LOST);
    }

    @Test
    void anotherMenuInsteadOfThePromptEndsTheTradeAtOnce() {
        start();
        session.openPrompt(alice, token(alice));
        host.foreignMenu(alice);
        ticks(TradeSession.CHECK_TICKS);
        assertCancelled(CancelReason.MENU_LOST);
    }

    @Test
    void aLatePromptAnswerDoesNothing() {
        start();
        session.openPrompt(alice, token(alice));
        long prompt = token(alice);
        host.escape(alice);
        session.cancelPrompt(alice, prompt);
        assertStalePrompt(prompt);
        session.openPrompt(alice, token(alice));
        assertStalePrompt(prompt);
        assertEquals(Menu.PROMPT, session.menu(alice));

        long second = token(alice);
        session.cancel(bob);
        assertStalePrompt(second);
        assertEquals(1, host.cancelled.size());
    }

    @ParameterizedTest
    @EnumSource(Ending.class)
    void everyEndingBeforeSettlingCancelsOnce(Ending ending) {
        start();
        end(ending);
        assertEquals(State.CLOSED, session.state());
        assertEquals(1, host.cancelled.size());
        assertEquals(1, host.released);

        restart();
        confirming();
        end(ending);
        end(ending);
        assertEquals(1, host.cancelled.size());
        assertEquals(1, host.released);

        restart();
        exchanging();
        UUID id = host.exchanges.getFirst();
        end(ending);
        assertEquals(1, host.cancelled.size());
        assertEquals(0, host.released, "both stay locked until the result is in");
        assertFalse(session.enterSettling(id));
        assertEquals(Next.ALREADY_CANCELLED, session.result(id, moved(Outcome.NOTHING_MOVED, Cause.GATE)));
        assertEquals(1, host.released);
        assertEquals(Next.IGNORED, session.result(id, moved(Outcome.NOTHING_MOVED, Cause.GATE)));
        assertEquals(1, host.cancelled.size());
        assertEquals(1, host.released);
    }

    @ParameterizedTest
    @EnumSource(Outcome.class)
    void nothingCancelsWhileSettling(Outcome outcome) {
        for (Ending ending : Ending.values()) {
            restart();
            exchanging();
            UUID id = host.exchanges.getFirst();
            assertTrue(session.enterSettling(id));
            assertFalse(session.enterSettling(id));
            assertEquals(Reply.IGNORED, session.cancelClick(bob, token(bob)));

            end(ending);
            ticks(100);
            assertEquals(Reply.TOO_LATE, session.cancel(bob));
            assertEquals(State.SETTLING, session.state());
            assertEquals(0, host.released);

            Cause cause = outcome == Outcome.DONE ? Cause.NONE : Cause.FAILED;
            assertEquals(Next.CLOSED, session.result(id, moved(outcome, cause)));
            assertEquals(State.CLOSED, session.state());
            assertEquals(1, host.released);
            assertEquals(List.of(), host.cancelled);
        }
    }

    @Test
    void settlingIsDrawnOnceAfterTheItemsAreTaken() {
        exchanging();
        host.redraws = 0;
        session.enterSettling(host.exchanges.getFirst());
        assertEquals(0, host.redraws);
        ticks(50);
        assertEquals(1, host.redraws);
    }

    @Test
    void settlingNeedsEverythingInPlace() {
        exchanging();
        UUID id = host.exchanges.getFirst();
        assertFalse(session.enterSettling(UUID.randomUUID()));
        host.notAllowed.add(alice);
        assertFalse(session.enterSettling(id));
        host.notAllowed.clear();
        host.put(alice, 0, DIAMOND, 31);
        assertFalse(session.enterSettling(id));
        host.put(alice, 0, DIAMOND, 32);
        assertEquals(State.EXCHANGING, session.state());
        assertTrue(session.enterSettling(id));

        restart();
        exchanging();
        host.foreignMenu(bob);
        assertFalse(session.enterSettling(host.exchanges.getFirst()));
    }

    @ParameterizedTest
    @EnumSource(value = Cause.class, names = {"REJECTED", "IN_PROGRESS", "BUSY", "ITEMS_MISSING"})
    void aRefusalReturnsToTheOffers(Cause cause) {
        exchanging();
        UUID old = host.exchanges.getFirst();
        assertEquals(Next.EDITING, session.result(old, moved(Outcome.NOTHING_MOVED, cause)));
        assertEquals(State.EDITING, session.state());
        assertFalse(session.isReady(alice) || session.hasConfirmed(alice));
        assertEquals(0, host.released);

        bothReady();
        ticks(TradeSession.CONFIRM_BLOCK_TICKS);
        session.confirm(alice, token(alice));
        session.confirm(bob, token(bob));
        assertEquals(2, host.exchanges.size());
        assertFalse(session.enterSettling(old));
        assertEquals(Next.IGNORED, session.result(old, moved(Outcome.DONE, Cause.NONE)));
        assertEquals(State.EXCHANGING, session.state());
        assertTrue(session.enterSettling(host.exchanges.getLast()));
    }

    @Test
    void aRefusalWithoutBothMenusCloses() {
        exchanging();
        session.enterSettling(host.exchanges.getFirst());
        host.escape(alice);
        assertEquals(Next.CLOSED, session.result(host.exchanges.getFirst(), moved(Outcome.NOTHING_MOVED, Cause.ITEMS_MISSING)));
        assertEquals(List.of(), host.cancelled);
        assertEquals(1, host.released);
        assertEquals(Presence.INVENTORY, host.presence(bob, token(bob)));
    }

    @ParameterizedTest
    @EnumSource(value = Cause.class, names = {"GATE", "PERSIST_FAILED", "UNAVAILABLE", "FAILED"})
    void aFailureCloses(Cause cause) {
        exchanging();
        assertEquals(Next.CLOSED, session.result(host.exchanges.getFirst(), moved(Outcome.NOTHING_MOVED, cause)));
        assertEquals(1, host.released);
    }

    @Test
    void aResultDuringTheStartOfTheExchangeCounts() {
        confirming();
        ticks(TradeSession.CONFIRM_BLOCK_TICKS);
        session.confirm(alice, token(alice));
        host.answerAtOnce = moved(Outcome.NOTHING_MOVED, Cause.IN_PROGRESS);
        assertEquals(Reply.DONE, session.confirm(bob, token(bob)));
        assertEquals(State.EDITING, session.state());
        assertEquals(Menu.TRADE, session.menu(alice));
    }

    private void assertIgnored(long token) {
        assertEquals(Reply.IGNORED, session.offerStack(alice, token, 1, PAPER, 1));
        assertEquals(Reply.IGNORED, session.ready(alice, token));
        assertEquals(Reply.IGNORED, session.confirm(alice, token));
        assertEquals(Reply.IGNORED, session.back(alice, token));
        assertEquals(Reply.IGNORED, session.cancelClick(alice, token));
        assertEquals(Reply.IGNORED, session.openPrompt(alice, token));
        session.closed(alice, token);
    }

    private void assertStalePrompt(long token) {
        State state = session.state();
        int opened = host.opened;
        long coins = session.offer(alice).coins();
        assertEquals(Reply.IGNORED, session.submitCoins(alice, token, 50, 100));
        assertEquals(Reply.IGNORED, session.cancelPrompt(alice, token));
        assertEquals(state, session.state());
        assertEquals(opened, host.opened);
        assertEquals(coins, session.offer(alice).coins());
    }

    private void assertCancelled(CancelReason reason) {
        assertEquals(State.CLOSED, session.state());
        assertEquals(List.of(reason), host.cancelled);
        assertEquals(1, host.released);
    }

    private void end(Ending ending) {
        switch (ending) {
            case CLOSE_MENU -> host.escape(alice);
            case COMMAND -> session.cancel(alice);
            case DISCONNECT -> session.disconnected(alice);
            case NOT_ALLOWED -> {
                host.notAllowed.add(alice);
                ticks(TradeSession.CHECK_TICKS);
            }
            case STOP -> session.stop();
        }
    }

    private static ExchangeResult<String> moved(Outcome outcome, Cause cause) {
        return new ExchangeResult<>(outcome, cause, Optional.empty(), outcome == Outcome.DONE, List.of(), List.of());
    }

    private TradeSession newSession(FakeHost host, int places) {
        TradeSession created = new TradeSession(alice, bob, places, OPEN_TICKS, host);
        host.session = created;
        return created;
    }

    private void restart() {
        create();
    }

    private void start() {
        session.join(bob);
        session.join(alice);
        assertEquals(State.EDITING, session.state());
    }

    private void confirming() {
        start();
        offerStack(alice, 0, DIAMOND, 32);
        bothReady();
        assertEquals(State.CONFIRMING, session.state());
    }

    private void exchanging() {
        confirming();
        ticks(TradeSession.CONFIRM_BLOCK_TICKS);
        session.confirm(alice, token(alice));
        session.confirm(bob, token(bob));
        assertEquals(State.EXCHANGING, session.state());
    }

    private void bothReady() {
        ticks(TradeSession.CHANGE_BLOCK_TICKS);
        assertEquals(Reply.DONE, session.ready(alice, token(alice)));
        assertEquals(Reply.DONE, session.ready(bob, token(bob)));
    }

    private Reply offerStack(UUID player, int slot, ItemKey item, int count) {
        host.put(player, slot, item, count);
        return session.offerStack(player, token(player), slot, item, count);
    }

    private Reply offerOne(UUID player, int slot, ItemKey item, int count) {
        host.put(player, slot, item, count);
        return session.offerOne(player, token(player), slot, item, count);
    }

    private void setCoins(UUID player, long amount) {
        session.openPrompt(player, token(player));
        assertEquals(Reply.DONE, session.submitCoins(player, token(player), amount, amount));
    }

    private void ticks(int count) {
        for (int i = 0; i < count; i++) {
            session.tick();
        }
    }

    private long token(UUID player) {
        return host.lastToken.getOrDefault(player, 0L);
    }

    /** Like the game: opening a menu first closes the old one, and that menu reports it with its own token. */
    private static final class FakeHost implements TradeSession.Host {
        private static final long NO_MENU = 0;
        private static final long FOREIGN = -1;

        private record Slot(UUID player, int slot) {}

        private record Stack(ItemKey item, int count) {}

        private final Map<UUID, Long> current = new HashMap<>();
        private final Map<UUID, Menu> kind = new HashMap<>();
        private final Map<UUID, Long> lastToken = new HashMap<>();
        private final Map<Slot, Stack> inventory = new HashMap<>();
        private final Set<UUID> blocked = new HashSet<>();
        private final Set<UUID> notAllowed = new HashSet<>();
        private final List<CancelReason> cancelled = new ArrayList<>();
        private final List<UUID> exchanges = new ArrayList<>();
        private TradeSession session;
        private TradeTerms terms;
        private ExchangeResult<?> answerAtOnce;
        private Runnable onOpen = () -> {};
        private int taxBps;
        private int redraws;
        private int released;
        private int opened;

        private void put(UUID player, int slot, ItemKey item, int count) {
            inventory.put(new Slot(player, slot), new Stack(item, count));
        }

        private void escape(UUID player) {
            leave(player, NO_MENU);
        }

        /** Another mod swaps the menu without a word to the trade. */
        private void foreignMenu(UUID player) {
            current.put(player, FOREIGN);
        }

        private void leave(UUID player, long next) {
            long old = current.getOrDefault(player, NO_MENU);
            current.put(player, next);
            if (old > 0 && kind.get(player) != Menu.PROMPT) {
                session.closed(player, old);
            }
        }

        @Override
        public void open(UUID player, Menu menu, long token) {
            opened++;
            leave(player, NO_MENU);
            if (blocked.contains(player)) {
                return;
            }
            current.put(player, token);
            kind.put(player, menu);
            lastToken.put(player, token);
            onOpen.run();
        }

        @Override
        public Presence presence(UUID player, long token) {
            long open = current.getOrDefault(player, NO_MENU);
            return open == NO_MENU ? Presence.INVENTORY : open == token ? Presence.EXPECTED : Presence.OTHER;
        }

        @Override
        public void close(UUID player, long token) {
            if (current.getOrDefault(player, NO_MENU) == token) {
                leave(player, NO_MENU);
            }
        }

        @Override
        public boolean allowed(UUID player) {
            return !notAllowed.contains(player);
        }

        @Override
        public int available(UUID player, TradeOffer.Line line) {
            Stack stack = inventory.get(new Slot(player, line.slot()));
            return stack != null && stack.item().equals(line.item()) ? stack.count() : 0;
        }

        @Override
        public int taxBps() {
            return taxBps;
        }

        @Override
        public void redraw() {
            redraws++;
        }

        @Override
        public void exchange(UUID exchangeId, TradeTerms terms) {
            exchanges.add(exchangeId);
            this.terms = terms;
            if (answerAtOnce != null) {
                session.result(exchangeId, answerAtOnce);
            }
        }

        @Override
        public void cancelled(CancelReason reason) {
            cancelled.add(reason);
        }

        @Override
        public void released() {
            released++;
        }
    }
}

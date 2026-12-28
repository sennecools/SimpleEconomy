package com.simpleeconomy.games;

import com.simpleeconomy.games.FourBoard.Cell;
import com.simpleeconomy.games.FourBoard.Piece;
import com.simpleeconomy.games.FourSession.Countdown;
import com.simpleeconomy.games.FourSession.Event;
import com.simpleeconomy.games.FourSession.Outcome;
import com.simpleeconomy.games.FourSession.Refund;
import com.simpleeconomy.games.FourSession.Settle;
import com.simpleeconomy.games.FourSession.Start;
import com.simpleeconomy.games.FourSession.State;
import com.simpleeconomy.games.FourSession.Write;
import com.simpleeconomy.games.RoundResult.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FourSessionTest {

    private static final String DRAWN_GAME = "532315310141250566206042303423260411544566";
    private static final String WON_ON_THE_LAST_CELL = "416210144241363310466123232265505465550003";
    private static final long STAKE = 100;

    private final UUID round = UUID.randomUUID();
    private final UUID red = UUID.randomUUID();
    private final UUID gold = UUID.randomUUID();
    private final Set<UUID> online = new HashSet<>(List.of(red, gold));
    private final FourSession.Rules rules = new FourSession.Rules(600, 200, 600);
    private FourSession session;

    @ParameterizedTest
    @ValueSource(longs = {0, STAKE})
    void theStarterIsDrawnAndPlaysRed(long stake) {
        Set<UUID> starters = new HashSet<>();
        Random random = new Random(1);
        for (int i = 0; i < 50; i++) {
            session = FourSession.create(round, red, gold, stake, rules, random);
            List<Event> events = session.start();
            if (stake > 0) {
                Start start = assertInstanceOf(Start.class, events.getFirst());
                assertEquals(session.player(Piece.RED), start.first());
                assertEquals(session.player(Piece.GOLD), start.second());
                events = answer(start, saved(RoundState.RUNNING, 0, OptionalInt.empty(), Optional.empty()));
            }
            assertEquals(List.of(new FourSession.TurnStarted(session.player(Piece.RED))), events);
            assertEquals(Piece.RED, session.turn());
            starters.add(session.player(Piece.RED));
        }
        assertEquals(Set.of(red, gold), starters);
    }

    @Test
    void aMoveOnTheLastTickCounts() {
        startFree();
        tick(599);
        assertEquals(1, session.ticksLeft());
        assertEquals(List.of(new FourSession.Moved(Piece.RED, new Cell(3, 5)), new FourSession.TurnStarted(gold)), session.drop(red, 3));
        assertEquals(600, session.ticksLeft());
    }

    @Test
    void oneTickLaterIsALoss() {
        startFree();
        tick(599);
        assertEquals(List.of(new FourSession.Finished()), tick(1));
        assertEquals(new Outcome(Optional.of(Piece.GOLD), EndReason.OUT_OF_TIME), session.outcome().orElseThrow());
        assertEquals(List.of(), session.drop(red, 3));
        assertEquals(Optional.empty(), session.board().last());
    }

    @Test
    void theWarningStartsAtExactlyTenSeconds() {
        startFree();
        assertEquals(List.of(), tick(399));
        assertFalse(session.warning());

        Countdown first = new Countdown(red, 10, true);
        assertEquals(List.of(first), tick(1));
        assertEquals(200, session.ticksLeft());
        assertTrue(session.warning());

        List<Event> rest = tick(199);
        assertEquals(List.of(9, 8, 7, 6, 5, 4, 3, 2, 1), rest.stream().map(event -> ((Countdown) event).seconds()).toList());
        assertTrue(first.sound());
        assertEquals(List.of(3, 2, 1), rest.stream().map(Countdown.class::cast).filter(Countdown::sound).map(Countdown::seconds).toList());
        assertTrue(rest.stream().noneMatch(event -> ((Countdown) event).first()));
    }

    @Test
    void clicksInTheFirstTenTicksOfATurnAreIgnored() {
        startFree();
        tick(9);
        assertEquals(List.of(), session.drop(red, 3));
        tick(1);
        assertFalse(session.drop(red, 3).isEmpty());

        tick(9);
        assertEquals(List.of(), session.drop(gold, 3));
        tick(1);
        assertFalse(session.drop(gold, 3).isEmpty());
    }

    @Test
    void aDoubleClickPlacesOnePiece() {
        startFree();
        tick(10);
        assertFalse(session.drop(red, 3).isEmpty());
        assertEquals(List.of(), session.drop(red, 3));
        assertEquals(OptionalInt.of(4), session.board().landingRow(3));
        assertEquals(Piece.GOLD, session.turn());
    }

    @Test
    void movesOutOfTurnFromStrangersOrInAFullColumnAreIgnored() {
        startFree();
        tick(10);
        assertEquals(List.of(), session.drop(gold, 3));
        assertEquals(List.of(), session.drop(UUID.randomUUID(), 3));
        play("333333");
        tick(10);
        assertEquals(List.of(), session.drop(red, 3));
        assertEquals(Piece.RED, session.turn());
        assertFalse(session.drop(red, 4).isEmpty());
    }

    @Test
    void offlineInYourOwnTurnUsesGraceBeforeTheClock() {
        startFree();
        tick(50);
        online.remove(red);
        assertEquals(List.of(new FourSession.ConnectionChanged(red, false)), tick(600));
        assertEquals(550, session.ticksLeft());
        assertEquals(0, session.graceLeft(Piece.RED));

        tick(549);
        assertEquals(State.PLAYING, session.state());
        tick(1);
        assertEquals(EndReason.OUT_OF_TIME, session.outcome().orElseThrow().reason());
    }

    @Test
    void offlineInTheOthersTurnCostsNothing() {
        startFree();
        online.remove(gold);
        tick(100);
        assertEquals(500, session.ticksLeft());
        assertEquals(600, session.graceLeft(Piece.GOLD));
        assertFalse(session.connected(Piece.GOLD));

        session.drop(red, 0);
        tick(30);
        assertEquals(600, session.ticksLeft());
        assertEquals(570, session.graceLeft(Piece.GOLD));
    }

    @Test
    void theGraceIsOneBudgetPerGame() {
        startFree();
        online.remove(red);
        tick(400);
        online.add(red);
        assertEquals(List.of(new FourSession.ConnectionChanged(red, true)), tick(10));
        assertEquals(200, session.graceLeft(Piece.RED));
        assertEquals(590, session.ticksLeft());

        play("01");
        online.remove(red);
        tick(300);
        assertEquals(0, session.graceLeft(Piece.RED));
        assertEquals(500, session.ticksLeft());
        assertEquals(600, session.graceLeft(Piece.GOLD));
    }

    @Test
    void whenBothAreOfflineOnlyTheOneToMoveUsesGrace() {
        startFree();
        online.clear();
        tick(100);
        assertEquals(500, session.graceLeft(Piece.RED));
        assertEquals(600, session.graceLeft(Piece.GOLD));
        tick(500 + 600);
        assertEquals(new Outcome(Optional.of(Piece.GOLD), EndReason.OUT_OF_TIME), session.outcome().orElseThrow());
    }

    @Test
    void theWarningIsNotRepeatedWhileTheClockStandsStill() {
        startFree();
        tick(400);
        online.remove(red);
        assertEquals(List.of(new FourSession.ConnectionChanged(red, false)), tick(300));
        assertEquals(200, session.ticksLeft());
    }

    @ParameterizedTest
    @ValueSource(ints = {10, 100})
    void aSecondClickInTimeGivesUp(int ticks) {
        startFree();
        assertEquals(List.of(), session.giveUp(red));
        assertTrue(session.giveUpArmed(Piece.RED));
        assertFalse(session.giveUpArmed(Piece.GOLD));
        tick(ticks);
        assertEquals(List.of(new FourSession.Finished()), session.giveUp(red));
        assertEquals(new Outcome(Optional.of(Piece.GOLD), EndReason.GAVE_UP), session.outcome().orElseThrow());
    }

    @Test
    void anEarlySecondClickIsIgnoredAndDoesNotRestartTheTime() {
        startFree();
        session.giveUp(red);
        tick(9);
        assertEquals(List.of(), session.giveUp(red));
        assertEquals(State.PLAYING, session.state());
        tick(1);
        assertFalse(session.giveUp(red).isEmpty());
    }

    @Test
    void aLateSecondClickIsAFirstClickAgain() {
        startFree();
        session.giveUp(red);
        tick(101);
        assertFalse(session.giveUpArmed(Piece.RED));
        assertEquals(List.of(), session.giveUp(red));
        assertEquals(State.PLAYING, session.state());
        tick(10);
        assertFalse(session.giveUp(red).isEmpty());
    }

    @Test
    void thePlayerWhoWaitsCanGiveUpToo() {
        startFree();
        session.giveUp(gold);
        tick(10);
        assertEquals(List.of(), session.giveUp(red));
        assertFalse(session.giveUp(gold).isEmpty());
        assertEquals(Optional.of(Piece.RED), session.outcome().orElseThrow().winner());
    }

    @Test
    void aWinOnTheLastCellIsNotADraw() {
        startFree();
        play(WON_ON_THE_LAST_CELL);
        assertTrue(session.board().full());
        assertEquals(new Outcome(Optional.of(Piece.GOLD), EndReason.FINISHED), session.outcome().orElseThrow());
    }

    @Test
    void aFullBoardWithoutALineIsADraw() {
        startFree();
        play(DRAWN_GAME);
        assertEquals(new Outcome(Optional.empty(), EndReason.DRAW), session.outcome().orElseThrow());
    }

    @Test
    void aFreeGameNeverAsksForAWrite() {
        startFree();
        List<Event> events = play("0101010");
        assertTrue(events.stream().noneMatch(Write.class::isInstance));
        assertEquals(State.DONE, session.state());
        assertEquals(0, session.prize());
        assertEquals(OptionalLong.empty(), session.received(Piece.RED));
    }

    @Test
    void aFinishedGameIsForgottenAfterAMinute() {
        startFree();
        play("0101010");
        assertFalse(session.busy());
        tick(1_199);
        assertFalse(session.over());
        tick(1);
        assertTrue(session.over());
    }

    @Test
    void aPaidGameWaitsForItsStakes() {
        session = new FourSession(round, red, gold, STAKE, rules);
        Start start = (Start) session.start().getFirst();
        assertTrue(session.busy());
        tick(100);
        assertEquals(List.of(), session.drop(red, 3));
        assertEquals(State.STARTING, session.state());

        answer(start, saved(RoundState.RUNNING, 500, OptionalInt.empty(), Optional.empty()));
        assertEquals(State.PLAYING, session.state());
        assertEquals(600, session.ticksLeft());
        assertEquals(190, session.prize());
        assertThrows(IllegalStateException.class, session::start);
    }

    @Test
    void theFeeNeverExceedsOneStake() {
        startPaid(10_000);
        assertEquals(STAKE, session.prize());
    }

    @Test
    void aPaidWinShowsTheBoardAtOnceAndTheCoinsAfterTheAnswer() {
        startPaid(0);
        Settle settle = (Settle) play("0101010").getLast();
        assertEquals(OptionalInt.of(1), settle.winnerSeat());
        assertEquals(EndReason.FINISHED, settle.reason());
        assertEquals(State.SETTLING, session.state());
        assertEquals(4, session.board().winningCells().size());
        assertEquals(OptionalLong.empty(), session.received(Piece.RED));
        assertEquals(List.of(), session.giveUp(gold));

        assertEquals(List.of(new FourSession.Finished()), answer(settle, settled(1, EndReason.FINISHED)));
        assertEquals(State.DONE, session.state());
        assertEquals(OptionalLong.of(200), session.received(Piece.RED));
        assertEquals(OptionalLong.of(0), session.received(Piece.GOLD));
    }

    @Test
    void aPaidDrawGivesBothStakesBack() {
        startPaid(500);
        Settle settle = (Settle) play(DRAWN_GAME).getLast();
        assertEquals(OptionalInt.empty(), settle.winnerSeat());
        assertEquals(EndReason.DRAW, settle.reason());

        answer(settle, saved(RoundState.REFUNDED, 500, OptionalInt.empty(), Optional.of(EndReason.DRAW)));
        assertEquals(new Outcome(Optional.empty(), EndReason.DRAW), session.outcome().orElseThrow());
        assertEquals(OptionalLong.of(STAKE), session.received(Piece.RED));
        assertEquals(OptionalLong.of(STAKE), session.received(Piece.GOLD));
    }

    @Test
    void aFailedSettleBecomesARefund() {
        startPaid(0);
        Write settle = (Write) play("0101010").getLast();
        Refund refund = (Refund) answer(settle, failed(Status.FAILED)).getFirst();
        assertEquals(EndReason.NOT_SAVED, refund.reason());
        assertEquals(State.SETTLING, session.state());

        answer(refund, saved(RoundState.REFUNDED, 0, OptionalInt.empty(), Optional.of(EndReason.NOT_SAVED)));
        assertEquals(new Outcome(Optional.empty(), EndReason.NOT_SAVED), session.outcome().orElseThrow());
        assertEquals(OptionalLong.of(STAKE), session.received(Piece.GOLD));
    }

    @Test
    void aRefundThatFindsASavedSettleShowsTheWin() {
        startPaid(0);
        Write settle = (Write) play("0101010").getLast();
        Write refund = (Write) answer(settle, failed(Status.FAILED)).getFirst();
        assertEquals(List.of(new FourSession.Finished()), answer(refund, settled(1, EndReason.FINISHED)));
        assertEquals(new Outcome(Optional.of(Piece.RED), EndReason.FINISHED), session.outcome().orElseThrow());
        assertEquals(OptionalLong.of(200), session.received(Piece.RED));
    }

    @Test
    void aFailedRefundHalts() {
        startPaid(0);
        Write settle = (Write) play("0101010").getLast();
        Write refund = (Write) answer(settle, failed(Status.BUSY)).getFirst();
        assertEquals(List.of(new FourSession.Halted()), answer(refund, failed(Status.FAILED)));
        assertEquals(State.HALTED, session.state());
        assertFalse(session.busy());
        assertFalse(session.over());
    }

    @Test
    void unavailableStorageHaltsAtOnce() {
        startPaid(0);
        Write settle = (Write) play("0101010").getLast();
        assertEquals(List.of(new FourSession.Halted()), answer(settle, failed(Status.UNAVAILABLE)));

        session = new FourSession(round, red, gold, STAKE, rules);
        Write refund = (Write) answer((Write) session.start().getFirst(), failed(Status.FAILED)).getFirst();
        assertEquals(List.of(new FourSession.Halted()), answer(refund, failed(Status.UNAVAILABLE)));
    }

    @ParameterizedTest
    @EnumSource(value = Status.class, names = {"SUCCESS", "FAILED"}, mode = EnumSource.Mode.EXCLUDE)
    void aRefusedStartTakesNothing(Status status) {
        session = new FourSession(round, red, gold, STAKE, rules);
        Write start = (Write) session.start().getFirst();
        RoundResult refusal = new RoundResult(status, Optional.empty(), Optional.of(gold));
        assertEquals(List.of(new FourSession.NotStarted(status, Optional.of(gold), false)), answer(start, refusal));
        assertEquals(State.CANCELLED, session.state());
        assertFalse(session.busy());
        assertTrue(session.over());
    }

    @Test
    void anUncertainStartIsRefundedAndNeverPlayed() {
        session = new FourSession(round, red, gold, STAKE, rules);
        Write refund = (Write) answer((Write) session.start().getFirst(), failed(Status.FAILED)).getFirst();
        assertInstanceOf(Refund.class, refund);
        assertTrue(session.busy());
        assertEquals(List.of(new FourSession.NotStarted(Status.FAILED, Optional.empty(), false)),
                answer(refund, failed(Status.NOT_FOUND)));

        session = new FourSession(round, red, gold, STAKE, rules);
        refund = (Write) answer((Write) session.start().getFirst(), failed(Status.FAILED)).getFirst();
        assertEquals(List.of(new FourSession.NotStarted(Status.FAILED, Optional.empty(), true)),
                answer(refund, saved(RoundState.REFUNDED, 0, OptionalInt.empty(), Optional.of(EndReason.NOT_SAVED))));
        assertEquals(State.CANCELLED, session.state());
    }

    @Test
    void lateRepeatedAndForeignAnswersChangeNothing() {
        session = new FourSession(round, red, gold, STAKE, rules);
        Write start = (Write) session.start().getFirst();
        RoundResult running = saved(RoundState.RUNNING, 0, OptionalInt.empty(), Optional.empty());
        assertEquals(List.of(), session.answer(UUID.randomUUID(), start.operation(), running));
        assertEquals(List.of(), session.answer(round, start.operation() + 1, running));
        assertEquals(State.STARTING, session.state());

        answer(start, running);
        assertEquals(List.of(), answer(start, failed(Status.FAILED)));
        assertEquals(State.PLAYING, session.state());

        Write settle = (Write) play("0101010").getLast();
        assertEquals(List.of(), answer(start, settled(2, EndReason.FINISHED)));
        assertEquals(State.SETTLING, session.state());
        answer(settle, settled(1, EndReason.FINISHED));
        assertEquals(List.of(), answer(settle, failed(Status.UNAVAILABLE)));
        assertEquals(State.DONE, session.state());
    }

    private void startFree() {
        session = new FourSession(round, red, gold, 0, rules);
        session.start();
    }

    private void startPaid(int feeBps) {
        session = new FourSession(round, red, gold, STAKE, rules);
        answer((Write) session.start().getFirst(), saved(RoundState.RUNNING, feeBps, OptionalInt.empty(), Optional.empty()));
    }

    private List<Event> tick(int times) {
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < times; i++) {
            events.addAll(session.tick(online::contains));
        }
        return events;
    }

    /** Waits out the guard before each move and returns what the last move did. */
    private List<Event> play(String columns) {
        List<Event> events = List.of();
        for (char column : columns.toCharArray()) {
            tick(FourSession.GUARD_TICKS);
            events = session.drop(session.player(session.turn()), column - '0');
            assertFalse(events.isEmpty());
        }
        return events;
    }

    private List<Event> answer(Write write, RoundResult result) {
        return session.answer(write.round(), write.operation(), result);
    }

    private static RoundResult failed(Status status) {
        return new RoundResult(status, Optional.empty(), Optional.empty());
    }

    private RoundResult settled(int winnerSeat, EndReason reason) {
        return saved(RoundState.SETTLED, 0, OptionalInt.of(winnerSeat), Optional.of(reason));
    }

    private RoundResult saved(RoundState state, int feeBps, OptionalInt result, Optional<EndReason> reason) {
        List<Seat> seats = List.of(seat(red, 1, state, result, reason), seat(gold, 2, state, result, reason));
        return new RoundResult(Status.SUCCESS,
                Optional.of(new Round(round, Game.CONNECT_FOUR, state, feeBps, 0, result, reason, seats)), Optional.empty());
    }

    private static Seat seat(UUID player, int number, RoundState state, OptionalInt result, Optional<EndReason> reason) {
        SeatState seat = switch (state) {
            case OPEN, RUNNING -> SeatState.HELD;
            case REFUNDED -> SeatState.REFUNDED;
            case SETTLED -> result.getAsInt() == number ? SeatState.PAID : SeatState.LOST;
        };
        return new Seat(player, number, number, STAKE, seat, seat == SeatState.PAID ? 2 * STAKE : 0, reason);
    }
}

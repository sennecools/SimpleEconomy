package com.simpleeconomy.games;

import com.simpleeconomy.games.RaceSession.Ended;
import com.simpleeconomy.games.RaceSession.Enter;
import com.simpleeconomy.games.RaceSession.Entered;
import com.simpleeconomy.games.RaceSession.Event;
import com.simpleeconomy.games.RaceSession.Finish;
import com.simpleeconomy.games.RaceSession.Halted;
import com.simpleeconomy.games.RaceSession.Leave;
import com.simpleeconomy.games.RaceSession.Lock;
import com.simpleeconomy.games.RaceSession.Opened;
import com.simpleeconomy.games.RaceSession.Read;
import com.simpleeconomy.games.RaceSession.Redraw;
import com.simpleeconomy.games.RaceSession.Refund;
import com.simpleeconomy.games.RaceSession.Refused;
import com.simpleeconomy.games.RaceSession.Settle;
import com.simpleeconomy.games.RaceSession.Started;
import com.simpleeconomy.games.RaceSession.State;
import com.simpleeconomy.games.RaceSession.TakenBack;
import com.simpleeconomy.games.RaceSession.Times;
import com.simpleeconomy.games.RaceSession.Write;
import com.simpleeconomy.games.RoundResult.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.random.RandomGenerator;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RaceSessionTest {

    private static final int JOIN = 800;
    private static final int RACE = 240;
    private static final UUID ANN = new UUID(0, 1);
    private static final UUID BOB = new UUID(0, 2);
    private static final UUID CAS = new UUID(0, 3);

    private final Store store = new Store();
    private Times times = new Times(JOIN, RACE);
    private RaceSession race = session(2, false);

    @Test
    void theFirstSavedStakeStartsTheClock() {
        Write open = only(race.enter(ANN, Optional.empty(), 1, 100));
        assertEquals(State.IDLE, race.state());
        assertTrue(race.waiting(ANN));
        List<Event> events = commit(open);
        UUID round = race.round().orElseThrow();
        assertEquals(List.of(new Entered(round, race.seat(ANN).orElseThrow(), 100), new Opened(round)), events);
        assertEquals(State.JOINING, race.state());
        assertEquals(JOIN, race.ticksLeft());
        assertTrue(writes(ticks(JOIN - 1)).isEmpty());
        assertEquals(1, race.ticksLeft());
        assertTrue(only(race.tick()) instanceof Lock);
        assertEquals(State.LOCKING, race.state());
    }

    @Test
    void aDoubleClickNeverAddsASecondStake() {
        Write open = only(race.enter(ANN, Optional.empty(), 1, 100));
        assertEquals(List.of(), race.enter(ANN, Optional.empty(), 1, 100));
        commit(open);
        UUID round = race.round().orElseThrow();
        ticks(9);
        assertEquals(List.of(), race.enter(ANN, Optional.of(round), 1, 100));
        assertEquals(List.of(), race.takeBack(ANN, round));
        race.tick();
        List<Event> added = commit(only(race.enter(ANN, Optional.of(round), 1, 50)));
        assertEquals(List.of(new Entered(round, race.seat(ANN).orElseThrow(), 50)), added);
        assertEquals(150, race.seat(ANN).orElseThrow().stake());
    }

    @Test
    void aTakeBackDuringAPendingStakeDoesNothing() {
        UUID round = joined(ANN, 1);
        Write more = only(race.enter(ANN, Optional.of(round), 1, 50));
        assertEquals(List.of(), race.takeBack(ANN, round));
        commit(more);
        ticks(10);
        Write back = only(race.takeBack(ANN, round));
        assertTrue(race.waiting(ANN));
        assertEquals(List.of(), race.enter(ANN, Optional.of(round), 1, 50));
        assertEquals(List.of(), race.takeBack(ANN, round));
        assertEquals(List.of(), race.left(ANN));
        TakenBack taken = (TakenBack) commit(back).getFirst();
        assertEquals(150, taken.seat().stake());
        assertEquals(Optional.of(EndReason.TOOK_BACK), taken.seat().reason());
    }

    @Test
    void switchingRoundsHoldsTheButtons() {
        race.hold(ANN);
        ticks(9);
        assertEquals(List.of(), race.enter(ANN, Optional.empty(), 1, 100));
        race.tick();
        assertTrue(only(race.enter(ANN, Optional.empty(), 1, 100)) instanceof Enter);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 20})
    void leavingWithAPendingStakeTakesItBackBeforeTheLock(int ticksBeforeAnswer) {
        UUID round = joined(ANN, 1);
        joined(BOB, 2);
        ticks(race.ticksLeft() - 10);
        Write entry = only(race.enter(CAS, Optional.of(round), 3, 100));
        assertEquals(List.of(), race.left(CAS));
        assertEquals(List.of(), writes(ticks(ticksBeforeAnswer)));
        assertEquals(ticksBeforeAnswer < 10 ? State.JOINING : State.CLOSING, race.state());

        List<Event> answer = commit(entry);
        Leave leave = (Leave) only(answer);
        assertEquals(EndReason.LEFT, leave.reason());
        assertEquals(1, answer.size());
        assertEquals(List.of(), writes(ticks(20)));
        assertEquals(State.CLOSING, race.state());

        List<Event> back = commit(leave);
        assertTrue(back.getFirst() instanceof TakenBack);
        List<Event> started = commit(only(back));
        assertEquals(List.of(ANN, BOB), ((Started) started.getFirst()).round().seats().stream()
                .filter(seat -> seat.state() == SeatState.HELD).map(Seat::account).toList());
        assertTrue(race.seat(CAS).isEmpty());
    }

    @Test
    void theOnlyPlayerLeavingWithAPendingStakeEndsTheRound() {
        Write open = only(race.enter(ANN, Optional.empty(), 1, 100));
        race.left(ANN);
        List<Event> saved = commit(open);
        assertEquals(1, saved.size());
        List<Event> back = commit(only(saved));
        assertEquals(1, back.size());
        assertEquals(Optional.of(EndReason.LEFT), ((TakenBack) back.getFirst()).seat().reason());
        assertEquals(State.IDLE, race.state());
        assertEquals(List.of(), writes(ticks(JOIN + 1)));
    }

    @Test
    void leavingWithAStakeThatFailsHasNothingToTakeBack() {
        UUID round = joined(ANN, 1);
        Write entry = only(race.enter(BOB, Optional.of(round), 2, 100));
        race.left(BOB);
        assertEquals(List.of(new Refused(BOB, Status.INSUFFICIENT_FUNDS)), reply(entry, Status.INSUFFICIENT_FUNDS));
    }

    @Test
    void leavingWithATopUpThatFailsStillTakesTheFirstStakeBack() {
        UUID round = joined(ANN, 1);
        Write more = only(race.enter(ANN, Optional.of(round), 1, 100));
        race.left(ANN);
        List<Event> events = reply(more, Status.INSUFFICIENT_FUNDS);
        assertTrue(events.getFirst() instanceof Leave);
        commit(only(events));
        assertEquals(State.IDLE, race.state());
    }

    @Test
    void leavingCountsUntilTheLockIsSent() {
        UUID round = joined(ANN, 1);
        joined(BOB, 2);
        joined(CAS, 3);
        ticks(race.ticksLeft() - 1);
        Write leave = only(race.left(ANN));
        assertEquals(List.of(), writes(race.tick()));
        Write lock = only(commit(leave));
        assertTrue(lock instanceof Lock);

        assertEquals(List.of(), race.left(BOB));
        assertEquals(List.of(new Refused(BOB, Status.NOT_OPEN)), race.takeBack(BOB, round));
        assertEquals(List.of(), writes(ticks(50)));
        assertEquals(List.of(new Refused(ANN, Status.STALE_ROUND)), race.enter(ANN, Optional.empty(), 1, 100));
        commit(lock);
        assertEquals(List.of(BOB, CAS), race.seats().stream().map(Seat::account).toList());
        assertEquals(List.of(), race.left(CAS));
    }

    @Test
    void theLastTakeBackClosesTheRound() {
        UUID round = joined(ANN, 1);
        commit(only(race.takeBack(ANN, round)));
        assertEquals(State.IDLE, race.state());
        assertEquals(Optional.empty(), race.round());
        ticks(10);
        assertEquals(List.of(new Refused(ANN, Status.STALE_ROUND)), race.enter(ANN, Optional.of(round), 1, 100));
        ticks(10);
        assertFalse(round.equals(joined(ANN, 1)));
    }

    @Test
    void takingBackWithoutAStakeIsRefused() {
        UUID round = joined(ANN, 1);
        assertEquals(List.of(new Refused(BOB, Status.NOT_FOUND)), race.takeBack(BOB, round));
    }

    @Test
    void aNewRaceOpensWhileTheFinishIsShown() {
        UUID first = finished();
        assertEquals(State.DONE, race.state());
        assertEquals(Optional.empty(), race.round());
        ticks(10);
        UUID second = joined(CAS, 4);
        assertFalse(first.equals(second));
        assertEquals(State.JOINING, race.state());
        assertEquals(first, race.finish().orElseThrow().round().id());
        assertEquals(List.of(0, 0, 0, 0), race.positions());
        ticks(RaceSession.DONE_TICKS - 11);
        assertTrue(race.finish().isEmpty());
        assertEquals(State.JOINING, race.state());
    }

    @Test
    void theFinishIsShownForExactly160Ticks() {
        finished();
        assertEquals(List.of(), ticks(159));
        assertEquals(State.DONE, race.state());
        assertEquals(List.of(new Redraw()), race.tick());
        assertEquals(State.IDLE, race.state());
    }

    @Test
    void aButtonOfAnOlderRoundMovesNothing() {
        UUID first = finished();
        ticks(20);
        UUID second = joined(CAS, 4);
        List<Seat> before = race.seats();
        assertEquals(List.of(new Refused(ANN, Status.STALE_ROUND)), race.enter(ANN, Optional.of(first), 1, 100));
        assertEquals(List.of(), race.enter(ANN, Optional.of(second), 1, 100));
        ticks(10);
        assertEquals(List.of(new Refused(ANN, Status.STALE_ROUND)), race.enter(ANN, Optional.empty(), 1, 100));
        assertEquals(before, race.seats());
        assertEquals(Optional.of(second), race.round());
    }

    @Test
    void ofTwoFirstStakesOneOpensTheRace() {
        Write ann = only(race.enter(ANN, Optional.empty(), 1, 100));
        Write bob = only(race.enter(BOB, Optional.empty(), 2, 100));
        assertFalse(ann.round().equals(bob.round()));
        RoundResult first = store.apply(ann);
        RoundResult second = store.apply(bob);
        assertEquals(List.of(new Refused(BOB, Status.STALE_ROUND)), race.answer(bob.round(), bob.operation(), second));
        race.answer(ann.round(), ann.operation(), first);
        assertEquals(Optional.of(ann.round()), race.round());
        assertEquals(List.of(ANN), race.seats().stream().map(Seat::account).toList());
    }

    @Test
    void lateRepeatedAndSwappedAnswersChangeNothing() {
        Write old = only(race.enter(ANN, Optional.empty(), 1, 100));
        RoundResult oldAnswer = store.apply(old);
        race.answer(old.round(), old.operation(), oldAnswer);
        ticks(10);
        commit(only(race.takeBack(ANN, old.round())));
        ticks(10);
        UUID round = joined(BOB, 2);
        Write entry = only(race.enter(CAS, Optional.of(round), 3, 100));
        List<Seat> before = race.seats();

        assertEquals(List.of(), race.answer(old.round(), old.operation(), oldAnswer));
        assertEquals(List.of(), race.answer(old.round(), entry.operation(), oldAnswer));
        assertEquals(List.of(), race.answer(round, old.operation(), oldAnswer));
        assertEquals(before, race.seats());
        assertTrue(race.waiting(CAS));
        commit(entry);
        assertEquals(List.of(), commit(entry));
        assertEquals(2, race.seats().size());
    }

    @Test
    void aFrameEveryFourTicksAndThenThePhotoFinish() {
        started();
        assertEquals(RACE, race.ticksLeft());
        RaceCourse course = RaceCourse.make(new Rigged(2), RACE);
        for (int tick = 1; tick <= RACE; tick++) {
            List<Event> events = race.tick();
            assertEquals(tick % RaceSession.FRAME_TICKS == 0, events.contains(new Redraw()));
            assertEquals(course.positions(tick - tick % RaceSession.FRAME_TICKS), race.positions());
            assertEquals(tick == RACE, !writes(events).isEmpty());
        }
        assertEquals(State.SETTLING, race.state());
        assertEquals(List.of(), ticks(500));
        assertEquals(course.positions(RACE), race.positions());
    }

    @Test
    void nothingBeforeTheAnswerTellsTheWinner() {
        List<List<String>> records = IntStream.rangeClosed(1, 4).mapToObj(winner -> {
            race = session(winner, false);
            started();
            List<String> seen = new ArrayList<>();
            for (int tick = 0; tick < RACE + 20; tick++) {
                List<Event> events = race.tick();
                seen.add(events.stream().map(event -> event.getClass().getSimpleName()).toList()
                        + " " + race.state() + race.positions() + race.ticksLeft() + race.finish());
                writes(events).forEach(write -> {
                    assertEquals(winner, ((Settle) write).winner());
                    assertFalse(write.toString().contains("winner"));
                });
            }
            assertTrue(race.positions().stream().allMatch(position -> position <= 985));
            return seen;
        }).toList();
        assertEquals(1, records.stream().distinct().count());
    }

    @Test
    void theSavedAnswerBringsTheFinish() {
        started();
        Write settle = only(ticks(RACE));
        List<Integer> last = race.positions();
        Finish finish = ((Ended) commit(settle).getFirst()).finish();
        assertEquals(Optional.of(finish), race.finish());
        assertEquals(1000, finish.positions().get(1));
        assertEquals(1, finish.ranks().get(1));
        assertEquals(Set.of(1, 2, 3, 4), Set.copyOf(finish.ranks()));
        for (int pig : new int[] {0, 2, 3}) {
            assertEquals(last.get(pig), finish.positions().get(pig));
        }
        List<Integer> others = IntStream.of(0, 2, 3).boxed()
                .sorted((a, b) -> last.get(b) - last.get(a)).map(finish.ranks()::get).toList();
        assertEquals(List.of(2, 3, 4), others);
    }

    @Test
    void aWinnerNobodyBackedStillWins() {
        race = session(4, false);
        started();
        Finish finish = ((Ended) commit(only(ticks(RACE))).getFirst()).finish();
        assertEquals(Optional.of(EndReason.NOBODY_BACKED_WINNER), finish.round().reason());
        assertEquals(1000, finish.positions().get(3));
    }

    @Test
    void oneBackedPigNeverRuns() {
        UUID round = joined(ANN, 1);
        joined(BOB, 1);
        joined(CAS, 2);
        commit(only(race.takeBack(CAS, round)));
        Finish finish = ((Ended) commit(only(ticks(race.ticksLeft()))).getFirst()).finish();
        assertEquals(Optional.of(EndReason.TOO_FEW_PIGS), finish.round().reason());
        assertEquals(List.of(ANN, BOB), finish.seats().stream().map(Seat::account).toList());
        assertEquals(List.of(0, 0, 0, 0), finish.positions());
        assertEquals(List.of(), finish.ranks());
        assertEquals(State.DONE, race.state());
    }

    @Test
    void aFailedStakeIsLookedUpWhileTheLockWaits() {
        UUID round = joined(ANN, 1);
        joined(BOB, 2);
        Write saved = only(race.enter(CAS, Optional.of(round), 3, 100));
        store.apply(saved);
        Read read = (Read) only(reply(saved, Status.FAILED));
        assertFalse(saved.repeats());
        assertTrue(read.repeats());
        assertTrue(race.waiting(CAS));
        assertEquals(List.of(), writes(ticks(JOIN)));
        assertEquals(State.CLOSING, race.state());
        List<Event> found = commit(read);
        assertEquals(new Entered(round, race.seat(CAS).orElseThrow(), 100), found.getFirst());
        assertTrue(only(found) instanceof Lock);
    }

    @Test
    void aFailedTopUpThatWasNotSavedIsNotTaken() {
        UUID round = joined(ANN, 1);
        Write more = only(race.enter(ANN, Optional.of(round), 1, 50));
        assertEquals(List.of(new Refused(ANN, Status.FAILED)), commit(only(reply(more, Status.FAILED))));
        assertEquals(100, race.seat(ANN).orElseThrow().stake());
    }

    @Test
    void aFailedFirstStakeIsLookedUpByTheNewId() {
        Write saved = only(race.enter(ANN, Optional.empty(), 1, 100));
        store.apply(saved);
        List<Event> found = commit(only(reply(saved, Status.FAILED)));
        assertEquals(new Opened(saved.round()), found.getLast());
        assertEquals(JOIN, race.ticksLeft());

        race = session(2, false);
        store.rounds.clear();
        Write lost = only(race.enter(ANN, Optional.empty(), 1, 100));
        assertEquals(List.of(new Refused(ANN, Status.FAILED)), commit(only(reply(lost, Status.FAILED))));
        assertEquals(State.IDLE, race.state());
    }

    @Test
    void aFirstStakeThatStaysUnknownIsRefunded() {
        Write saved = only(race.enter(ANN, Optional.empty(), 1, 100));
        store.apply(saved);
        Refund refund = (Refund) only(reply(only(reply(saved, Status.FAILED)), Status.BUSY));
        assertEquals(new Refund(saved.round(), refund.operation(), EndReason.NOT_SAVED), refund);
        assertTrue(race.waiting(ANN));
        Finish finish = ((Ended) commit(refund).getFirst()).finish();
        assertEquals(List.of(ANN), finish.seats().stream().map(Seat::account).toList());
        assertEquals(State.IDLE, race.state());

        ticks(10);
        Write lost = only(race.enter(ANN, Optional.empty(), 1, 100));
        Write nothing = only(reply(only(reply(lost, Status.FAILED)), Status.FAILED));
        assertEquals(List.of(new Refused(ANN, Status.FAILED)), commit(nothing));
    }

    @Test
    void anUnknownStakeInARunningRoundRefundsEverybody() {
        UUID round = joined(ANN, 1);
        Write bob = only(race.enter(BOB, Optional.of(round), 2, 100));
        Write cas = only(race.enter(CAS, Optional.of(round), 3, 100));
        Write read = only(reply(cas, Status.FAILED));
        assertEquals(List.of(), reply(read, Status.FAILED));
        assertEquals(State.CLOSING, race.state());
        List<Event> events = commit(bob);
        Refund refund = (Refund) only(events);
        List<Event> ended = commit(refund);
        assertEquals(List.of(ANN, BOB), ((Ended) ended.getFirst()).finish().seats().stream().map(Seat::account).toList());
        assertEquals(new Refused(CAS, Status.FAILED), ended.getLast());
    }

    @Test
    void aTakeBackThatKeepsFailingRefundsEverybody() {
        UUID round = joined(ANN, 1);
        joined(BOB, 2);
        assertTrue(only(reply(only(race.takeBack(ANN, round)), Status.BUSY)) instanceof Refund);
        assertEquals(List.of(new Refused(CAS, Status.NOT_OPEN)), race.enter(CAS, Optional.of(round), 1, 100));
    }

    @Test
    void aLockThatKeepsFailingRefundsEverybody() {
        joined(ANN, 1);
        joined(BOB, 2);
        Write refund = only(reply(only(ticks(race.ticksLeft())), Status.FAILED));
        Finish finish = ((Ended) commit(refund).getFirst()).finish();
        assertEquals(List.of(0, 0, 0, 0), finish.positions());
        assertEquals(State.DONE, race.state());
    }

    @Test
    void aRefundAfterAFailedSettleNamesNoWinner() {
        started();
        Write settle = only(ticks(RACE));
        List<Integer> last = race.positions();
        List<Event> failed = reply(settle, Status.FAILED);
        assertEquals(1, failed.size());
        assertEquals(last, race.positions());
        Finish finish = ((Ended) commit(only(failed)).getFirst()).finish();
        assertEquals(last, finish.positions());
        assertEquals(List.of(), finish.ranks());
        assertEquals(OptionalInt.empty(), finish.round().result());
    }

    @Test
    void aRefundThatFindsASavedSettleShowsTheNormalFinish() {
        started();
        Write settle = only(ticks(RACE));
        store.apply(settle);
        Finish finish = ((Ended) commit(only(reply(settle, Status.FAILED))).getFirst()).finish();
        assertEquals(RoundState.SETTLED, finish.round().state());
        assertEquals(1000, finish.positions().get(1));
    }

    @Test
    void aRefundThatKeepsFailingClosesTheRace() {
        UUID round = started();
        Write refund = only(reply(only(ticks(RACE)), Status.FAILED));
        assertEquals(List.of(new Halted(Set.of(ANN, BOB))), reply(refund, Status.BUSY));
        assertEquals(State.HALTED, race.state());
        assertTrue(race.seat(ANN).isPresent());
        assertEquals(List.of(), ticks(JOIN));
        assertEquals(List.of(), race.left(ANN));
        assertEquals(List.of(new Refused(CAS, Status.UNAVAILABLE)), race.enter(CAS, Optional.empty(), 1, 100));
        assertEquals(List.of(new Refused(ANN, Status.UNAVAILABLE)), race.takeBack(ANN, round));
    }

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"JOINING", "LOCKING", "SETTLING"})
    void storageThatIsDownClosesTheRaceAtOnce(State when) {
        Write write = switch (when) {
            case JOINING -> only(race.takeBack(ANN, joined(ANN, 1)));
            case LOCKING -> {
                joined(ANN, 1);
                yield only(ticks(race.ticksLeft()));
            }
            default -> {
                started();
                yield only(ticks(RACE));
            }
        };
        assertEquals(when, race.state());
        Halted halted = (Halted) reply(write, Status.UNAVAILABLE).getFirst();
        assertTrue(halted.holders().contains(ANN));
        assertEquals(State.HALTED, race.state());
    }

    @Test
    void answersThatComeAfterTheCloseSendNothing() {
        UUID round = joined(ANN, 1);
        joined(BOB, 2);
        Write back = only(race.takeBack(BOB, round));
        Write cas = only(race.enter(CAS, Optional.of(round), 3, 100));
        Write more = only(race.enter(ANN, Optional.of(round), 1, 50));
        assertEquals(List.of(new Refused(ANN, Status.UNAVAILABLE), new Halted(Set.of(ANN, BOB))), reply(more, Status.UNAVAILABLE));
        assertTrue(commit(back).getFirst() instanceof TakenBack);
        assertEquals(List.of(new Halted(Set.of(CAS))), commit(cas));
        assertEquals(List.of(), ticks(JOIN));
    }

    @Test
    void aRaceThatRecoveryCouldNotFinishStaysClosed() {
        race = session(1, true);
        assertEquals(State.HALTED, race.state());
        assertEquals(List.of(new Refused(ANN, Status.UNAVAILABLE)), race.enter(ANN, Optional.empty(), 1, 100));
    }

    @Test
    void aRoundKeepsTheTimesItOpenedWith() {
        joined(ANN, 1);
        joined(BOB, 2);
        times = new Times(200, 300);
        commit(only(ticks(race.ticksLeft())));
        assertEquals(RACE, race.ticksTotal());
        commit(only(ticks(RACE)));
        ticks(10);
        joined(ANN, 1);
        assertEquals(200, race.ticksTotal());
    }

    @Test
    void onlyFourPigsCanBeBacked() {
        assertThrows(IllegalArgumentException.class, () -> race.enter(ANN, Optional.empty(), 0, 100));
        assertThrows(IllegalArgumentException.class, () -> race.enter(ANN, Optional.empty(), 5, 100));
    }

    private RaceSession session(int winner, boolean closed) {
        return new RaceSession(() -> times, new Rigged(winner), closed);
    }

    private UUID joined(UUID player, int pig) {
        commit(only(race.enter(player, race.round(), pig, 100)));
        ticks(10);
        return race.round().orElseThrow();
    }

    private UUID started() {
        store.rounds.clear();
        UUID round = joined(ANN, 1);
        joined(BOB, 2);
        commit(only(ticks(race.ticksLeft())));
        assertEquals(State.RUNNING, race.state());
        return round;
    }

    private UUID finished() {
        UUID round = started();
        commit(only(ticks(RACE)));
        return round;
    }

    private List<Event> ticks(int count) {
        List<Event> events = new ArrayList<>();
        for (int tick = 0; tick < count; tick++) {
            events.addAll(race.tick());
        }
        return events;
    }

    private List<Event> commit(Write write) {
        return race.answer(write.round(), write.operation(), store.apply(write));
    }

    private List<Event> reply(Write write, Status status) {
        return race.answer(write.round(), write.operation(), new RoundResult(status, Optional.empty(), Optional.empty()));
    }

    private static List<Write> writes(List<Event> events) {
        return events.stream().filter(Write.class::isInstance).map(Write.class::cast).toList();
    }

    private static Write only(List<Event> events) {
        List<Write> writes = writes(events);
        assertEquals(1, writes.size(), () -> "One write expected in " + events);
        return writes.getFirst();
    }

    /** Draws the given winner; everything else comes from one fixed seed. */
    private static final class Rigged implements RandomGenerator {
        private final int winner;
        private final SplittableRandom course = new SplittableRandom(20261228);

        private Rigged(int winner) {
            this.winner = winner;
        }

        @Override
        public int nextInt(int bound) {
            assertEquals(RaceCourse.PIGS, bound);
            return winner - 1;
        }

        @Override
        public long nextLong() {
            return course.nextLong();
        }
    }

    /** The rules of the round service that the session depends on, without fees or balances. */
    private static final class Store {
        private final Map<UUID, Round> rounds = new HashMap<>();

        private RoundResult apply(Write write) {
            Round round = rounds.get(write.round());
            return switch (write) {
                case Enter enter -> enter(enter, round);
                case Read read -> round == null ? status(Status.NOT_FOUND) : success(round);
                case Leave leave -> leave(leave, round);
                case Lock lock -> round.seats().stream().filter(RaceSessionTest.Store::held).map(Seat::choice).distinct().count() < 2
                        ? close(round, RoundState.REFUNDED, OptionalInt.empty(), EndReason.TOO_FEW_PIGS)
                        : save(new Round(round.id(), round.game(), RoundState.RUNNING, 0, 0, OptionalInt.empty(), Optional.empty(),
                                round.seats()));
                case Settle settle -> settle(settle, round);
                case Refund refund -> {
                    if (round == null) {
                        yield status(Status.NOT_FOUND);
                    }
                    yield open(round) ? close(round, RoundState.REFUNDED, OptionalInt.empty(), refund.reason()) : success(round);
                }
            };
        }

        private RoundResult enter(Enter write, Round round) {
            boolean fits = switch (write.target()) {
                case RaceTarget.Open open -> rounds.values().stream().noneMatch(Store::open);
                case RaceTarget.Expected expected -> round != null && round.state() == RoundState.OPEN;
            };
            if (!fits) {
                return status(Status.STALE_ROUND);
            }
            List<Seat> seats = new ArrayList<>(round == null ? List.of() : round.seats());
            Optional<Seat> old = seats.stream().filter(seat -> seat.account().equals(write.player())).findFirst();
            old.ifPresent(seats::remove);
            boolean more = old.filter(Store::held).isPresent();
            int number = more ? old.get().seatNo() : seats.stream().mapToInt(Seat::seatNo).max().orElse(0) + 1;
            long stake = write.amount() + (more ? old.get().stake() : 0);
            seats.add(new Seat(write.player(), number, write.pig(), stake, SeatState.HELD, 0, Optional.empty()));
            return save(new Round(write.round(), Game.PIG_RACE, RoundState.OPEN, 0, 0, OptionalInt.empty(), Optional.empty(), seats));
        }

        private RoundResult leave(Leave write, Round round) {
            List<Seat> seats = round.seats().stream()
                    .map(seat -> seat.account().equals(write.player()) ? end(seat, SeatState.REFUNDED, 0, write.reason()) : seat).toList();
            boolean empty = seats.stream().noneMatch(Store::held);
            return save(new Round(round.id(), round.game(), empty ? RoundState.REFUNDED : round.state(), 0, 0, OptionalInt.empty(),
                    empty ? Optional.of(EndReason.EVERYONE_LEFT) : Optional.empty(), seats));
        }

        private RoundResult settle(Settle write, Round round) {
            boolean backed = round.seats().stream().anyMatch(seat -> held(seat) && seat.choice() == write.winner());
            return close(round, backed ? RoundState.SETTLED : RoundState.REFUNDED, OptionalInt.of(write.winner()),
                    backed ? EndReason.FINISHED : EndReason.NOBODY_BACKED_WINNER);
        }

        private RoundResult close(Round round, RoundState state, OptionalInt result, EndReason reason) {
            List<Seat> seats = round.seats().stream().map(seat -> {
                if (!held(seat)) {
                    return seat;
                }
                if (state == RoundState.REFUNDED) {
                    return end(seat, SeatState.REFUNDED, 0, reason);
                }
                return seat.choice() == result.getAsInt() ? end(seat, SeatState.PAID, seat.stake(), reason) : end(seat, SeatState.LOST, 0, reason);
            }).toList();
            return save(new Round(round.id(), round.game(), state, 0, 0, result, Optional.of(reason), seats));
        }

        private RoundResult save(Round round) {
            rounds.put(round.id(), round);
            return success(round);
        }

        private static Seat end(Seat seat, SeatState state, long payout, EndReason reason) {
            return new Seat(seat.account(), seat.seatNo(), seat.choice(), seat.stake(), state, payout, Optional.of(reason));
        }

        private static boolean held(Seat seat) {
            return seat.state() == SeatState.HELD;
        }

        private static boolean open(Round round) {
            return round.state() == RoundState.OPEN || round.state() == RoundState.RUNNING;
        }

        private static RoundResult success(Round round) {
            return new RoundResult(Status.SUCCESS, Optional.of(round), Optional.empty());
        }

        private static RoundResult status(Status status) {
            return new RoundResult(status, Optional.empty(), Optional.empty());
        }
    }
}

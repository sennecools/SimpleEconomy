package com.simpleeconomy.games;

import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.config.AccountSettings;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.config.GamesSettings;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.economy.LedgerVerifier;
import com.simpleeconomy.economy.SystemAccounts;
import com.simpleeconomy.games.RoundResult.Status;
import com.simpleeconomy.storage.DbExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameRoundServiceTest {

    private static final long FUNDS = 10_000;
    private static final int TRUFFLE = 1;
    private static final int BISCUIT = 2;
    private static final int HAMLET = 3;

    @TempDir
    Path dir;
    private Kit kit;
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final UUID carol = UUID.randomUUID();
    private final UUID round = UUID.randomUUID();

    @BeforeEach
    void open() throws Exception {
        kit = funded(dir.resolve("main"));
    }

    @AfterEach
    void close() throws Exception {
        if (kit.db.state() == DbExecutor.State.OPEN) {
            kit.assertWhole(3 * FUNDS);
        }
        kit.db.close();
    }

    @Test
    void entryHoldsTheStakeAndATopUpAddsToTheSameSeat() throws Exception {
        Round opened = ok(kit.rounds.raceEnter(alice, new RaceTarget.Open(round), BISCUIT, 100));
        assertEquals(RoundState.OPEN, opened.state());
        assertEquals(List.of(seat(alice, 1, BISCUIT, 100, SeatState.HELD, 0, null)), opened.seats());

        Round added = ok(enter(bob, TRUFFLE, 40), enter(alice, BISCUIT, 50));
        assertEquals(List.of(seat(alice, 1, BISCUIT, 150, SeatState.HELD, 0, null),
                seat(bob, 2, TRUFFLE, 40, SeatState.HELD, 0, null)), added.seats());
        assertEquals(FUNDS - 150, kit.balance(alice));
        assertEquals(190, kit.system(SystemAccounts.ESCROW));
        assertEquals(1, kit.posts("game:" + round + ":" + alice + ":stake:1"));
        assertEquals(1, kit.posts("game:" + round + ":" + alice + ":stake:2"));

        assertEquals(Status.OTHER_PIG, enter(alice, HAMLET, 10).join().status());
        kit.reopen();
        assertEquals(FUNDS, kit.balance(alice));
    }

    @Test
    void aStakeNeverFallsThroughToAnotherRound() throws Exception {
        openRace();
        UUID other = UUID.randomUUID();
        assertEquals(Status.STALE_ROUND, kit.rounds.raceEnter(carol, new RaceTarget.Open(other), HAMLET, 10).join().status());
        assertEquals(Status.STALE_ROUND, kit.rounds.raceEnter(carol, new RaceTarget.Expected(other), HAMLET, 10).join().status());
        ok(kit.rounds.raceLock(round));
        assertEquals(Status.STALE_ROUND, enter(carol, HAMLET, 10).join().status());
        ok(kit.rounds.raceSettle(round, TRUFFLE));
        assertEquals(Status.STALE_ROUND, enter(carol, HAMLET, 10).join().status());
        assertEquals(Status.STALE_ROUND, kit.rounds.raceEnter(carol, new RaceTarget.Open(round), HAMLET, 10).join().status());
        ok(kit.rounds.raceEnter(alice, new RaceTarget.Open(other), HAMLET, 10));
        assertEquals(Status.STALE_ROUND, enter(carol, HAMLET, 10).join().status());
        assertEquals(1, ok(kit.rounds.read(other)).seats().size());
        assertEquals(FUNDS, kit.balance(carol));
    }

    @Test
    void refusedStakesMoveNothing() throws Exception {
        kit.games(true, 10, 500, 0);
        for (long amount : new long[] {-5, 0, 9, 501, Long.MAX_VALUE}) {
            assertEquals(Status.INVALID_STAKE,
                    kit.rounds.raceEnter(alice, new RaceTarget.Open(round), BISCUIT, amount).join().status(), "stake " + amount);
        }
        ok(kit.rounds.raceEnter(alice, new RaceTarget.Open(round), BISCUIT, 499));
        assertEquals(Status.INVALID_STAKE, enter(alice, BISCUIT, 2).join().status());
        ok(enter(alice, BISCUIT, 1));
        UUID poor = UUID.randomUUID();
        assertEquals(new RoundResult(Status.INSUFFICIENT_FUNDS, Optional.empty(), Optional.of(poor)),
                enter(poor, TRUFFLE, 10).join());
        assertEquals(Status.NOT_ALLOWED, enter(SystemAccounts.SINK, TRUFFLE, 10).join().status());
        assertThrows(IllegalArgumentException.class, () -> enter(bob, 5, 10));
        assertEquals(1, ok(kit.rounds.read(round)).seats().size());
        assertEquals(500, kit.system(SystemAccounts.ESCROW));
    }

    @Test
    void aPoorFirstBackerOpensNoRound() throws Exception {
        assertEquals(Status.INSUFFICIENT_FUNDS,
                kit.rounds.raceEnter(alice, new RaceTarget.Open(round), BISCUIT, FUNDS + 1).join().status());
        assertEquals(Status.NOT_FOUND, kit.rounds.read(round).join().status());
    }

    @Test
    void theHundredAndFirstBackerIsRefused() throws Exception {
        ok(kit.rounds.raceEnter(alice, new RaceTarget.Open(round), BISCUIT, 1));
        for (int i = 0; i < 99; i++) {
            UUID player = UUID.randomUUID();
            kit.fund(player, 1);
            ok(enter(player, TRUFFLE, 1));
        }
        assertEquals(Status.FULL, enter(bob, TRUFFLE, 1).join().status());
        ok(enter(alice, BISCUIT, 1));
        ok(kit.rounds.raceLeave(alice, round, EndReason.TOOK_BACK));
        ok(enter(bob, TRUFFLE, 1));
        ok(kit.rounds.raceRefund(round, EndReason.NOT_SAVED));
        kit.assertWhole(3 * FUNDS + 99);
        kit.db.close();
    }

    @Test
    void takingBackAndEnteringAgainReusesTheRowInANewPlace() throws Exception {
        openRace();
        Round left = ok(kit.rounds.raceLeave(alice, round, EndReason.TOOK_BACK));
        assertEquals(RoundState.OPEN, left.state());
        assertEquals(seat(alice, 1, BISCUIT, 100, SeatState.REFUNDED, 0, EndReason.TOOK_BACK), left.seats().get(0));
        assertEquals(FUNDS, kit.balance(alice));
        assertEquals(left, ok(kit.rounds.raceLeave(alice, round, EndReason.LEFT)));
        ok(kit.rounds.markTold(round, alice).thenCompose(ignored -> enter(alice, HAMLET, 30)));
        Round again = ok(kit.rounds.read(round));
        assertEquals(List.of(seat(bob, 2, TRUFFLE, 50, SeatState.HELD, 0, null),
                seat(alice, 3, HAMLET, 30, SeatState.HELD, 0, null)), again.seats());
        ok(kit.rounds.raceLeave(alice, round, EndReason.LEFT));
        assertEquals(1, kit.posts("game:" + round + ":" + alice + ":refund:4"));
        assertEquals(Optional.of(EndReason.LEFT), kit.rounds.untold(alice).join().get(0).seat().reason());

        Round empty = ok(kit.rounds.raceLeave(bob, round, EndReason.LEFT));
        assertEquals(RoundState.REFUNDED, empty.state());
        assertEquals(Optional.of(EndReason.EVERYONE_LEFT), empty.reason());
        ok(kit.rounds.raceEnter(alice, new RaceTarget.Open(UUID.randomUUID()), BISCUIT, 10));
    }

    @Test
    void nobodyLeavesAfterTheLock() throws Exception {
        openRace();
        assertEquals(Status.NOT_FOUND, kit.rounds.raceLeave(carol, round, EndReason.LEFT).join().status());
        Round locked = ok(kit.rounds.raceLock(round));
        assertEquals(RoundState.RUNNING, locked.state());
        assertEquals(Status.NOT_OPEN, kit.rounds.raceLeave(alice, round, EndReason.LEFT).join().status());
        assertEquals(locked, ok(kit.rounds.raceLock(round)));
    }

    @Test
    void onePigIsRefundedByTheLockAndARepeatReturnsThatRefund() throws Exception {
        ok(kit.rounds.raceEnter(alice, new RaceTarget.Open(round), BISCUIT, 100));
        ok(enter(bob, BISCUIT, 50), enter(carol, TRUFFLE, 10));
        ok(kit.rounds.raceLeave(carol, round, EndReason.TOOK_BACK));
        Round refunded = ok(kit.rounds.raceLock(round));
        assertEquals(RoundState.REFUNDED, refunded.state());
        assertEquals(Optional.of(EndReason.TOO_FEW_PIGS), refunded.reason());
        long posts = kit.posts("%");
        kit.reopen();
        assertEquals(refunded, ok(kit.rounds.raceLock(round)));
        assertEquals(posts, kit.posts("%"));
        assertEquals(FUNDS, kit.balance(alice));
    }

    @Test
    void theWinnersShareThePotOnce() throws Exception {
        kit.games(true, 1, 5_000, 500);
        ok(kit.rounds.raceEnter(alice, new RaceTarget.Open(round), BISCUIT, 100));
        ok(enter(bob, BISCUIT, 50), enter(carol, TRUFFLE, 450));
        kit.games(true, 1, 5_000, 10_000);
        assertEquals(Status.NOT_OPEN, kit.rounds.raceSettle(round, BISCUIT).join().status());
        ok(kit.rounds.raceLock(round));

        Round settled = ok(kit.rounds.raceSettle(round, BISCUIT));
        assertEquals(new Round(round, Game.PIG_RACE, RoundState.SETTLED, 500, 30, OptionalInt.of(BISCUIT),
                Optional.of(EndReason.FINISHED), List.of(seat(alice, 1, BISCUIT, 100, SeatState.PAID, 380, EndReason.FINISHED),
                        seat(bob, 2, BISCUIT, 50, SeatState.PAID, 190, EndReason.FINISHED),
                        seat(carol, 3, TRUFFLE, 450, SeatState.LOST, 0, EndReason.FINISHED))), settled);
        assertEquals(FUNDS + 280, kit.balance(alice));
        assertEquals(30, kit.system(SystemAccounts.SINK));
        long posts = kit.posts("%");
        assertEquals(settled, ok(kit.rounds.raceSettle(round, BISCUIT)));
        assertEquals(settled, ok(kit.rounds.raceSettle(round, TRUFFLE)));
        assertEquals(settled, ok(kit.rounds.raceRefund(round, EndReason.NOT_SAVED)));
        assertEquals(posts, kit.posts("%"));
    }

    @Test
    void nobodyOnTheWinnerGivesEverythingBackAndKeepsTheWinner() throws Exception {
        kit.games(true, 1, 5_000, 500);
        openRace();
        ok(kit.rounds.raceLock(round));
        Round refunded = ok(kit.rounds.raceSettle(round, HAMLET));
        assertEquals(RoundState.REFUNDED, refunded.state());
        assertEquals(OptionalInt.of(HAMLET), refunded.result());
        assertEquals(Optional.of(EndReason.NOBODY_BACKED_WINNER), refunded.reason());
        assertEquals(FUNDS, kit.balance(alice));
        assertEquals(refunded, ok(kit.rounds.raceSettle(round, BISCUIT)));
    }

    @Test
    void aRefundWinsFromALaterSettleAndUnknownRoundsAreNotFound() throws Exception {
        openRace();
        Round refunded = ok(kit.rounds.raceRefund(round, EndReason.NOT_SAVED));
        assertEquals(refunded, ok(kit.rounds.raceRefund(round, EndReason.NOT_SAVED)));
        assertEquals(refunded, ok(kit.rounds.raceSettle(round, BISCUIT)));

        UUID four = UUID.randomUUID();
        ok(kit.rounds.fourStart(four, alice, bob, 100));
        assertEquals(Status.NOT_FOUND, kit.rounds.raceRefund(four, EndReason.NOT_SAVED).join().status());
        Round fourRefunded = ok(kit.rounds.fourRefund(four, EndReason.NOT_SAVED));
        assertEquals(fourRefunded, ok(kit.rounds.fourRefund(four, EndReason.NOT_SAVED)));
        assertEquals(fourRefunded, ok(kit.rounds.fourSettle(four, OptionalInt.of(1), EndReason.FINISHED)));
        assertEquals(FUNDS, kit.balance(alice));

        UUID unknown = UUID.randomUUID();
        for (CompletableFuture<RoundResult> answer : List.of(kit.rounds.raceLock(unknown), kit.rounds.raceSettle(unknown, 1),
                kit.rounds.raceRefund(unknown, EndReason.NOT_SAVED), kit.rounds.fourRefund(unknown, EndReason.NOT_SAVED),
                kit.rounds.raceLeave(alice, unknown, EndReason.LEFT), kit.rounds.read(unknown))) {
            assertEquals(Status.NOT_FOUND, answer.join().status());
        }
    }

    @Test
    void connectFourPaysTheWinnerMinusAFeeOfAtMostOneStake() throws Exception {
        kit.games(true, 1, 5_000, 10_000);
        Round started = ok(kit.rounds.fourStart(round, alice, bob, 100));
        assertEquals(RoundState.RUNNING, started.state());
        assertEquals(List.of(seat(alice, 1, 1, 100, SeatState.HELD, 0, null), seat(bob, 2, 2, 100, SeatState.HELD, 0, null)),
                started.seats());
        assertEquals(Status.STALE_ROUND, kit.rounds.fourStart(round, alice, bob, 100).join().status());
        Round won = ok(kit.rounds.fourSettle(round, OptionalInt.of(2), EndReason.GAVE_UP));
        assertEquals(100, won.fee());
        assertEquals(seat(bob, 2, 2, 100, SeatState.PAID, 100, EndReason.GAVE_UP), won.seats().get(1));

        kit.games(true, 1, 5_000, 500);
        UUID second = UUID.randomUUID();
        ok(kit.rounds.fourStart(second, bob, alice, 100));
        ok(kit.rounds.fourSettle(second, OptionalInt.of(1), EndReason.FINISHED));
        assertEquals(FUNDS + 90, kit.balance(bob));

        UUID drawn = UUID.randomUUID();
        ok(kit.rounds.fourStart(drawn, alice, carol, 100));
        Round draw = ok(kit.rounds.fourSettle(drawn, OptionalInt.empty(), EndReason.DRAW));
        assertEquals(RoundState.REFUNDED, draw.state());
        assertEquals(0, draw.fee());
        assertEquals(FUNDS, kit.balance(carol));
        assertThrows(IllegalArgumentException.class,
                () -> kit.rounds.fourSettle(drawn, OptionalInt.empty(), EndReason.GAVE_UP));
    }

    @Test
    void connectFourTakesBothStakesOrNeither() throws Exception {
        UUID poor = UUID.randomUUID();
        UUID poorer = UUID.randomUUID();
        kit.fund(poor, 99);
        for (List<UUID> pair : List.of(List.of(poor, alice), List.of(alice, poor), List.of(poor, poorer))) {
            RoundResult result = kit.rounds.fourStart(round, pair.get(0), pair.get(1), 100).join();
            assertEquals(Status.INSUFFICIENT_FUNDS, result.status());
            assertEquals(Optional.of(poor), result.who());
            assertEquals(Status.NOT_FOUND, kit.rounds.read(round).join().status());
        }
        assertEquals(Status.NOT_ALLOWED, kit.rounds.fourStart(round, alice, alice, 100).join().status());
        assertEquals(FUNDS, kit.balance(alice));
        assertEquals(99, kit.balance(poor));
        kit.assertWhole(3 * FUNDS + 99);
        kit.db.close();
    }

    @Test
    void aSwitchedOffGameOpensNothingButTheRunningRoundFinishes() throws Exception {
        openRace();
        kit.games(false, 1, 5_000, 0);
        ok(enter(carol, HAMLET, 10), kit.rounds.raceLock(round), kit.rounds.raceSettle(round, HAMLET));
        assertEquals(Status.DISABLED,
                kit.rounds.raceEnter(alice, new RaceTarget.Open(UUID.randomUUID()), HAMLET, 10).join().status());
        assertEquals(Status.DISABLED, kit.rounds.fourStart(UUID.randomUUID(), alice, bob, 10).join().status());
    }

    @Test
    void theMaximumBalanceNeverBlocksCoinsFromEscrow() throws Exception {
        openRace();
        ok(kit.rounds.raceLock(round));
        kit.maxBalance(1);
        ok(kit.rounds.raceSettle(round, TRUFFLE));
        assertEquals(FUNDS + 100, kit.balance(bob));
        UUID four = UUID.randomUUID();
        ok(kit.rounds.fourStart(four, alice, bob, 100));
        ok(kit.rounds.fourRefund(four, EndReason.NOT_SAVED));
    }

    @Test
    void aCrashBeforeOrAfterEveryCommitLosesAndDoublesNothing() throws Exception {
        List<Scenario> scenarios = List.of(
                new Scenario("open", k -> { }, k -> k.raceEnter(alice, new RaceTarget.Open(round), BISCUIT, 100),
                        "INSERT ON game_seats"),
                new Scenario("top-up", this::race, k -> k.raceEnter(alice, new RaceTarget.Expected(round), BISCUIT, 5),
                        "UPDATE ON game_seats"),
                new Scenario("leave", this::race, k -> k.raceLeave(alice, round, EndReason.LEFT), "UPDATE ON game_seats"),
                new Scenario("last leaves", k -> ok(k.raceEnter(alice, new RaceTarget.Open(round), BISCUIT, 100)),
                        k -> k.raceLeave(alice, round, EndReason.LEFT), "UPDATE ON game_rounds"),
                new Scenario("lock", this::race, k -> k.raceLock(round), "UPDATE ON game_rounds"),
                new Scenario("lock with one pig", k -> ok(k.raceEnter(alice, new RaceTarget.Open(round), BISCUIT, 100)),
                        k -> k.raceLock(round), "UPDATE ON game_rounds"),
                new Scenario("settle", this::lockedRace, k -> k.raceSettle(round, BISCUIT), "UPDATE ON game_rounds"),
                new Scenario("settle without a winner", this::lockedRace, k -> k.raceSettle(round, HAMLET),
                        "UPDATE ON game_rounds"),
                new Scenario("race refund", this::lockedRace, k -> k.raceRefund(round, EndReason.NOT_SAVED),
                        "UPDATE ON game_rounds"),
                new Scenario("four start", k -> { }, k -> k.fourStart(round, alice, bob, 100),
                        "INSERT ON game_seats WHEN NEW.seat_no = 2"),
                new Scenario("four settle", this::four, k -> k.fourSettle(round, OptionalInt.of(1), EndReason.FINISHED),
                        "UPDATE ON game_rounds"),
                new Scenario("four draw", this::four, k -> k.fourSettle(round, OptionalInt.empty(), EndReason.DRAW),
                        "UPDATE ON game_rounds"),
                new Scenario("four refund", this::four, k -> k.fourRefund(round, EndReason.NOT_SAVED),
                        "UPDATE ON game_rounds"));
        for (Scenario scenario : scenarios) {
            for (boolean beforeCommit : new boolean[] {true, false}) {
                String name = scenario.name + (beforeCommit ? " before" : " after");
                Path home = dir.resolve(name.replace(' ', '-'));
                Kit running = funded(home);
                running.games(true, 1, 5_000, 500);
                scenario.setup.accept(running.rounds);
                if (beforeCommit) {
                    running.sql("CREATE TRIGGER crash AFTER " + scenario.lastWrite.replace(" WHEN", " FOR EACH ROW WHEN")
                            + " BEGIN SELECT RAISE(ABORT, 'crash'); END");
                }
                RoundResult answer = scenario.action.apply(running.rounds).join();
                assertEquals(beforeCommit ? Status.FAILED : Status.SUCCESS, answer.status(), name);
                assertEquals(beforeCommit ? Optional.empty() : answer.round(), answer.round(), name);

                Kit restarted = new Kit(copy(home, dir.resolve(home.getFileName() + "-restart")));
                running.db.close();
                restarted.sql("DROP TRIGGER IF EXISTS crash");
                assertEquals(Set.of(), restarted.rounds.start(), name);
                restarted.assertWhole(3 * FUNDS);
                assertEquals(0, restarted.count("SELECT COUNT(*) FROM game_seats WHERE state = 'HELD'"), name);
                assertEquals(0, restarted.count("SELECT COUNT(*) FROM game_rounds WHERE resolved_at IS NULL"), name);
                assertEquals(0, restarted.system(SystemAccounts.ESCROW), name);
                if (!beforeCommit && answer.round().orElseThrow().state() == RoundState.SETTLED) {
                    assertEquals(answer.round(), restarted.rounds.read(round).join().round(), name);
                }
                long posts = restarted.posts("%");
                assertEquals(Set.of(), restarted.rounds.start(), name);
                assertEquals(posts, restarted.posts("%"), name);
                restarted.db.close();
            }
        }
    }

    @Test
    void recoveryGoesOnPastARoundThatFailsAndTheNextStartFinishesIt() throws Exception {
        openRace();
        UUID bad = UUID.randomUUID();
        UUID good = UUID.randomUUID();
        ok(kit.rounds.fourStart(bad, alice, bob, 100));
        kit.clock.later();
        ok(kit.rounds.fourStart(good, bob, carol, 100));
        kit.sql("CREATE TRIGGER crash AFTER UPDATE ON game_rounds FOR EACH ROW WHEN NEW.round_id = '" + bad
                + "' BEGIN SELECT RAISE(ABORT, 'crash'); END");
        assertEquals(Set.of(Game.CONNECT_FOUR), kit.rounds.start());
        assertEquals(Optional.of(EndReason.RESTART), ok(kit.rounds.read(round)).reason());
        assertEquals(RoundState.REFUNDED, ok(kit.rounds.read(good)).state());
        assertEquals(RoundState.RUNNING, ok(kit.rounds.read(bad)).state());
        assertEquals(200, kit.system(SystemAccounts.ESCROW));
        assertEquals(Status.UNAVAILABLE, kit.rounds.fourStart(UUID.randomUUID(), alice, bob, 10).join().status());
        ok(kit.rounds.raceEnter(alice, new RaceTarget.Open(UUID.randomUUID()), BISCUIT, 10));

        kit.restart();
        kit.sql("DROP TRIGGER crash");
        assertEquals(Set.of(), kit.rounds.start());
        assertEquals(FUNDS, kit.balance(alice));
        assertEquals(1, kit.posts("game:" + bad + ":refund"));
        assertEquals(1, kit.posts("game:" + good + ":refund"));
    }

    @Test
    void anUnreadableListClosesBothGames() throws Exception {
        openRace();
        kit.sql("ALTER TABLE game_rounds RENAME TO hidden_rounds");
        assertEquals(EnumSet.allOf(Game.class), kit.rounds.start());
        kit.sql("ALTER TABLE hidden_rounds RENAME TO game_rounds");
        assertEquals(Status.UNAVAILABLE,
                kit.rounds.raceEnter(alice, new RaceTarget.Expected(round), BISCUIT, 10).join().status());
        assertEquals(Status.UNAVAILABLE,
                kit.rounds.raceEnter(alice, new RaceTarget.Open(round), BISCUIT, 10).join().status());
        assertEquals(Set.of(), kit.rounds.start());
    }

    @Test
    void nothingOpensBeforeStart() {
        GameRoundService early = new GameRoundService(kit.db, kit.economy, kit.config::get);
        assertEquals(Status.UNAVAILABLE, early.raceEnter(alice, new RaceTarget.Open(round), BISCUIT, 10).join().status());
        assertEquals(Status.UNAVAILABLE, early.fourStart(round, alice, bob, 10).join().status());
    }

    @Test
    void aFullQueueIsBusyAndTheSameSettleWorksLater() throws Exception {
        openRace();
        ok(kit.rounds.raceLock(round));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<CompletableFuture<?>> queued = new ArrayList<>();
        queued.add(kit.db.write("test.block", tx -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return null;
        }));
        started.await();
        for (int i = 0; i < kit.config.get().storage().writerQueueCapacity(); i++) {
            queued.add(kit.db.write("test.fill", tx -> null));
        }
        RoundResult busy = kit.rounds.raceSettle(round, BISCUIT).join();
        release.countDown();
        assertEquals(new RoundResult(Status.BUSY, Optional.empty(), Optional.empty()), busy);
        queued.forEach(CompletableFuture::join);
        assertEquals(RoundState.SETTLED, ok(kit.rounds.raceSettle(round, BISCUIT)).state());
    }

    @Test
    void closedStorageIsUnavailable() throws Exception {
        openRace();
        kit.db.close();
        assertEquals(Status.UNAVAILABLE, kit.rounds.raceRefund(round, EndReason.NOT_SAVED).join().status());
        assertEquals(Status.UNAVAILABLE, kit.rounds.read(round).join().status());
        assertThrows(CompletionException.class, () -> kit.rounds.untold(alice).join());
        assertEquals(EnumSet.allOf(Game.class), kit.rounds.start());
    }

    @Test
    void untoldSeatsComeNewestFirstUntilTheyAreMarked() throws Exception {
        List<UUID> played = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            UUID id = UUID.randomUUID();
            played.add(0, id);
            ok(kit.rounds.fourStart(id, alice, bob, 10), kit.rounds.fourSettle(id, OptionalInt.of(1), EndReason.FINISHED));
            kit.clock.later();
        }
        ok(kit.rounds.fourStart(round, alice, bob, 10));
        assertEquals(played.subList(0, 3), rounds(kit.rounds.untold(alice).join()));
        assertEquals(played.subList(0, 3), rounds(kit.rounds.untold(alice).join()));

        kit.rounds.markTold(played.get(1), alice).join();
        assertEquals(List.of(played.get(0), played.get(2)), rounds(kit.rounds.untold(alice).join()));
        assertEquals(played.subList(0, 3), rounds(kit.rounds.untold(bob).join()));
        kit.rounds.markTold(round, alice).join();
        ok(kit.rounds.fourRefund(round, EndReason.RESTART));
        assertEquals(new Untold(round, Game.CONNECT_FOUR, OptionalInt.empty(),
                seat(alice, 1, 1, 10, SeatState.REFUNDED, 0, EndReason.RESTART)), kit.rounds.untold(alice).join().get(0));

        kit.sql("CREATE TRIGGER crash AFTER UPDATE ON game_seats BEGIN SELECT RAISE(ABORT, 'crash'); END");
        assertThrows(CompletionException.class, () -> kit.rounds.markTold(round, alice).join());
        kit.sql("DROP TRIGGER crash");
        assertEquals(round, kit.rounds.untold(alice).join().get(0).round());
    }

    private Kit funded(Path home) throws Exception {
        Kit opened = new Kit(home);
        for (UUID player : List.of(alice, bob, carol)) {
            opened.fund(player, FUNDS);
        }
        assertEquals(Set.of(), opened.rounds.start());
        return opened;
    }

    private CompletableFuture<RoundResult> enter(UUID player, int pig, long amount) {
        return kit.rounds.raceEnter(player, new RaceTarget.Expected(round), pig, amount);
    }

    private void openRace() {
        race(kit.rounds);
    }

    private void race(GameRoundService rounds) {
        ok(rounds.raceEnter(alice, new RaceTarget.Open(round), BISCUIT, 100),
                rounds.raceEnter(bob, new RaceTarget.Expected(round), TRUFFLE, 50));
    }

    private void lockedRace(GameRoundService rounds) {
        race(rounds);
        ok(rounds.raceLock(round));
    }

    private void four(GameRoundService rounds) {
        ok(rounds.fourStart(round, alice, bob, 100));
    }

    @SafeVarargs
    private static Round ok(CompletableFuture<RoundResult>... answers) {
        Round last = null;
        for (CompletableFuture<RoundResult> answer : answers) {
            RoundResult result = answer.join();
            assertEquals(Status.SUCCESS, result.status());
            last = result.round().orElseThrow();
        }
        return last;
    }

    private static Seat seat(UUID player, int seatNo, int choice, long stake, SeatState state, long payout, EndReason reason) {
        return new Seat(player, seatNo, choice, stake, state, payout, Optional.ofNullable(reason));
    }

    private static List<UUID> rounds(List<Untold> untold) {
        return untold.stream().map(Untold::round).toList();
    }

    // Copies a live database with its write-ahead log, which is what a killed server leaves behind.
    private static Path copy(Path from, Path to) throws Exception {
        Files.createDirectories(to);
        for (String file : List.of("economy.sqlite", "economy.sqlite-wal")) {
            Files.copy(from.resolve(file), to.resolve(file));
        }
        return to;
    }

    @FunctionalInterface
    private interface Setup {
        void accept(GameRoundService rounds);
    }

    private record Scenario(String name, Setup setup, Function<GameRoundService, CompletableFuture<RoundResult>> action,
                            String lastWrite) {
    }

    private static final class Kit {
        final Path home;
        final TickingClock clock = new TickingClock();
        final AtomicReference<EconomyConfig> config = new AtomicReference<>(EconomyConfig.defaults());
        DbExecutor db;
        EconomyService economy;
        GameRoundService rounds;

        Kit(Path home) throws Exception {
            this.home = home;
            games(true, 1, 5_000_000, 0);
            open();
        }

        private void open() throws Exception {
            db = DbExecutor.open(home.resolve("economy.sqlite"), config.get().storage(), Runnable::run, clock);
            economy = new EconomyService(db, config::get, clock);
            economy.start();
            rounds = new GameRoundService(db, economy, config::get);
        }

        void restart() throws Exception {
            db.close();
            open();
        }

        void reopen() throws Exception {
            restart();
            assertEquals(Set.of(), rounds.start());
        }

        void games(boolean enabled, long min, long max, int feeBps) {
            config.updateAndGet(c -> new EconomyConfig(c.configVersion(), c.currency(), c.accounts(), c.market(), c.daily(),
                    c.coinflip(), c.interest(), c.storage(), c.trade(), new GamesSettings(
                            new GamesSettings.PigRace(enabled, min, max, feeBps, 40, 12, 120),
                            new GamesSettings.ConnectFour(enabled, min, max, feeBps, 30, 10, 30, 60, 30))));
        }

        void maxBalance(long max) {
            config.updateAndGet(c -> {
                AccountSettings a = c.accounts();
                return new EconomyConfig(c.configVersion(), c.currency(), new AccountSettings(0, max, a.minPayAmount(),
                        a.baltopSize(), a.historyPageSize()), c.market(), c.daily(), c.coinflip(), c.interest(),
                        c.storage(), c.trade(), c.games());
            });
        }

        void fund(UUID player, long amount) {
            assertEquals(TransactionResult.Status.SUCCESS,
                    economy.adminAdd(Optional.empty(), player, amount, UUID.randomUUID()).join().status());
        }

        long balance(UUID player) {
            return economy.getBalance(player);
        }

        long system(UUID account) {
            return economy.cache().systemBalance(account);
        }

        long posts(String key) throws Exception {
            return db.readBlocking("test.posts", connection -> {
                try (PreparedStatement select = connection.prepareStatement(
                        "SELECT COUNT(*) FROM ledger_tx WHERE idempotency_key LIKE ?")) {
                    select.setString(1, key);
                    try (ResultSet row = select.executeQuery()) {
                        row.next();
                        return row.getLong(1);
                    }
                }
            });
        }

        long count(String sql) throws Exception {
            return db.readBlocking("test.count", connection -> {
                try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery(sql)) {
                    row.next();
                    return row.getLong(1);
                }
            });
        }

        void sql(String sql) throws Exception {
            db.writeBlocking("test.sql", tx -> {
                try (Statement statement = tx.connection().createStatement()) {
                    statement.executeUpdate(sql);
                }
                return null;
            });
        }

        void assertWhole(long funds) throws Exception {
            assertEquals(List.of(), db.readBlocking("test.verify", LedgerVerifier::verify));
            long outside = count("SELECT SUM(balance) FROM accounts WHERE kind = 'PLAYER'")
                    + system(SystemAccounts.SINK) + system(SystemAccounts.ESCROW);
            assertEquals(funds, outside);
            assertTrue(system(SystemAccounts.ESCROW) >= 0);
        }
    }

    private static final class TickingClock extends Clock {
        private volatile Instant now = Instant.parse("2026-12-28T10:00:00Z");

        void later() {
            now = now.plusSeconds(1);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}

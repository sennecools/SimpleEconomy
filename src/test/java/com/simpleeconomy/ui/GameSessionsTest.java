package com.simpleeconomy.ui;

import com.simpleeconomy.games.FourBoard.Piece;
import com.simpleeconomy.games.FourSession;
import com.simpleeconomy.games.Game;
import com.simpleeconomy.games.RaceSession;
import com.simpleeconomy.games.RoundResult.Status;
import com.simpleeconomy.ui.MenuTestKit.TestPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.simpleeconomy.ui.GameSessionsKit.FUNDS;
import static com.simpleeconomy.ui.GameSessionsKit.JOIN_TICKS;
import static com.simpleeconomy.ui.GameSessionsKit.RACE_TICKS;
import static com.simpleeconomy.ui.GameSessionsKit.chat;
import static com.simpleeconomy.ui.GameSessionsKit.click;
import static com.simpleeconomy.ui.GameSessionsKit.lastLine;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameSessionsTest {
    private static final int ENTER = 53;
    private static final int LEAVE = 52;
    private static final String SAFE = "Your coins are safe. You get them back when the server restarts.";

    @TempDir
    Path dir;
    private GameSessionsKit kit;
    private TestPlayer jade;
    private TestPlayer robin;

    @BeforeAll
    static void bootstrapMinecraft() {
        MenuTestKit.bootstrap();
    }

    @BeforeEach
    void open() throws Exception {
        kit = new GameSessionsKit(dir);
        jade = kit.join("Jade");
        robin = kit.join("Robin");
    }

    @AfterEach
    void close() throws Exception {
        kit.assertWhole();
        kit.close();
    }

    // --- race

    @Test
    void aRaceByClicksPaysTheWinnerAndTellsBoth() throws Exception {
        kit.games.openRace(jade);
        kit.games.openRace(robin);
        int container = jade.containerMenu.containerId;
        click(jade, 0);
        click(jade, ENTER);
        kit.answers();
        kit.ticks(10);
        click(robin, 9);
        click(robin, ENTER);
        kit.answers();
        assertEquals(FUNDS - 1_000, kit.balance(jade));
        assertEquals(FUNDS - 1_000, kit.balance(robin));

        kit.ticks(JOIN_TICKS + RACE_TICKS);
        assertEquals(FUNDS + 1_000, kit.balance(jade));
        assertEquals("Truffle wins! You get " + coins(2_000) + ". [New race]", lastLine(jade));
        assertEquals("Truffle wins. You lost " + coins(1_000) + ". [New race]", lastLine(robin));
        assertEquals(container, jade.containerMenu.containerId);
        assertEquals("DONE", GameViewKit.string(GameTags.read(GameSessionsKit.icon(jade, 36)), "phase"));
        assertEquals(0, untold());
        kit.ticks(RaceSession.DONE_TICKS);
        assertEquals("IDLE", GameViewKit.string(GameTags.read(GameSessionsKit.icon(jade, 36)), "phase"));
    }

    @Test
    void twoFirstStakesAtOnceOpenOneRace() {
        kit.games.openRace(jade);
        kit.games.openRace(robin);
        click(jade, 0);
        click(robin, 9);
        click(jade, ENTER);
        click(robin, ENTER);
        kit.answers();
        assertEquals(FUNDS - 1_000, kit.balance(jade));
        assertEquals(FUNDS, kit.balance(robin));
        assertEquals("Another race has opened. Check it and press again.", lastLine(robin));
        click(robin, ENTER);
        kit.answers();
        assertEquals(FUNDS, kit.balance(robin), "a click right after the change");
    }

    @Test
    void aDoubleClickStakesOnce() {
        kit.games.openRace(jade);
        click(jade, 0);
        click(jade, ENTER);
        click(jade, ENTER);
        kit.answers();
        kit.ticks(9);
        click(jade, ENTER);
        kit.answers();
        assertEquals(FUNDS - 1_000, kit.balance(jade));
        kit.tick();
        click(jade, ENTER);
        kit.answers();
        assertEquals(FUNDS - 2_000, kit.balance(jade));
        kit.ticks(10);
        click(jade, LEAVE);
        kit.answers();
        assertEquals(FUNDS, kit.balance(jade));
        assertEquals("You took your stake back. Your " + coins(2_000) + " are back.", lastLine(jade));
    }

    @Test
    void leavingWhileTheStakeIsSavedGivesItBackAndTellsAtTheNextLogin() throws Exception {
        kit.games.enterRace(jade, 1, 1_000);
        kit.quit(jade);
        kit.answers();
        assertEquals(FUNDS, kit.balance(jade));
        assertEquals(1, untold());

        TestPlayer back = kit.join("Jade");
        kit.games.joined(back);
        kit.answers();
        assertEquals("You left before the race started. Your " + coins(1_000) + " are back.", lastLine(back));
        assertEquals(0, untold());
    }

    @Test
    void aBackerWhoIsGoneBeforeTheLockIsNotInTheRaceEvenWithoutTheLogoutEvent() throws Exception {
        TestPlayer sam = kit.join("Sam");
        bothStake();
        kit.games.enterRace(sam, 3, 1_000);
        kit.answers();
        kit.ticks(JOIN_TICKS - 1);
        kit.online.remove(sam.getUUID());
        kit.tick();
        assertEquals(FUNDS, kit.balance(sam));
        assertEquals(List.of((long) JOIN_TICKS), kit.ticksOf(RaceSession.Leave.class));
        assertInstanceOf(RaceSession.Lock.class, kit.writes.getLast());
        assertEquals(1, kit.rows("SELECT COUNT(*) FROM game_seats WHERE state = 'REFUNDED' AND reason = 'LEFT' AND told = 0"));
        kit.games.left(sam.getUUID());
        kit.answers();
        assertEquals(1, kit.count(RaceSession.Leave.class));
        kit.ticks(RACE_TICKS);
        assertEquals(FUNDS + 1_000, kit.balance(jade));
    }

    @Test
    void aStakeSavedAfterItsPlayerIsGoneIsGivenBackBeforeTheLock() throws Exception {
        TestPlayer sam = kit.join("Sam");
        bothStake();
        kit.ticks(JOIN_TICKS - 1);
        kit.games.enterRace(sam, 3, 1_000);
        kit.games.tick();
        kit.online.remove(sam.getUUID());
        assertEquals(0, kit.count(RaceSession.Lock.class));
        kit.answers();
        assertEquals(FUNDS, kit.balance(sam));
        assertInstanceOf(RaceSession.Leave.class, kit.writes.get(kit.writes.size() - 2));
        assertInstanceOf(RaceSession.Lock.class, kit.writes.getLast());
    }

    @Test
    void leavingDuringTheFirstStakeDoesNotSayThereIsNone() {
        kit.games.enterRace(jade, 1, 1_000);
        kit.games.leaveRace(jade);
        assertEquals("Your last choice is still being saved. Try again in a moment.", lastLine(jade));
        kit.answers();
        kit.ticks(10);
        kit.games.leaveRace(jade);
        kit.answers();
        assertEquals(FUNDS, kit.balance(jade));
        kit.games.leaveRace(jade);
        assertEquals("You have no stake in a race.", lastLine(jade));
    }

    @Test
    void openingTheRaceShowsTheNewOneAndNotTheOldFinish() {
        bothStake();
        kit.games.openRace(robin);
        kit.ticks(JOIN_TICKS + RACE_TICKS);
        kit.games.openRace(jade);
        assertEquals("DONE", phase(jade));
        kit.ticks(10);
        kit.games.enterRace(jade, 1, 1_000);
        kit.answers();
        assertEquals("DONE", phase(robin), "who still looks at the finish keeps it");
        assertEquals(RaceView.Phase.JOINING, kit.games.race(Optional.empty()).phase());
        jade.closeContainer();
        kit.games.openRace(jade);
        assertEquals("JOINING", phase(jade));
    }

    @Test
    void aWinnerWhoIsAwayIsPaidAndHearsItLater() throws Exception {
        bothStake();
        kit.ticks(JOIN_TICKS + 5);
        kit.quit(jade);
        kit.ticks(RACE_TICKS);
        assertEquals(FUNDS + 1_000, kit.balance(jade));
        TestPlayer back = kit.join("Jade");
        kit.games.joined(back);
        kit.answers();
        assertEquals(List.of("Truffle won while you were away. You got " + coins(2_000) + "."), chat(back));
        assertEquals(0, untold());
    }

    @Test
    void onePigGetsEverybodyTheirCoinsBack() {
        kit.games.enterRace(jade, 1, 1_000);
        kit.answers();
        kit.ticks(JOIN_TICKS);
        assertEquals(FUNDS, kit.balance(jade));
        assertEquals("Fewer than two pigs were backed. You get your " + coins(1_000) + " back. [New race]", lastLine(jade));
    }

    @Test
    void aWinnerNobodyBackedGetsEverybodyTheirCoinsBack() {
        kit.winner = 4;
        bothStake();
        kit.ticks(JOIN_TICKS + RACE_TICKS);
        assertEquals(FUNDS, kit.balance(jade));
        assertEquals("Turbo wins, but nobody backed it. You get your " + coins(1_000) + " back. [New race]", lastLine(jade));
    }

    @Test
    void aFailedSettleIsRepeatedTwentyTicksApart() {
        bothStake();
        kit.fail(RaceSession.Settle.class, Status.FAILED, false, 2);
        kit.fail(RaceSession.Settle.class, null, true, 1);
        kit.ticks(JOIN_TICKS + RACE_TICKS + 60);
        long first = JOIN_TICKS + RACE_TICKS;
        assertEquals(List.of(first, first + 20, first + 40, first + 60), kit.ticksOf(RaceSession.Settle.class));
        assertEquals(FUNDS + 1_000, kit.balance(jade));
        assertEquals(1, kit.writes.stream().filter(RaceSession.Settle.class::isInstance).distinct().count());
    }

    @Test
    void tenFailedSettlesEndInARefund() {
        bothStake();
        kit.fail(RaceSession.Settle.class, Status.BUSY, false, 10);
        kit.ticks(JOIN_TICKS + RACE_TICKS + 200);
        assertEquals(10, kit.count(RaceSession.Settle.class));
        assertEquals(1, kit.count(RaceSession.Refund.class));
        assertEquals(FUNDS, kit.balance(jade));
        assertEquals("The race could not be finished. Everybody gets their coins back. [New race]", lastLine(robin));
        assertFalse(kit.games.closed(Game.PIG_RACE));
    }

    @Test
    void aRefundThatKeepsFailingClosesTheRaceAndTheNextStartPaysItBackOnce() throws Exception {
        bothStake();
        kit.fail(RaceSession.Lock.class, Status.FAILED, false, 10);
        kit.fail(RaceSession.Refund.class, Status.FAILED, false, 10);
        kit.games.openRace(jade);
        kit.ticks(JOIN_TICKS + 400);
        assertTrue(kit.games.closed(Game.PIG_RACE));
        assertFalse(kit.games.closed(Game.CONNECT_FOUR));
        assertEquals(SAFE, lastLine(jade));
        assertEquals(SAFE, lastLine(robin));
        assertEquals("HALTED", GameViewKit.string(GameTags.read(GameSessionsKit.icon(jade, 36)), "phase"));

        int writes = kit.writes.size();
        kit.games.enterRace(robin, 1, 1_000);
        kit.ticks(100);
        assertEquals(writes, kit.writes.size());
        assertEquals("The pig race is closed until the next restart.", lastLine(robin));

        kit.rounds.start();
        kit.rounds.start();
        assertEquals(FUNDS, kit.balance(jade));
        assertEquals(FUNDS, kit.balance(robin));
        kit.games.joined(robin);
        kit.answers();
        assertEquals("The server stopped during the pig race. Your " + coins(1_000) + " are back.", lastLine(robin));
    }

    @Test
    void unavailableStorageClosesTheRaceAtOnce() {
        bothStake();
        kit.fail(RaceSession.Settle.class, Status.UNAVAILABLE, false, 1);
        kit.ticks(JOIN_TICKS + RACE_TICKS + 100);
        assertTrue(kit.games.closed(Game.PIG_RACE));
        assertEquals(1, kit.count(RaceSession.Settle.class));
        assertEquals(0, kit.count(RaceSession.Refund.class));
    }

    @Test
    void anEntryThatWasSavedAfterAllCounts() {
        kit.fail(RaceSession.Enter.class, Status.FAILED, true, 1);
        kit.games.enterRace(jade, 1, 1_000);
        kit.answers();
        assertEquals(1, kit.count(RaceSession.Read.class));
        assertEquals("You put " + coins(1_000) + " on Truffle.", lastLine(jade));

        kit.fail(RaceSession.Enter.class, Status.BUSY, false, 1);
        kit.games.enterRace(robin, 2, 1_000);
        kit.answers();
        assertEquals(1, kit.count(RaceSession.Read.class));
        assertEquals("The server is busy and nothing was taken. Try again.", lastLine(robin));
        assertEquals(FUNDS, kit.balance(robin));
    }

    @Test
    void theInviteLineComesOnceInTwoMinutesAndOnlyToThoseWhoWantIt() throws Exception {
        TestPlayer muted = kit.join("Sam");
        kit.muted.add(muted.getUUID());
        kit.games.enterRace(jade, 1, 1_000);
        kit.answers();
        assertEquals(List.of("A pig race starts in 10 seconds. [Pick a pig] [Stop these]"), chat(robin));
        kit.ticks(JOIN_TICKS + 5);
        kit.games.enterRace(jade, 1, 1_000);
        kit.answers();
        assertEquals(1, chat(robin).size());
        kit.ticks(2_400);
        kit.games.enterRace(jade, 1, 1_000);
        kit.answers();
        assertEquals(2, chat(robin).size());
        assertEquals(List.of(), chat(muted));
        assertTrue(chat(jade).stream().noneMatch(line -> line.contains("[Pick a pig]")));
    }

    @Test
    void afterStopNothingIsWrittenOrSaid() {
        bothStake();
        kit.fail(RaceSession.Lock.class, Status.BUSY, false, 1);
        kit.ticks(JOIN_TICKS);
        int writes = kit.writes.size();
        int lines = chat(jade).size();
        kit.games.stop();
        kit.ticks(100);
        kit.games.left(jade.getUUID());
        kit.games.joined(jade);
        kit.games.startFour(jade.getUUID(), robin.getUUID(), 1_000);
        kit.answers();
        assertEquals(writes, kit.writes.size());
        assertEquals(lines, chat(jade).size());
    }

    @Test
    void anUnexpectedErrorClosesTheGamesButNotTheServer() {
        kit.games.openRace(jade);
        kit.games.enterRace(jade, 1, 1_000);
        kit.answers();
        int writes = kit.writes.size();
        kit.broken = new IllegalStateException("test");
        kit.ticks(40);
        assertTrue(kit.games.closed(Game.PIG_RACE));
        assertTrue(kit.games.closed(Game.CONNECT_FOUR));
        assertSame(jade.inventoryMenu, jade.containerMenu);
        assertEquals("The game stopped because of an error. " + SAFE, lastLine(jade));
        assertEquals(writes, kit.writes.size());
        kit.broken = null;
        kit.rounds.start();
        assertEquals(FUNDS, kit.balance(jade));
    }

    // --- Connect four

    @Test
    void aPaidGameOpensForBothAndPaysTheWinner() throws Exception {
        start(1_000);
        assertInstanceOf(FourView.class, ((ServerMenu) jade.containerMenu).view());
        assertInstanceOf(FourView.class, ((ServerMenu) robin.containerMenu).view());
        assertEquals(FUNDS - 1_000, kit.balance(jade));
        assertTrue(kit.games.playing(jade.getUUID()));

        TestPlayer winner = win();
        TestPlayer loser = winner == jade ? robin : jade;
        assertEquals(FUNDS + 1_000, kit.balance(winner));
        assertEquals(FUNDS - 1_000, kit.balance(loser));
        assertEquals("You won against " + name(loser) + "! You get " + coins(2_000) + ".", lastLine(winner));
        assertEquals(name(winner) + " won. You lost " + coins(1_000) + ".", lastLine(loser));
        assertFalse(kit.games.playing(jade.getUUID()));
        assertEquals(0, untold());

        kit.ticks(FourSession.DONE_TICKS + 1);
        assertEquals(List.of("Jade", "Robin"), kit.lobby.stream().sorted().toList());
    }

    @Test
    void aFreeGameTouchesNoCoins() {
        start(0);
        TestPlayer winner = win();
        assertEquals("You won against " + name(winner == jade ? robin : jade) + "!", lastLine(winner));
        assertEquals(List.of(), kit.writes);
        assertEquals(FUNDS, kit.balance(jade));
    }

    @Test
    void aPlayerInAGameCannotStartAnother() throws Exception {
        TestPlayer sam = kit.join("Sam");
        start(1_000);
        assertEquals(Optional.of("Jade is already in a game."),
                kit.games.fourRefusal(sam.getUUID(), jade.getUUID(), 0));
        assertEquals(Optional.of("Robin is already in a game."),
                kit.games.fourRefusal(robin.getUUID(), sam.getUUID(), 0));
    }

    @Test
    void aPlayerWhoComesBackInTimeGetsALinkAndPlaysOn() throws Exception {
        start(1_000);
        TestPlayer first = turn();
        kit.quit(first);
        kit.ticks(300);
        assertTrue(kit.games.playing(first.getUUID()));
        TestPlayer back = kit.join(name(first));
        kit.games.joined(back);
        kit.answers();
        assertTrue(lastLine(back).endsWith(" is still running. [Back to the game]"), lastLine(back));
        assertTrue(kit.games.openFour(back));
        kit.tick();
        click(back, 1);
        kit.answers();
        assertFalse(GameTags.read(GameSessionsKit.icon(back, 8)).contains("turn"));
        assertTrue(GameTags.read(GameSessionsKit.icon(back, 46)).contains("piece"));
    }

    @Test
    void anOpenLobbyIsDrawnAgainEverySecond() {
        FakeGamesHost lobby = new FakeGamesHost();
        ServerMenu.open(jade, new GamesLobbyScreen(lobby));
        ItemStack before = GameSessionsKit.icon(jade, 4).copy();
        lobby.race = new GamesHost.Race(true, false, false, RaceView.Phase.JOINING, 400);
        kit.ticks(19);
        assertTrue(ItemStack.matches(before, GameSessionsKit.icon(jade, 4)));
        kit.tick();
        assertEquals("JOINING", GameViewKit.string(GameTags.read(GameSessionsKit.icon(jade, 4)), "racePhase"));
    }

    @Test
    void tooFewCoinsMeansNoGameAndBothAreTold() {
        kit.economy.adminRemove(Optional.empty(), robin.getUUID(), 500, UUID.randomUUID()).join();
        assertEquals(Optional.of("Robin does not have enough coins."),
                kit.games.fourRefusal(jade.getUUID(), robin.getUUID(), FUNDS));
        kit.games.startFour(jade.getUUID(), robin.getUUID(), FUNDS);
        kit.answers();
        kit.tick();
        assertEquals("The game did not start and no coins were taken. Robin does not have enough coins.", lastLine(jade));
        assertEquals("The game did not start and no coins were taken. You do not have enough coins.", lastLine(robin));
        assertFalse(kit.games.playing(jade.getUUID()));
        assertEquals(FUNDS, kit.balance(jade));
    }

    @Test
    void aStartWithoutStorageTakesNothingAndPromisesNoRefund() {
        kit.fail(FourSession.Start.class, Status.UNAVAILABLE, false, 1);
        start(1_000);
        String line = "The game did not start and no coins were taken. Games for coins are closed until the next restart.";
        assertEquals(List.of(line), chat(jade));
        assertEquals(List.of(line), chat(robin));
        assertTrue(kit.games.closed(Game.CONNECT_FOUR));
        assertFalse(kit.games.playing(jade.getUUID()));
        assertEquals(1, kit.writes.size());
        start(0);
        assertTrue(kit.games.playing(jade.getUUID()));
    }

    @Test
    void aStartThatWasSavedAfterAllIsRefundedAndTold() throws Exception {
        kit.fail(FourSession.Start.class, Status.FAILED, true, 1);
        kit.games.startFour(jade.getUUID(), robin.getUUID(), 1_000);
        kit.answers();
        assertEquals(1, kit.count(FourSession.Start.class));
        assertEquals("The game could not start. Your " + coins(1_000) + " are back.", lastLine(jade));
        assertEquals(FUNDS, kit.balance(jade));
        assertEquals(FUNDS, kit.balance(robin));
        assertEquals(0, untold());
    }

    @Test
    void aRefundThatKeepsFailingClosesOnlyPaidGames() {
        start(1_000);
        kit.fail(FourSession.Settle.class, Status.FAILED, false, 10);
        kit.fail(FourSession.Refund.class, Status.FAILED, false, 10);
        win();
        kit.ticks(400);
        assertEquals(10, kit.count(FourSession.Settle.class));
        assertEquals(10, kit.count(FourSession.Refund.class));
        assertEquals(SAFE, lastLine(jade));
        assertTrue(kit.games.closed(Game.CONNECT_FOUR));
        assertTrue(kit.games.fourRefusal(jade.getUUID(), robin.getUUID(), 1_000).isPresent());
        assertEquals(Optional.empty(), kit.games.fourRefusal(jade.getUUID(), robin.getUUID(), 0));
        kit.rounds.start();
        assertEquals(FUNDS, kit.balance(jade));
        assertEquals(FUNDS, kit.balance(robin));
    }

    @Test
    void closingTheBoardChangesNothingAndTheChatLineBringsItBack() {
        start(0);
        TestPlayer first = turn();
        first.closeContainer();
        assertEquals("Your game against " + name(first == jade ? robin : jade) + " is still running. [Back to the game]",
                lastLine(first));
        kit.ticks(400);
        assertEquals("Your turn against " + name(first == jade ? robin : jade) + ". 10 seconds left. [Back to the game]",
                lastLine(first));
        assertTrue(kit.games.openFour(first));
        int lines = chat(first).size();
        assertTrue(kit.games.openFour(first));
        assertEquals(lines, chat(first).size());
        assertInstanceOf(FourView.class, ((ServerMenu) first.containerMenu).view());
    }

    @Test
    void aSenderInAnotherMenuKeepsItAndGetsALink() {
        ServerMenu.open(jade, new Plain());
        kit.games.startFour(jade.getUUID(), robin.getUUID(), 0);
        assertInstanceOf(Plain.class, ((ServerMenu) jade.containerMenu).view());
        assertEquals("Robin accepted. Your game has started. [Open game]", lastLine(jade));
        assertInstanceOf(FourView.class, ((ServerMenu) robin.containerMenu).view());
    }

    @Test
    void aRematchOnlyAsks() {
        start(1_000);
        win();
        int writes = kit.writes.size();
        click(jade, 53);
        assertEquals(List.of("Jade Robin 1000"), kit.rematches);
        assertInstanceOf(FourView.class, ((ServerMenu) jade.containerMenu).view());
        kit.asked.add(List.of(jade.getUUID(), robin.getUUID()));
        kit.ticks(20);
        click(jade, 53);
        assertEquals(1, kit.rematches.size());
        click(robin, 53);
        assertEquals(2, kit.rematches.size());
        assertSame(robin.inventoryMenu, robin.containerMenu, "the request in chat cannot be clicked behind a menu");
        assertEquals(writes, kit.writes.size());
    }

    // --- helpers

    private static final class Plain implements MenuView {
        @Override
        public Component title() {
            return Component.literal("Plain");
        }

        @Override
        public int rows() {
            return 1;
        }

        @Override
        public void draw(MenuCanvas canvas) {
            canvas.set(0, new ItemStack(Items.STONE));
        }
    }

    private void bothStake() {
        kit.games.enterRace(jade, 1, 1_000);
        kit.answers();
        kit.games.enterRace(robin, 2, 1_000);
        kit.answers();
    }

    private void start(long stake) {
        kit.games.startFour(jade.getUUID(), robin.getUUID(), stake);
        kit.answers();
    }

    private TestPlayer turn() {
        String turn = GameTags.read(GameSessionsKit.icon(jade, 8)).contains("turn") ? "Jade" : "Robin";
        return turn.equals("Jade") ? jade : robin;
    }

    /** Whoever starts drops four pieces in the first column, the other three in the second. */
    private TestPlayer win() {
        TestPlayer first = turn();
        TestPlayer second = first == jade ? robin : jade;
        for (int move = 0; move < 7; move++) {
            kit.ticks(FourSession.GUARD_TICKS);
            click(move % 2 == 0 ? first : second, move % 2 == 0 ? 1 : 2);
        }
        kit.answers();
        return first;
    }

    private static String phase(TestPlayer player) {
        return GameViewKit.string(GameTags.read(GameSessionsKit.icon(player, 36)), "phase");
    }

    private long untold() throws Exception {
        return kit.rows("SELECT COUNT(*) FROM game_seats WHERE told = 0");
    }

    private String name(TestPlayer player) {
        return kit.name(player.getUUID());
    }

    private String coins(long amount) {
        return kit.money().format(amount);
    }
}

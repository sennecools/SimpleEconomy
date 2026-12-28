package com.simpleeconomy.ui;

import com.simpleeconomy.core.Money;
import com.simpleeconomy.games.EndReason;
import com.simpleeconomy.games.FourBoard.Cell;
import com.simpleeconomy.games.FourBoard.Piece;
import com.simpleeconomy.games.FourSession;
import com.simpleeconomy.games.FourSession.Outcome;
import com.simpleeconomy.games.FourSession.State;
import com.simpleeconomy.ui.FourView.Model;
import com.simpleeconomy.ui.FourView.Rematch;
import com.simpleeconomy.ui.FourView.Side;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FourViewTest {
    private static final UUID ME = new UUID(0, 1);
    private static final UUID JADE = new UUID(0, 2);
    private static final UUID ROUND = new UUID(1, 1);
    private static final Money MONEY = new Money(Money.DEFAULT_CURRENCY);
    private static final Cell LAST = new Cell(3, 4);

    private final FakeHost host = new FakeHost();
    private Game game;
    private GameViewKit kit;

    @BeforeAll
    static void bootstrapMinecraft() {
        MenuTestKit.bootstrap();
    }

    @BeforeEach
    void open() throws ReflectiveOperationException {
        game = new Game();
        kit = new GameViewKit(new FourView(() -> game.model(), host, MONEY));
    }

    @Test
    void boardFollowsTheLayoutOnYourTurn() {
        kit.assertItem(Items.PLAYER_HEAD, 0, 8);
        kit.assertItem(Items.GRAY_DYE, 9);
        kit.assertItem(Items.LIME_DYE, 17);
        kit.assertItem(Items.ORANGE_CONCRETE, 26);
        kit.assertItem(Items.GOLD_INGOT, 36, 44);
        kit.assertItem(Items.BARRIER, 45);
        kit.assertItem(Items.BOOK, 53);
        kit.assertItem(Items.GOLD_BLOCK, 49);
        kit.assertItem(Items.REDSTONE_BLOCK, 40);
        kit.assertItem(Items.LIGHT_BLUE_STAINED_GLASS_PANE, 46, 47, 48, 31, 50, 51, 52);
        kit.assertItem(Items.BLUE_STAINED_GLASS_PANE, 1, 7, 22, 37, 43);
        kit.assertFiller(18, 27, 35);
        assertEquals("Jade", kit.name(0));
        assertEquals("Robin", kit.name(8));
        assertEquals("Your turn", kit.name(17));
        assertEquals("22 seconds left", kit.name(26));
        assertEquals(22, kit.icon(26).getCount());
        assertEquals("Your stake: 100 coins", kit.name(44));
        assertEquals(List.of("Winner gets 200 coins"), kit.lore(36));
        assertTrue(kit.glints(40));
        assertEquals("Last move", kit.lore(40).getFirst());
        kit.assertOnlyTheClockTicks(26);
    }

    @Test
    void tagsTheInfoOnYourHeadAndTheBoardCells() {
        assertEquals("connect4", GameViewKit.string(kit.tag(8), "game"));
        assertEquals(1, GameViewKit.number(kit.tag(8), "v"));
        assertEquals(2, GameViewKit.number(kit.tag(8), "decimals"));
        assertEquals("PLAYING", GameViewKit.string(kit.tag(8), "phase"));
        assertEquals("gold", GameViewKit.string(kit.tag(8), "you"));
        assertEquals(200_00, GameViewKit.number(kit.tag(8), "pot"));
        assertEquals(ME.toString(), GameViewKit.string(kit.tag(8), "id"));
        assertTrue(kit.tag(8).contains("turn"));
        assertFalse(kit.tag(0).contains("turn"));
        assertFalse(kit.tag(0).contains("v"));
        assertEquals("red", GameViewKit.string(kit.tag(40), "piece"));
        assertEquals(3, GameViewKit.number(kit.tag(40), "col"));
        assertEquals(4, GameViewKit.number(kit.tag(40), "row"));
        assertTrue(kit.tag(40).contains("last"));
        assertFalse(kit.tag(1).contains("piece"));
        assertEquals(440, GameViewKit.number(kit.tag(26), "ticks"));
        assertEquals(600, GameViewKit.number(kit.tag(26), "of"));
        assertFalse(kit.tag(26).contains("grace"));
    }

    @Test
    void dropsFromAnySlotOfAColumn() {
        for (int slot = 0; slot < GameViewKit.SLOTS; slot++) {
            int column = slot % 9 - 1;
            boolean board = column >= 0 && column < 7;
            assertEquals(board ? "drop:" + column : slot == 45 ? "giveup" : "", kit.act(slot), "slot " + slot);
        }
        kit.click(5);
        kit.click(50);
        assertEquals(List.of("drop " + ROUND + " 4", "drop " + ROUND + " 4"), host.calls);
    }

    @Test
    void aFullColumnTakesNoClick() {
        for (int row = 0; row < 6; row++) {
            game.pieces.put(new Cell(0, row), row % 2 == 0 ? Piece.RED : Piece.GOLD);
        }
        kit.redraw();
        for (int row = 0; row < 6; row++) {
            assertEquals("", kit.act(row * 9 + 1));
            kit.click(row * 9 + 1);
        }
        assertEquals(List.of(), host.calls);
    }

    @Test
    void theOtherTurnMovesTheClockAndTakesNoDrop() {
        game.turn = Piece.RED;
        game.ticks = 200;
        kit.redraw();
        kit.assertItem(Items.RED_CONCRETE, 18);
        kit.assertFiller(26);
        assertEquals("Jade's turn", kit.name(9));
        assertEquals(10, kit.icon(18).getCount());
        assertEquals(Map.of(45, "giveup"), kit.acts());
        assertTrue(kit.display().stream().noneMatch(icon -> icon.is(Items.LIGHT_BLUE_STAINED_GLASS_PANE)));
        kit.click(5);
        assertEquals(List.of(), host.calls);
        kit.assertOnlyTheClockTicks(18);

        game.ticks = 201;
        kit.redraw();
        kit.assertItem(Items.ORANGE_CONCRETE, 18);
    }

    @Test
    void aSecondChangesOnlyTheClock() {
        List<ItemStack> before = kit.display();
        game.ticks -= 20;
        kit.redraw();
        assertEquals(Set.of(26), kit.changedSince(before));
    }

    @Test
    void showsHowLongALostConnectionMayTake() {
        game.turn = Piece.RED;
        game.jadeOnline = false;
        game.jadeGrace = 440;
        kit.redraw();
        kit.assertItem(Items.ORANGE_DYE, 9);
        assertEquals("Jade lost connection. 22 s to come back.", kit.name(9));
        assertEquals(440, GameViewKit.number(kit.tag(18), "grace"));

        game.turn = Piece.GOLD;
        kit.redraw();
        assertEquals("Jade lost connection.", kit.name(9));
        assertFalse(kit.tag(26).contains("grace"));
    }

    @Test
    void askingTwiceToGiveUpIsLeftToTheSession() {
        kit.click(45);
        game.armed = true;
        kit.redraw();
        assertEquals("Click again to give up", kit.name(45));
        kit.click(45);
        assertEquals(List.of("giveUp " + ROUND, "giveUp " + ROUND), host.calls);
    }

    @Test
    void settlingShowsTheLineButNoResult() {
        winWith(Piece.GOLD, State.SETTLING);
        kit.redraw();
        for (int slot : new int[] {46, 47, 48, 49}) {
            assertTrue(kit.glints(slot));
            assertTrue(kit.lore(slot).contains("Winning line"));
            assertTrue(kit.tag(slot).contains("win"));
        }
        assertFalse(kit.glints(40));
        assertEquals("Last move", kit.lore(40).getFirst());
        kit.assertFiller(18, 26, 45);
        assertEquals(Map.of(), kit.acts());
        assertFalse(kit.tag(8).contains("won"));
        assertFalse(kit.tag(8).contains("result"));
        assertTrue(kit.texts().stream().noneMatch(text -> text.contains("won")));
    }

    @Test
    void doneShowsTheResultAndAsksForARematch() {
        winWith(Piece.GOLD, State.DONE);
        game.received = OptionalLong.of(200_00);
        kit.redraw();
        kit.assertItem(Items.LIME_DYE, 17);
        kit.assertItem(Items.GRAY_DYE, 9);
        kit.assertItem(Items.ARROW, 45);
        kit.assertItem(Items.LIME_CONCRETE, 53);
        kit.assertFiller(18, 26);
        assertEquals("You won 200 coins", kit.name(17));
        assertEquals("won", GameViewKit.string(kit.tag(8), "result"));
        assertEquals(200_00, GameViewKit.number(kit.tag(8), "won"));
        assertEquals(List.of("Same stake: 100 coins", "Jade must accept in chat"), kit.lore(53));
        assertEquals(Map.of(45, "back", 53, "rematch"), kit.acts());
        kit.click(53);
        kit.click(45);
        assertEquals(List.of("rematch " + ROUND, "back"), host.calls);

        game.rematch = Rematch.WAITING;
        kit.redraw();
        assertEquals("Waiting for Jade", kit.name(53));
        assertEquals(Map.of(45, "back"), kit.acts());
    }

    @Test
    void saysHowYouLostOrGotYourCoinsBack() {
        winWith(Piece.RED, State.DONE);
        game.outcome = Optional.of(new Outcome(Optional.of(Piece.RED), EndReason.OUT_OF_TIME));
        game.received = OptionalLong.of(0);
        kit.redraw();
        assertEquals("Jade won", kit.name(9));
        assertEquals("You lost 100 coins", kit.name(17));
        assertEquals(List.of("You ran out of time."), kit.lore(17));

        game.received = OptionalLong.of(100_00);
        game.outcome = Optional.of(new Outcome(Optional.empty(), EndReason.DRAW));
        kit.redraw();
        kit.assertItem(Items.GRAY_DYE, 9, 17);
        assertEquals("Draw", kit.name(17));
        assertEquals("draw", GameViewKit.string(kit.tag(8), "result"));

        game.outcome = Optional.of(new Outcome(Optional.empty(), EndReason.NOT_SAVED));
        kit.redraw();
        assertEquals("The game could not be finished", kit.name(17));
        assertEquals(List.of("You get your 100 coins back."), kit.lore(17));
        assertEquals("back", GameViewKit.string(kit.tag(8), "result"));
    }

    @Test
    void aFreeGameNeverMentionsCoins() {
        game.stake = 0;
        for (State state : List.of(State.PLAYING, State.SETTLING, State.DONE)) {
            winWith(Piece.GOLD, state);
            kit.redraw();
            kit.assertFiller(36, 44);
            for (String text : kit.texts()) {
                assertFalse(text.toLowerCase().matches(".*(coin|stake|fee|pot).*"), text);
            }
            for (String field : List.of("pot", "stake", "would", "won")) {
                assertFalse(kit.tag(8).contains(field), field);
            }
        }
        assertEquals("You won", kit.name(17));
        assertEquals("Free game", kit.lore(53).getFirst());
    }

    @Test
    void readsARunningSession() throws ReflectiveOperationException {
        FourSession session = new FourSession(ROUND, JADE, ME, 0, new FourSession.Rules(600, 200, 600));
        session.start();
        for (int tick = 0; tick < 10; tick++) {
            session.tick(player -> true);
        }
        assertFalse(session.drop(JADE, 6).isEmpty());
        Model model = Model.of(session, ME, id -> id.equals(ME) ? "Robin" : "Jade", Rematch.ASK);

        assertEquals(Map.of(new Cell(6, 5), Piece.RED), model.pieces());
        assertEquals(Piece.GOLD, model.turn());
        assertEquals("Robin", model.you().name());
        assertEquals(Piece.RED, model.other().piece());
        GameViewKit running = new GameViewKit(new FourView(() -> model, host, MONEY));
        running.assertItem(Items.REDSTONE_BLOCK, 52);
        running.assertItem(Items.LIGHT_BLUE_STAINED_GLASS_PANE, 43);
        running.assertItem(Items.ORANGE_CONCRETE, 26);
    }

    @Test
    void refusesAResultBeforeItIsSaved() {
        game.received = OptionalLong.of(200_00);
        assertThrows(IllegalArgumentException.class, () -> game.model());
    }

    @Test
    void closingOnlyTellsTheHost() {
        kit.player.closeContainer();
        assertEquals(List.of("closed " + ROUND), host.calls);
    }

    @Test
    void noClickMovesAnItem() {
        kit.assertNoClickMovesAnItem();
    }

    private void winWith(Piece piece, State state) {
        for (int column = 0; column < 4; column++) {
            Cell cell = new Cell(column, 5);
            game.pieces.put(cell, piece);
            game.winning.add(cell);
        }
        game.state = state;
        game.outcome = state == State.PLAYING ? Optional.empty()
                : Optional.of(new Outcome(Optional.of(piece), EndReason.FINISHED));
    }

    private static final class Game {
        private State state = State.PLAYING;
        private final Map<Cell, Piece> pieces = new HashMap<>(Map.of(new Cell(3, 5), Piece.GOLD, LAST, Piece.RED));
        private final Set<Cell> winning = new HashSet<>();
        private Piece turn = Piece.GOLD;
        private int ticks = 440;
        private long stake = 100_00;
        private boolean armed;
        private boolean jadeOnline = true;
        private int jadeGrace = 600;
        private Optional<Outcome> outcome = Optional.empty();
        private OptionalLong received = OptionalLong.empty();
        private Rematch rematch = Rematch.ASK;

        private Model model() {
            return new Model(state, ROUND, pieces, Optional.of(LAST), winning,
                    new Side(ME, "Robin", Piece.GOLD, true, 600), new Side(JADE, "Jade", Piece.RED, jadeOnline, jadeGrace),
                    turn, ticks, 600, 200, stake, stake * 2, armed, outcome, received, rematch);
        }
    }

    private static final class FakeHost implements FourView.Host {
        private final List<String> calls = new ArrayList<>();

        @Override
        public void drop(ServerPlayer player, UUID round, int column) {
            calls.add("drop " + round + " " + column);
        }

        @Override
        public void giveUp(ServerPlayer player, UUID round) {
            calls.add("giveUp " + round);
        }

        @Override
        public void rematch(ServerPlayer player, UUID round) {
            calls.add("rematch " + round);
        }

        @Override
        public void back(ServerPlayer player) {
            calls.add("back");
        }

        @Override
        public void closed(ServerPlayer player, UUID round) {
            calls.add("closed " + round);
        }
    }
}

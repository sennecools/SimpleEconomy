package com.simpleeconomy.ui;

import com.simpleeconomy.core.Money;
import com.simpleeconomy.games.EndReason;
import com.simpleeconomy.games.RaceTarget;
import com.simpleeconomy.ui.RaceView.Backer;
import com.simpleeconomy.ui.RaceView.Finish;
import com.simpleeconomy.ui.RaceView.Model;
import com.simpleeconomy.ui.RaceView.Phase;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RaceViewTest {
    private static final UUID ME = new UUID(0, 1);
    private static final UUID ROUND = new UUID(1, 1);
    private static final UUID NEXT = new UUID(1, 2);
    private static final Money MONEY = new Money(Money.DEFAULT_CURRENCY);
    private static final List<Integer> START = List.of(0, 0, 0, 0);

    private FakeHost host;
    private RaceView view;
    private GameViewKit kit;

    @BeforeAll
    static void bootstrapMinecraft() {
        MenuTestKit.bootstrap();
    }

    @BeforeEach
    void open() throws ReflectiveOperationException {
        host = new FakeHost(joining(false, others()));
        view = new RaceView(ME, "Robin", host, MONEY);
        kit = new GameViewKit(view);
    }

    @Test
    void joinScreenFollowsTheLayout() {
        kit.assertItem(Items.PLAYER_HEAD, 0, 9, 18, 27, 40);
        kit.assertItem(Items.RED_STAINED_GLASS_PANE, 1, 2, 3, 4, 5, 6, 7);
        kit.assertItem(Items.LIGHT_BLUE_STAINED_GLASS_PANE, 10, 16);
        kit.assertItem(Items.LIME_STAINED_GLASS_PANE, 19, 25);
        kit.assertItem(Items.YELLOW_STAINED_GLASS_PANE, 28, 34);
        kit.assertItem(Items.WHITE_CONCRETE, 8, 26);
        kit.assertItem(Items.BLACK_CONCRETE, 17, 35);
        kit.assertItem(Items.GOLD_INGOT, 36);
        kit.assertItem(Items.ORANGE_CONCRETE, 44);
        kit.assertItem(Items.ARROW, 45);
        kit.assertItem(Items.BOOK, 46);
        kit.assertItem(Items.GOLD_BLOCK, 47);
        kit.assertItem(Items.GOLD_NUGGET, 48, 49, 50);
        kit.assertItem(Items.NAME_TAG, 51);
        kit.assertItem(Items.GRAY_CONCRETE, 53);
        kit.assertFiller(37, 38, 39, 41, 42, 43, 52);
        assertEquals("Pig race", view.title().getString());
        assertEquals("Pick a pig first", kit.name(53));
        assertEquals("Race starts in 24 seconds", kit.name(44));
        assertEquals(24, kit.icon(44).getCount());
        assertEquals(List.of("5 players are in"), kit.lore(44));
        assertEquals("750 coins in the pot", kit.name(36));
        for (int slot = 0; slot < 36; slot++) {
            assertEquals("pick:" + (slot / 9 + 1), kit.act(slot));
            assertEquals(kit.name(slot / 9 * 9), kit.name(slot));
            assertEquals(kit.lore(slot / 9 * 9), kit.lore(slot));
        }
        assertEquals(Map.of(45, "back", 47, "stake:1000", 48, "stake:5000", 49, "stake:10000", 50, "stake:25000",
                51, "other"), below(36));
    }

    @Test
    void namesTheLargestBackersFirstAndCountsTheRest() {
        assertEquals(List.of("Click to pick", "You would get 12.67 coins", "D: 300 coins", "B: 200 coins",
                "A: 50 coins", "+1 more", "Total: 590 coins"), kit.lore(3));
        assertEquals(590_00, GameViewKit.number(kit.tag(0), "total"));
        assertEquals(4, GameViewKit.number(kit.tag(0), "count"));
        assertEquals(12_67, GameViewKit.number(kit.tag(0), "would"));
        assertEquals(List.of("Click to pick", "You would get 760 coins", "Nobody backs this pig"), kit.lore(20));
    }

    @Test
    void picksWithAnyLaneSlotAndPutsTheStakeOnThatPig() {
        kit.click(13);
        assertTrue(kit.glints(9));
        assertEquals("Your pick", kit.lore(9).getFirst());
        assertEquals("Put 10 on Biscuit", kit.name(53));
        assertEquals(List.of(), host.calls);

        kit.click(49);
        assertEquals("Put 100 on Biscuit", kit.name(53));
        kit.click(53);

        assertEquals(List.of("enter Expected[round=" + ROUND + "] 2 10000"), host.calls);
    }

    @Test
    void opensANewRaceOnlyFromTheEmptyScreen() {
        host.model = model(Phase.IDLE, new RaceTarget.Open(NEXT), 0, List.of(), List.of(), false, Optional.empty());
        kit.redraw();
        host.tick += 10;
        assertEquals("Back a pig to start a race", kit.name(44));
        assertEquals(1, kit.icon(44).getCount());
        assertFalse(kit.tag(36).contains("round"));

        kit.click(27);
        kit.click(53);

        assertEquals(List.of("enter Open[newRound=" + NEXT + "] 4 1000"), host.calls);
    }

    @Test
    void addsOrTakesBackOnceYouAreIn() {
        host.model = joining(false, withMe(2, 100_00));
        kit.redraw();
        host.tick += 10;

        assertEquals("Your pig", kit.lore(9).getFirst());
        assertTrue(kit.glints(9));
        assertEquals("Take back your 100 coins", kit.name(52));
        assertEquals("Add 10 to Biscuit", kit.name(53));
        assertEquals(2, GameViewKit.number(kit.tag(36), "decimals"));
        assertEquals(2, GameViewKit.number(kit.tag(36), "you"));
        assertEquals(100_00, GameViewKit.number(kit.tag(36), "stake"));
        assertEquals(Set.of(45, 47, 48, 49, 50, 51, 52, 53), kit.acts().keySet());
        kit.click(0);
        assertEquals("Add 10 to Biscuit", kit.name(53));

        kit.click(52);
        kit.click(53);
        assertEquals(List.of("leave " + ROUND, "enter Expected[round=" + ROUND + "] 2 1000"), host.calls);
    }

    @Test
    void keepsTheTotalUnderTheMaximum() {
        host.model = joining(false, withMe(2, 960_00));
        kit.redraw();
        kit.assertItem(Items.GOLD_BLOCK, 47);
        kit.assertFiller(48, 49, 50);

        host.model = joining(false, withMe(2, 1000_00));
        kit.redraw();
        kit.assertFiller(47, 48, 49, 50);
        assertEquals("You have the maximum stake", kit.name(53));
        assertEquals(Map.of(45, "back", 52, "leave"), kit.acts());
    }

    @Test
    void refusesEverythingWhileAStakeIsBeingSaved() {
        kit.click(9);
        host.model = joining(true, others());
        kit.redraw();
        host.tick += 10;

        assertEquals("One moment...", kit.name(52));
        assertEquals("One moment...", kit.name(53));
        assertEquals(Map.of(45, "back"), kit.acts());
        for (int slot = 0; slot < GameViewKit.SLOTS; slot++) {
            if (slot != 45) {
                kit.click(slot);
            }
        }
        assertEquals(List.of(), host.calls);
        assertTrue(kit.glints(9));
    }

    @Test
    void ignoresClicksForTenTicksAfterAnAnswer() {
        kit.click(9);
        kit.click(53);
        host.model = joining(true, others());
        kit.redraw();
        host.tick += 3;
        host.model = joining(false, withMe(2, 10_00));
        kit.redraw();
        host.calls.clear();

        host.tick += 9;
        kit.click(53);
        kit.click(52);
        assertEquals(List.of(), host.calls);

        host.tick++;
        kit.click(53);
        assertEquals(1, host.calls.size());
    }

    @Test
    void ignoresClicksForTenTicksAfterTheRoundChanged() {
        kit.click(9);
        host.model = model(Phase.JOINING, new RaceTarget.Expected(NEXT), 480, List.of(), others(), false, Optional.empty());
        kit.redraw();
        host.tick += 9;
        kit.click(53);
        assertEquals(List.of(), host.calls);
        host.tick++;
        kit.click(53);
        assertEquals(List.of("enter Expected[round=" + NEXT + "] 2 1000"), host.calls);
    }

    @Test
    void aFrameChangesTheClockAndOnlyPigsThatMoveAColumn() {
        host.model = running(200, List.of(130, 260, 380, 510));
        kit.redraw();
        kit.assertItem(Items.PLAYER_HEAD, 1, 11, 21, 31);
        kit.assertItem(Items.RED_STAINED_GLASS_PANE, 0);
        kit.assertItem(Items.DIRT_PATH, 2, 7, 12, 22, 32);
        kit.assertItem(Items.WHITE_CONCRETE, 8);
        assertEquals(List.of(130, 260, 380, 510), GameViewKit.numbers(kit.tag(44), "pos"));
        List<ItemStack> before = kit.display();

        host.model = running(196, List.of(140, 270, 390, 630));
        kit.redraw();

        assertEquals(Set.of(31, 32, 44), kit.changedSince(before));
        assertEquals(Map.of(45, "back"), kit.acts());
        kit.assertFiller(47, 48, 49, 50, 51, 52, 53);
        kit.assertOnlyTheClockTicks(44);
    }

    @Test
    void showsNoResultBeforeItIsSaved() {
        for (Phase phase : List.of(Phase.CLOSING, Phase.LOCKING, Phase.RUNNING, Phase.SETTLING)) {
            List<Integer> positions = phase == Phase.CLOSING || phase == Phase.LOCKING ? List.of() : List.of(985, 900, 960, 880);
            host.model = model(phase, new RaceTarget.Expected(ROUND), 0, positions, withMe(2, 100_00), false, Optional.empty());
            kit.redraw();
            for (int slot = 0; slot < GameViewKit.SLOTS; slot++) {
                for (String field : List.of("rank", "won", "result", "payout")) {
                    assertFalse(kit.tag(slot).toString().contains(field), field + " in slot " + slot);
                }
            }
            kit.assertItem(Items.WHITE_CONCRETE, 8, 26);
            kit.assertItem(Items.BLACK_CONCRETE, 17, 35);
            assertTrue(kit.name(40).startsWith("If Biscuit wins, you get "), kit.name(40));
        }
        assertEquals("Photo finish...", kit.name(44));
        assertThrows(IllegalArgumentException.class, () -> running(0, List.of(1000, 900, 960, 880)));
        assertThrows(IllegalArgumentException.class, () -> model(Phase.SETTLING, new RaceTarget.Expected(ROUND), 0,
                START, List.of(), false, Optional.of(new Finish(OptionalInt.of(1), EndReason.FINISHED))));
        assertThrows(IllegalArgumentException.class, () -> joining(false, List.of(new Backer(ME, "Robin", 1, 10, 20))));
    }

    @Test
    void finishKeepsTheClockAndPutsOnlyTheWinnerOnTheLine() {
        host.model = finished(2, EndReason.FINISHED, List.of(985, 1000, 960, 880),
                List.of(new Backer(ME, "Robin", 2, 100_00, 400_00), new Backer(new UUID(0, 9), "Jade", 1, 300_00, 0)));
        kit.redraw();

        kit.assertItem(Items.PLAYER_HEAD, 7, 17, 25, 34);
        assertTrue(kit.glints(17));
        assertFalse(kit.glints(7));
        assertEquals("1st place", kit.lore(9).getFirst());
        assertEquals("2nd place", kit.lore(0).getFirst());
        assertTrue(kit.lore(9).contains("Robin gets 400 coins"));
        assertTrue(kit.lore(0).contains("Jade lost 300 coins"));
        assertEquals("The race is over", kit.name(44));
        assertEquals(1, kit.icon(44).getCount());
        assertEquals(List.of(985, 1000, 960, 880), GameViewKit.numbers(kit.tag(44), "pos"));
        assertEquals("You got 400 coins", kit.name(40));
        assertEquals("won", GameViewKit.string(kit.tag(36), "result"));
        assertEquals(400_00, GameViewKit.number(kit.tag(36), "won"));
        assertEquals(1, GameViewKit.number(kit.tag(17), "rank"));
        assertEquals(4, GameViewKit.number(kit.tag(34), "rank"));
        assertEquals(Map.of(45, "back", 53, "new"), kit.acts());
    }

    @Test
    void newRaceShowsTheJoinScreenWithoutAStake() {
        host.model = finished(1, EndReason.FINISHED, List.of(1000, 985, 960, 880), withMe(2, 100_00));
        kit.redraw();
        host.next = model(Phase.IDLE, new RaceTarget.Open(NEXT), 0, List.of(), List.of(), false, Optional.empty());
        host.tick += 10;
        assertEquals("You lost 100 coins", kit.name(40));

        kit.click(53);
        assertEquals("Pick a pig first", kit.name(53));
        kit.click(0);
        kit.click(53);
        assertEquals(List.of(), host.calls);
        kit.click(49);
        host.tick += 10;
        kit.click(53);
        assertEquals(List.of("enter Open[newRound=" + NEXT + "] 1 10000"), host.calls);
    }

    @Test
    void saysWhyEverybodyGetsTheirCoinsBack() {
        host.model = finished(0, EndReason.TOO_FEW_PIGS, START, withMe(2, 100_00));
        kit.redraw();
        kit.assertItem(Items.PLAYER_HEAD, 0, 9, 18, 27);
        assertEquals("You get your 100 coins back", kit.name(40));
        assertEquals(List.of("Only one pig was backed.", "Everybody gets their coins back."), kit.lore(44));
        assertEquals("back", GameViewKit.string(kit.tag(36), "result"));
        assertEquals(100_00, GameViewKit.number(kit.tag(36), "won"));
        for (int slot = 0; slot < 36; slot++) {
            assertFalse(kit.glints(slot));
            assertFalse(kit.tag(slot).contains("rank"));
        }

        host.model = finished(4, EndReason.NOBODY_BACKED_WINNER, List.of(985, 900, 960, 1000), withMe(2, 100_00));
        kit.redraw();
        assertEquals("Nobody backed Turbo.", kit.lore(44).getFirst());
        assertTrue(kit.glints(35));

        host.model = finished(0, EndReason.NOT_SAVED, List.of(985, 900, 960, 880), withMe(2, 100_00));
        kit.redraw();
        assertEquals("The race could not be finished.", kit.lore(44).getFirst());
        assertTrue(kit.texts().stream().noneMatch(text -> text.contains("wins")));
    }

    @Test
    void closedRaceKeepsOnlyBack() {
        host.model = model(Phase.HALTED, new RaceTarget.Expected(ROUND), 0, List.of(), withMe(2, 100_00), false, Optional.empty());
        kit.redraw();
        kit.assertItem(Items.BARRIER, 36);
        assertEquals("Race unavailable", kit.name(36));
        assertTrue(kit.lore(36).contains("Pending stakes are held for recovery"));
        assertEquals("HALTED", GameViewKit.string(kit.tag(36), "phase"));
        assertEquals(Map.of(45, "back"), kit.acts());
        for (int slot = 0; slot < GameViewKit.SLOTS; slot++) {
            if (slot != 36 && slot != 45) {
                kit.assertFiller(slot);
            }
        }
    }

    @Test
    void leavesOutPresetsOutsideTheLimits() throws ReflectiveOperationException {
        host.model = new Model(Phase.JOINING, new RaceTarget.Expected(ROUND), 480, 800, List.of(), List.of(), 0,
                20_00, 100_00, false, Optional.empty());
        kit = new GameViewKit(new RaceView(ME, "Robin", host, MONEY));
        kit.assertFiller(47, 50);
        kit.assertItem(Items.GOLD_BLOCK, 48);
        assertEquals("stake:10000", kit.act(49));
    }

    @Test
    void keepsTheTypedAmountButSaysThatTheRaceChanged() {
        kit.click(9);
        view.reopen(kit.player, new RaceTarget.Expected(ROUND), 75_00);
        assertEquals("Put 75 on Biscuit", kit.name(53));
        assertTrue(kit.glints(51));
        assertEquals("Now: 75 coins", kit.lore(51).getFirst());
        assertEquals(0, kit.player.messages.size());

        host.model = model(Phase.JOINING, new RaceTarget.Expected(NEXT), 480, List.of(), others(), false, Optional.empty());
        view.reopen(kit.player, new RaceTarget.Expected(ROUND), 80_00);
        assertEquals("Another race has opened. Check it and press again.", kit.player.messages.getLast().getString());
        assertEquals("Put 80 on Biscuit", kit.name(53));

        host.model = running(200, START);
        view.reopen(kit.player, new RaceTarget.Expected(ROUND), 80_00);
        assertEquals("The race has already started. No coins were taken.", kit.player.messages.getLast().getString());
        assertEquals(List.of(), host.calls);
    }

    @Test
    void noClickMovesAnItem() {
        host.model = running(200, List.of(130, 260, 380, 510));
        kit.redraw();
        kit.assertNoClickMovesAnItem();
    }

    @Test
    void showsAtMostSixtyFourButNamesTheSeconds() {
        host.model = model(Phase.JOINING, new RaceTarget.Expected(ROUND), 2000, List.of(), others(), false, Optional.empty());
        kit.redraw();
        assertEquals(64, kit.icon(44).getCount());
        assertEquals("Race starts in 100 seconds", kit.name(44));
    }

    private Map<Integer, String> below(int first) {
        Map<Integer, String> acts = kit.acts();
        acts.keySet().removeIf(slot -> slot < first);
        return acts;
    }

    private static List<Backer> others() {
        return List.of(backer(11, "A", 1, 50_00), backer(12, "B", 1, 200_00), backer(13, "C", 1, 40_00),
                backer(14, "D", 1, 300_00), backer(15, "E", 2, 160_00));
    }

    private static List<Backer> withMe(int pig, long stake) {
        List<Backer> backers = new ArrayList<>(others());
        backers.add(new Backer(ME, "Robin", pig, stake, 0));
        return backers;
    }

    private static Backer backer(int id, String name, int pig, long stake) {
        return new Backer(new UUID(0, id), name, pig, stake, 0);
    }

    private static Model joining(boolean pending, List<Backer> backers) {
        return model(Phase.JOINING, new RaceTarget.Expected(ROUND), 480, List.of(), backers, pending, Optional.empty());
    }

    private static Model running(int ticks, List<Integer> positions) {
        return model(Phase.RUNNING, new RaceTarget.Expected(ROUND), ticks, positions, withMe(2, 100_00), false, Optional.empty());
    }

    private static Model finished(int winner, EndReason reason, List<Integer> positions, List<Backer> backers) {
        return model(Phase.DONE, new RaceTarget.Expected(ROUND), 0, positions, backers, false,
                Optional.of(new Finish(winner == 0 ? OptionalInt.empty() : OptionalInt.of(winner), reason)));
    }

    private static Model model(Phase phase, RaceTarget target, int ticks, List<Integer> positions,
                               List<Backer> backers, boolean pending, Optional<Finish> finish) {
        return new Model(phase, target, ticks, 800, positions, backers, 0, 10_00, 1000_00, pending, finish);
    }

    private static final class FakeHost implements RaceView.Host {
        private final List<String> calls = new ArrayList<>();
        private Model model;
        private Model next;
        private long tick = 100;

        private FakeHost(Model model) {
            this.model = model;
        }

        @Override
        public Model race(Optional<UUID> dismissed) {
            return dismissed.equals(Optional.of(ROUND)) && model.phase() == Phase.DONE ? next : model;
        }

        @Override
        public long tick() {
            return tick;
        }

        @Override
        public void enter(ServerPlayer player, RaceTarget target, int pig, long amount) {
            calls.add("enter " + target + " " + pig + " " + amount);
        }

        @Override
        public void leave(ServerPlayer player, UUID round) {
            calls.add("leave " + round);
        }

        @Override
        public void back(ServerPlayer player) {
            calls.add("back");
        }
    }
}

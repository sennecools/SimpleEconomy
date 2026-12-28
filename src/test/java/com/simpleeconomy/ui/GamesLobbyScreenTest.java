package com.simpleeconomy.ui;

import com.simpleeconomy.ui.MenuTestKit.TestPlayer;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static com.simpleeconomy.ui.FakeGamesHost.click;
import static com.simpleeconomy.ui.FakeGamesHost.icon;
import static com.simpleeconomy.ui.FakeGamesHost.lore;
import static com.simpleeconomy.ui.FakeGamesHost.menu;
import static com.simpleeconomy.ui.FakeGamesHost.name;
import static com.simpleeconomy.ui.FakeGamesHost.slotsWithAct;
import static com.simpleeconomy.ui.FakeGamesHost.tag;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GamesLobbyScreenTest {
    private final FakeGamesHost host = new FakeGamesHost();
    private TestPlayer player;

    @BeforeAll
    static void bootstrapMinecraft() {
        MenuTestKit.bootstrap();
    }

    @BeforeEach
    void openLobby() throws ReflectiveOperationException {
        player = TestPlayer.create();
        ServerMenu.open(player, new GamesLobbyScreen(host));
    }

    @Test
    void placesEverythingAsInTheChestLayout() {
        assertEquals("Games", menu(player).view().title().getString());
        assertEquals(6, menu(player).getRowCount());
        assertTrue(icon(player, 4).is(Items.NETHER_STAR));
        assertTrue(icon(player, 20).is(Items.SUNFLOWER));
        assertTrue(icon(player, 22).is(Items.PLAYER_HEAD));
        assertTrue(icon(player, 24).is(Items.GOLD_BLOCK));
        assertTrue(icon(player, 45).is(Items.ARROW));
        assertTrue(icon(player, 53).is(Items.LIME_DYE));
        Set<Integer> used = Set.of(4, 20, 22, 24, 45, 53);
        for (int slot = 0; slot < 54; slot++) {
            assertEquals(!used.contains(slot), icon(player, slot).is(Items.GRAY_STAINED_GLASS_PANE), "slot " + slot);
        }
    }

    @Test
    void tagsTheInfoItemAndEveryButton() {
        host.race = new GamesHost.Race(true, false, false, RaceView.Phase.JOINING, 470);
        host.ownGame = true;
        ServerMenu.redraw(player);

        assertEquals(IntTag.valueOf(1), tag(player, 4, "v"));
        assertEquals(IntTag.valueOf(2), tag(player, 4, "decimals"));
        assertEquals(StringTag.valueOf("lobby"), tag(player, 4, "game"));
        assertEquals(StringTag.valueOf("JOINING"), tag(player, 4, "racePhase"));
        assertEquals(IntTag.valueOf(470), tag(player, 4, "raceTicks"));
        assertEquals(ByteTag.valueOf(true), tag(player, 4, "invites"));
        assertEquals(ByteTag.valueOf(true), tag(player, 4, "playing"));
        assertEquals(StringTag.valueOf("coinflip"), tag(player, 20, "act"));
        assertEquals(StringTag.valueOf("race"), tag(player, 22, "act"));
        assertEquals(StringTag.valueOf("connect4"), tag(player, 24, "act"));
        assertEquals(StringTag.valueOf("back"), tag(player, 45, "act"));
        assertEquals(StringTag.valueOf("invites"), tag(player, 53, "act"));
        assertEquals(Set.of(20, 22, 24, 45, 53), slotsWithAct(player));
    }

    @Test
    void saysWhatTheRaceIsDoing() {
        assertRace(RaceView.Phase.IDLE, 0, "Back a pig to start a race");
        assertRace(RaceView.Phase.JOINING, 480, "Race starts in 24 seconds");
        assertRace(RaceView.Phase.JOINING, 21, "Race starts in 2 seconds");
        assertRace(RaceView.Phase.JOINING, 20, "Race starts in 1 second");
        assertRace(RaceView.Phase.CLOSING, 0, "The race is starting...");
        assertRace(RaceView.Phase.LOCKING, 0, "The race is starting...");
        assertRace(RaceView.Phase.RUNNING, 100, "Racing now, 5 seconds to go");
        assertRace(RaceView.Phase.SETTLING, 0, "Photo finish...");
        assertRace(RaceView.Phase.DONE, 100, "The race is over");
    }

    @Test
    void closesTheRaceUntilTheNextRestart() {
        host.race = new GamesHost.Race(true, true, true, RaceView.Phase.HALTED, 0);
        ServerMenu.redraw(player);
        assertTrue(icon(player, 22).is(Items.BARRIER));
        assertEquals("Race unavailable", name(player, 22));
        assertEquals(List.of("Pending stakes are held for recovery"), lore(player, 22));
        click(player, 22);
        assertEquals(List.of(), host.opened);

        host.race = new GamesHost.Race(true, true, false, RaceView.Phase.HALTED, 0);
        ServerMenu.redraw(player);
        assertEquals(List.of(), lore(player, 22));
    }

    @Test
    void graysOutEveryGameThatIsSwitchedOff() {
        host.coinflip = false;
        host.race = new GamesHost.Race(false, false, false, RaceView.Phase.IDLE, 0);
        host.four = new GamesHost.Four(false, true, 1_000, 10_000);
        ServerMenu.redraw(player);

        for (int slot : List.of(20, 22, 24)) {
            assertTrue(icon(player, slot).is(Items.GRAY_DYE));
            assertEquals(List.of("Not available now"), lore(player, slot));
            click(player, slot);
        }
        assertEquals(Set.of(45, 53), slotsWithAct(player));
        assertEquals(List.of(), host.opened);
        assertInstanceOf(GamesLobbyScreen.class, menu(player).view());
    }

    @Test
    void goesBackToARunningGameEvenWhenConnectFourIsOff() {
        host.ownGame = true;
        host.four = new GamesHost.Four(false, false, 1_000, 10_000);
        ServerMenu.redraw(player);

        assertEquals(List.of("Back to your game"), lore(player, 24));
        click(player, 24);
        assertEquals(List.of("four"), host.opened);
    }

    @Test
    void opensThePlayerChoiceWithoutAGame() {
        assertEquals(List.of("Paid or free"), lore(player, 24));
        click(player, 24);
        assertInstanceOf(FourInviteScreen.class, menu(player).view());
    }

    @Test
    void saysThatOnlyFreeGamesAreLeft() {
        host.four = new GamesHost.Four(true, false, 1_000, 10_000);
        ServerMenu.redraw(player);
        assertEquals(List.of("Free games only"), lore(player, 24));
        assertEquals(StringTag.valueOf("connect4"), tag(player, 24, "act"));
    }

    @Test
    void opensTheRace() {
        click(player, 22);
        assertEquals(List.of("race"), host.opened);
    }

    @Test
    void switchesTheInvitesAndShowsWhatIsReallySet() {
        assertEquals("Chat invites: On", name(player, 53));
        click(player, 53);
        assertEquals("Chat invites: Off", name(player, 53));
        assertTrue(icon(player, 53).is(Items.GRAY_DYE));
        assertEquals(ByteTag.valueOf(false), tag(player, 4, "invites"));

        host.savesInvites = false;
        click(player, 53);
        assertEquals("Chat invites: Off", name(player, 53));
    }

    @Test
    void givesNothingAwayWithAnyClick() {
        host.savesInvites = false;
        List<ItemStack> before = player.contents();
        ServerMenu menu = menu(player);
        for (ClickType type : ClickType.values()) {
            for (int button = 0; button < 3; button++) {
                for (int slot = 0; slot < 54; slot++) {
                    if (!Set.of(20, 24, 45).contains(slot)) {
                        menu.clicked(slot, button, type, player);
                    }
                }
            }
        }
        assertTrue(menu.getCarried().isEmpty());
        player.assertContents(before, "clicking the lobby");
    }

    private void assertRace(RaceView.Phase phase, int ticks, String line) {
        host.race = new GamesHost.Race(true, false, false, phase, ticks);
        ServerMenu.redraw(player);
        assertEquals(List.of(line), lore(player, 22));
    }
}

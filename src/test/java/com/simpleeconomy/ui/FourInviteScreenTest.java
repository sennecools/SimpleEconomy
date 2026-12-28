package com.simpleeconomy.ui;

import com.simpleeconomy.ui.MenuTestKit.TestPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.simpleeconomy.ui.FakeGamesHost.click;
import static com.simpleeconomy.ui.FakeGamesHost.icon;
import static com.simpleeconomy.ui.FakeGamesHost.lore;
import static com.simpleeconomy.ui.FakeGamesHost.menu;
import static com.simpleeconomy.ui.FakeGamesHost.name;
import static com.simpleeconomy.ui.FakeGamesHost.slotsWithAct;
import static com.simpleeconomy.ui.FakeGamesHost.tag;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FourInviteScreenTest {
    private final FakeGamesHost host = new FakeGamesHost();
    private TestPlayer player;

    @BeforeAll
    static void bootstrapMinecraft() {
        MenuTestKit.bootstrap();
    }

    @BeforeEach
    void createPlayer() throws ReflectiveOperationException {
        player = TestPlayer.create();
    }

    @Test
    void saysThatNobodyElseIsOnline() {
        open(0);
        assertTrue(icon(player, 22).is(Items.PAPER));
        assertEquals("Nobody else is online", name(player, 22));
        assertEquals("Pick a player first", name(player, 53));
        assertEquals(Set.of(36, 38, 39, 40, 41, 42, 45), slotsWithAct(player));
    }

    @Test
    void placesEverythingAsInTheChestLayout() {
        open(27);
        assertEquals("Play Connect four", menu(player).view().title().getString());
        assertEquals(6, menu(player).getRowCount());
        assertTrue(icon(player, 4).is(Items.PAPER));
        assertEquals("Pick a player", name(player, 4));
        for (int slot = 9; slot < 36; slot++) {
            assertTrue(icon(player, slot).is(Items.PLAYER_HEAD), "slot " + slot);
        }
        assertTrue(icon(player, 36).is(Items.PAPER));
        assertTrue(glints(36));
        assertEquals(List.of("10 coins", "50 coins", "250 coins", "1,000 coins"),
                List.of(name(player, 38), name(player, 39), name(player, 40), name(player, 41)));
        assertEquals(List.of("Min: 10 coins", "Max: 100,000 coins"), lore(player, 42));
        assertTrue(icon(player, 45).is(Items.ARROW));
        assertTrue(icon(player, 53).is(Items.GRAY_CONCRETE));
        for (int slot : List.of(0, 8, 37, 43, 44, 48, 50, 52)) {
            assertTrue(icon(player, slot).is(Items.GRAY_STAINED_GLASS_PANE), "slot " + slot);
        }
    }

    @Test
    void tagsTheInfoItemAndTheHeads() {
        open(2);
        host.busy.add(host.people.get(1).id());
        click(player, 9);
        click(player, 39);

        assertEquals(IntTag.valueOf(1), tag(player, 4, "v"));
        assertEquals(IntTag.valueOf(2), tag(player, 4, "decimals"));
        assertEquals(StringTag.valueOf("picker"), tag(player, 4, "game"));
        assertEquals(LongTag.valueOf(5_000), tag(player, 4, "stake"));
        assertEquals(IntTag.valueOf(0), tag(player, 4, "page"));
        assertEquals(IntTag.valueOf(1), tag(player, 4, "pages"));
        CompoundTag target = new CompoundTag();
        target.putString("id", host.people.get(0).id().toString());
        target.putString("name", "Player00");
        assertEquals(target, tag(player, 4, "target"));

        assertEquals(StringTag.valueOf("player:" + host.people.get(0).id()), tag(player, 9, "act"));
        assertEquals(ByteTag.valueOf(true), tag(player, 9, "picked"));
        assertEquals(ByteTag.valueOf(false), tag(player, 9, "busy"));
        assertEquals(StringTag.valueOf("Player01"), tag(player, 10, "name"));
        assertEquals(ByteTag.valueOf(true), tag(player, 10, "busy"));
        assertNull(tag(player, 10, "act"));
        assertEquals(StringTag.valueOf("free"), tag(player, 36, "act"));
        assertEquals(StringTag.valueOf("stake:5000"), tag(player, 39, "act"));
        assertEquals(StringTag.valueOf("other"), tag(player, 42, "act"));
        assertEquals(StringTag.valueOf("send"), tag(player, 53, "act"));
    }

    @Test
    void sendsAFreeAndAPaidRequestForExactlyWhatIsShown() {
        open(1);
        click(player, 9);
        assertEquals(List.of("Picked"), lore(player, 9));
        assertEquals("Player00, free game", name(player, 4));
        assertEquals("Ask Player00 for a free game", name(player, 53));
        click(player, 53);
        assertSame(player.inventoryMenu, player.containerMenu);

        open(1);
        click(player, 9);
        click(player, 41);
        assertTrue(icon(player, 41).is(Items.GOLD_BLOCK));
        assertFalse(glints(36));
        assertEquals("Player00, 1,000 coins", name(player, 4));
        assertEquals("Ask Player00 for 1,000 coins", name(player, 53));
        click(player, 53);
        assertEquals(List.of(new FakeGamesHost.Asked(host.people.get(0).id(), 0),
                new FakeGamesHost.Asked(host.people.get(0).id(), 100_000)), host.asked);
    }

    @Test
    void staysOpenWithTheReasonWhenSendIsRefused() {
        open(2);
        host.refusal = Optional.of("Player00 does not have enough coins.");
        click(player, 9);
        click(player, 38);
        click(player, 53);

        assertInstanceOf(FourInviteScreen.class, menu(player).view());
        assertEquals(List.of("Player00 does not have enough coins."), lore(player, 53));
        assertEquals(List.of("Player00 does not have enough coins."), lore(player, 4));
        assertEquals("Ask Player00 for 10 coins", name(player, 53));

        click(player, 10);
        assertEquals(List.of(), lore(player, 53));
        assertEquals(List.of(), lore(player, 4));
    }

    @Test
    void pagesPerTwentySevenAndReadsTheListAgain() {
        open(28);
        assertNull(tag(player, 48, "act"));
        assertEquals(StringTag.valueOf("next"), tag(player, 50, "act"));
        assertEquals(IntTag.valueOf(2), tag(player, 4, "pages"));
        click(player, 9);
        click(player, 50);

        assertEquals("Player27", name(player, 9));
        assertTrue(icon(player, 10).is(Items.GRAY_STAINED_GLASS_PANE));
        assertEquals(IntTag.valueOf(1), tag(player, 4, "page"));
        assertEquals("Ask Player00 for a free game", name(player, 53));
        assertNull(tag(player, 50, "act"));

        host.gone.add(host.people.get(3).id());
        click(player, 48);
        assertEquals("Player04", name(player, 12));
        assertEquals(IntTag.valueOf(1), tag(player, 4, "pages"));
        assertNull(tag(player, 50, "act"));
    }

    @Test
    void keepsEverybodyInPlaceWhenSomebodyLeaves() {
        open(3);
        click(player, 10);
        host.gone.add(host.people.get(1).id());
        ServerMenu.redraw(player);

        assertTrue(icon(player, 10).is(Items.GRAY_DYE));
        assertEquals(List.of("No longer online"), lore(player, 10));
        assertNull(tag(player, 10, "act"));
        assertEquals("Player02", name(player, 11));
        assertEquals("Pick a player first", name(player, 53));
        click(player, 53);
        assertEquals(List.of(), host.asked);
    }

    @Test
    void refusesABusyPlayerAlsoWhenThatIsNewerThanTheScreen() {
        open(1);
        host.busy.add(host.people.get(0).id());
        click(player, 9);
        assertEquals(List.of("Already in a game"), lore(player, 9));
        assertEquals("Pick a player first", name(player, 53));
        click(player, 9);
        assertEquals("Pick a player", name(player, 4));
    }

    @Test
    void offersOnlyFreeGamesWhilePaidGamesAreClosed() {
        open(1);
        click(player, 9);
        click(player, 40);
        host.four = new GamesHost.Four(true, false, 1_000, 10_000_000);
        ServerMenu.redraw(player);

        assertEquals(List.of("Free games only"), lore(player, 4));
        assertEquals(LongTag.valueOf(0), tag(player, 4, "stake"));
        assertTrue(glints(36));
        for (int slot = 38; slot <= 42; slot++) {
            assertTrue(icon(player, slot).is(Items.GRAY_STAINED_GLASS_PANE), "slot " + slot);
            click(player, slot);
        }
        click(player, 53);
        assertEquals(List.of(new FakeGamesHost.Asked(host.people.get(0).id(), 0)), host.asked);
    }

    @Test
    void leavesOutPresetsAboveTheMaximum() {
        host.four = new GamesHost.Four(true, true, 1_000, 6_000);
        open(1);
        assertEquals("50 coins", name(player, 39));
        assertTrue(icon(player, 40).is(Items.GRAY_STAINED_GLASS_PANE));
        assertTrue(icon(player, 41).is(Items.GRAY_STAINED_GLASS_PANE));
    }

    @Test
    void returnsFromTheAmountPromptWithTheSameChoices() {
        open(28);
        click(player, 9);
        click(player, 50);
        click(player, 42);
        AnvilMenu prompt = assertInstanceOf(AnvilMenu.class, player.containerMenu);
        prompt.setItemName("5");
        prompt.clicked(AnvilMenu.RESULT_SLOT, 0, ClickType.PICKUP, player);
        assertSame(prompt, player.containerMenu);
        prompt.setItemName("123");
        prompt.clicked(AnvilMenu.RESULT_SLOT, 0, ClickType.PICKUP, player);

        assertEquals("Player27", name(player, 9));
        assertEquals("Ask Player00 for 123 coins", name(player, 53));
        assertEquals("Chosen: 123 coins", lore(player, 42).getFirst());
        assertTrue(glints(42));
        assertFalse(glints(36));
        assertEquals(List.of(), host.asked);
    }

    @Test
    void returnsFromAClosedAmountPrompt() {
        open(1);
        click(player, 9);
        click(player, 39);
        click(player, 42);
        player.closeContainer();
        player.runServerTasks();
        assertEquals("Ask Player00 for 50 coins", name(player, 53));
    }

    @Test
    void goesBackToTheLobby() {
        open(1);
        click(player, 45);
        assertInstanceOf(GamesLobbyScreen.class, menu(player).view());
    }

    @Test
    void givesNothingAwayWithAnyClick() {
        open(28);
        List<ItemStack> before = player.contents();
        ServerMenu menu = menu(player);
        for (ClickType type : ClickType.values()) {
            for (int button = 0; button < 3; button++) {
                for (int slot = 0; slot < 54; slot++) {
                    if (!Set.of(42, 45, 53).contains(slot)) {
                        menu.clicked(slot, button, type, player);
                    }
                }
            }
        }
        assertTrue(menu.getCarried().isEmpty());
        player.assertContents(before, "clicking the player choice");
    }

    private void open(int others) {
        host.people.clear();
        host.people.addAll(FakeGamesHost.crowd(others));
        ServerMenu.open(player, new FourInviteScreen(host, player));
    }

    private boolean glints(int slot) {
        return Boolean.TRUE.equals(icon(player, slot).get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE));
    }
}

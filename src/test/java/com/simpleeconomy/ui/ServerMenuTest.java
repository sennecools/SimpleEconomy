package com.simpleeconomy.ui;

import com.simpleeconomy.ui.MenuTestKit.TestPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static com.simpleeconomy.ui.MenuTestKit.assertGivesNothing;
import static com.simpleeconomy.ui.MenuTestKit.assertStack;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerMenuTest {
    private static final int ROWS = 3;
    private static final int SIZE = ROWS * 9;
    private static final int ICON = 4;
    private static final int PLAIN = 5;
    private static final int EMPTY = 6;
    private static final int FIRST_HOTBAR = SIZE + 27;

    private TestPlayer player;
    private TestView view;
    private ServerMenu menu;

    @Test
    void aLateClickCannotReachADifferentCoinflip() {
        CoinflipConfirmScreen.open(player, UUID.randomUUID());
        int first = player.containerMenu.containerId;
        ServerMenu.redraw(player);
        assertEquals(first, player.containerMenu.containerId);
        CoinflipConfirmScreen.open(player, UUID.randomUUID());
        assertNotEquals(first, player.containerMenu.containerId);
    }

    @BeforeAll
    static void bootstrapMinecraft() {
        MenuTestKit.bootstrap();
    }

    @BeforeEach
    void openMenu() throws ReflectiveOperationException {
        player = TestPlayer.create();
        player.inventory.setItem(0, new ItemStack(Items.DIAMOND, 10));
        player.inventory.setItem(9, new ItemStack(Items.OAK_LOG, 64));
        player.inventory.setItem(20, new ItemStack(Items.STONE, 3));
        view = new TestView("Test", ROWS, Items.DIAMOND);
        ServerMenu.open(player, view);
        menu = (ServerMenu) player.containerMenu;
    }

    @Test
    void displaySlotsRefusePickupAndPlacing() {
        ItemStack offered = new ItemStack(Items.DIAMOND, 1);
        for (int index = 0; index < SIZE; index++) {
            Slot slot = menu.getSlot(index);
            assertFalse(slot.mayPickup(player), "pickup from " + index);
            assertFalse(slot.mayPlace(offered), "placing in " + index);
            assertFalse(slot.allowModification(player), "modification of " + index);
        }
    }

    @Test
    void takingFromADisplaySlotGivesNothing() {
        for (int index : new int[] {ICON, PLAIN}) {
            Slot slot = menu.getSlot(index);
            assertGivesNothing("remove one", slot.remove(1));
            assertGivesNothing("remove all", slot.remove(64));
            assertGivesNothing("safeTake", slot.safeTake(64, Integer.MAX_VALUE, player));
            assertTrue(slot.tryRemove(1, Integer.MAX_VALUE, player).isEmpty());
        }
        assertDisplay(menu, view);
    }

    @Test
    void puttingIntoADisplaySlotChangesNothing() {
        for (int index : new int[] {ICON, PLAIN, EMPTY}) {
            Slot slot = menu.getSlot(index);
            ItemStack offered = new ItemStack(Items.DIAMOND, 7);
            assertStack(Items.DIAMOND, 7, slot.safeInsert(offered));
            assertStack(Items.DIAMOND, 7, slot.safeInsert(offered, 1));
            slot.set(offered);
            slot.setByPlayer(offered);
            slot.setByPlayer(offered, slot.getItem());
            slot.set(ItemStack.EMPTY);
            assertStack(Items.DIAMOND, 7, offered);
            assertDisplay(menu, view);
        }
        menu.setItem(EMPTY, menu.getStateId(), new ItemStack(Items.DIAMOND, 7));
        menu.setItem(ICON, menu.getStateId(), ItemStack.EMPTY);
        assertDisplay(menu, view);
    }

    @Test
    void changingAReturnedStackLeavesTheDisplayAlone() {
        for (int index : new int[] {ICON, PLAIN}) {
            menu.getSlot(index).getItem().setCount(0);
            assertDisplay(menu, view);
            menu.getSlot(index).getItem().grow(5);
            assertDisplay(menu, view);
            menu.getContainer().getItem(index).split(1);
            assertDisplay(menu, view);
            menu.getItems().get(index).shrink(1);
            assertDisplay(menu, view);
        }
    }

    @Test
    void theContainerCannotBeEmptiedOrFilled() {
        Container container = menu.getContainer();
        ItemStack offered = new ItemStack(Items.DIAMOND, 7);
        for (int index : new int[] {ICON, PLAIN, EMPTY}) {
            assertFalse(container.canPlaceItem(index, offered), "canPlaceItem " + index);
            assertFalse(container.canTakeItem(player.inventory, index, container.getItem(index)), "canTakeItem " + index);
            assertGivesNothing("removeItem", container.removeItem(index, 1));
            assertDisplay(menu, view);
            assertGivesNothing("removeItemNoUpdate", container.removeItemNoUpdate(index));
            assertDisplay(menu, view);
            container.setItem(index, offered);
            assertDisplay(menu, view);
            container.setItem(index, ItemStack.EMPTY);
            assertDisplay(menu, view);
        }
        container.clearContent();
        assertDisplay(menu, view);
    }

    @Test
    void theContainerNeverShowsTheIcons() {
        assertEmptyContainers();
        ServerMenu.redraw(player);
        assertEmptyContainers();
        ServerMenu.open(player, new TestView("Test", ROWS, Items.EMERALD));
        assertEmptyContainers();
    }

    @Test
    void mergingSkipsAMatchingIcon() {
        ItemStack offered = new ItemStack(Items.DIAMOND, 7);

        assertFalse(MenuTestKit.merge(menu, offered, SIZE));
        assertStack(Items.DIAMOND, 7, offered);
        assertDisplay(menu, view);
    }

    @Test
    void changingAStackTheViewDrewLeavesTheDisplayAlone() {
        view.drawn.forEach(stack -> stack.setCount(0));

        assertDisplay(menu, view);
    }

    @Test
    void anIconShowsAtMostAFullStack() {
        view.count = 99;
        ServerMenu.redraw(player);

        assertStack(Items.DIAMOND, 64, menu.getSlot(ICON).getItem());
    }

    @Test
    void noClickMovesAnItem() {
        List<ItemStack> before = player.contents();
        for (int index : new int[] {ICON, PLAIN, EMPTY, SIZE, FIRST_HOTBAR, -999}) {
            for (ClickType type : ClickType.values()) {
                for (int button = 0; button < 9; button++) {
                    menu.clicked(index, button, type, player);
                    String click = type + " button " + button + " on " + index;
                    assertTrue(menu.getCarried().isEmpty(), click);
                    player.assertContents(before, click);
                    assertDisplay(menu, view);
                }
            }
            if (index >= 0) {
                assertGivesNothing("quickMoveStack", menu.quickMoveStack(player, index));
                player.assertContents(before, "quick move of " + index);
            }
        }
        assertDisplay(menu, view);
    }

    @Test
    void aCarriedStackStaysCarried() {
        List<ItemStack> before = player.contents();
        menu.setCarried(new ItemStack(Items.DIAMOND, 5));
        for (int index : new int[] {ICON, PLAIN, EMPTY, SIZE, FIRST_HOTBAR, -999}) {
            for (ClickType type : ClickType.values()) {
                for (int button = 0; button < 9; button++) {
                    menu.clicked(index, button, type, player);
                }
            }
        }
        assertStack(Items.DIAMOND, 5, menu.getCarried());
        player.assertContents(before, "clicks with a carried stack");
        assertDisplay(menu, view);
    }

    @Test
    void onlyLeftAndRightClicksReachTheButton() {
        for (ClickType type : ClickType.values()) {
            for (int button = 0; button < 3; button++) {
                menu.clicked(ICON, button, type, player);
            }
        }
        menu.clicked(PLAIN, 0, ClickType.PICKUP, player);

        assertEquals(List.of(new MenuClick(player, ICON, ClickKind.LEFT), new MenuClick(player, ICON, ClickKind.RIGHT)),
                view.clicks);
    }

    @Test
    void anOrdinaryButtonIgnoresShiftClicks() {
        menu.clicked(ICON, 0, ClickType.QUICK_MOVE, player);
        menu.clicked(ICON, 1, ClickType.QUICK_MOVE, player);

        assertEquals(List.of(), view.clicks);
        assertEquals(List.of(), view.shiftClicks);
    }

    @Test
    void scrollingOverAShiftButtonNeverConfirms() {
        acceptShiftOnTheIcon();
        List<ItemStack> before = player.contents();
        for (int step = 0; step < 3; step++) {
            menu.clicked(ICON, 0, ClickType.PICKUP, player);
            menu.clicked(SIZE, 1, ClickType.PICKUP, player);
            menu.clicked(ICON, 0, ClickType.PICKUP, player);
        }

        assertEquals(List.of(), view.shiftClicks);
        assertEquals(Collections.nCopies(6, new MenuClick(player, ICON, ClickKind.LEFT)), view.clicks);
        assertEquals(Collections.nCopies(3, new MenuClick(player, SIZE, ClickKind.RIGHT)), view.inventoryClicks);
        assertTrue(menu.getCarried().isEmpty());
        player.assertContents(before, "scrolling");
        assertDisplay(menu, view);
    }

    @Test
    void aShiftLeftClickReachesAShiftButtonOnce() {
        acceptShiftOnTheIcon();
        List<ItemStack> before = player.contents();
        menu.clicked(ICON, 0, ClickType.QUICK_MOVE, player);

        assertEquals(List.of(new MenuClick(player, ICON, ClickKind.SHIFT_LEFT)), view.shiftClicks);
        assertEquals(List.of(), view.clicks);
        assertTrue(menu.getCarried().isEmpty());
        player.assertContents(before, "shift-click");
        assertDisplay(menu, view);
    }

    @Test
    void noOtherClickCountsAsAShiftLeftClick() {
        acceptShiftOnTheIcon();
        for (ClickType type : ClickType.values()) {
            for (int button = 0; button < 9; button++) {
                if (type != ClickType.QUICK_MOVE || button != 0) {
                    menu.clicked(ICON, button, type, player);
                    assertEquals(List.of(), view.shiftClicks, type + " button " + button);
                }
            }
        }
    }

    @Test
    void aShiftClickElsewhereReachesNothing() {
        acceptShiftOnTheIcon();
        for (int index : new int[] {PLAIN, EMPTY, SIZE, FIRST_HOTBAR, -999}) {
            menu.clicked(index, 0, ClickType.QUICK_MOVE, player);
            menu.clicked(index, 1, ClickType.QUICK_MOVE, player);
        }

        assertEquals(List.of(), view.shiftClicks);
        assertEquals(List.of(), view.clicks);
        assertEquals(List.of(), view.inventoryClicks);
    }

    @Test
    void redrawingAsAnOrdinaryButtonDropsTheShiftClick() {
        acceptShiftOnTheIcon();
        view.acceptsShift = false;
        ServerMenu.redraw(player);
        menu.clicked(ICON, 0, ClickType.QUICK_MOVE, player);
        menu.clicked(ICON, 0, ClickType.PICKUP, player);

        assertEquals(List.of(), view.shiftClicks);
        assertEquals(List.of(new MenuClick(player, ICON, ClickKind.LEFT)), view.clicks);
    }

    @Test
    void drawingOverAShiftButtonDropsItsShiftClick() {
        acceptShiftOnTheIcon();
        view.drawsOver = true;
        ServerMenu.redraw(player);
        menu.clicked(ICON, 0, ClickType.QUICK_MOVE, player);

        assertEquals(List.of(), view.shiftClicks);
        assertEquals(List.of(), view.clicks);
    }

    @Test
    void theNextViewDropsTheShiftButton() {
        acceptShiftOnTheIcon();
        TestView next = new TestView("Test", ROWS, Items.EMERALD);
        ServerMenu.open(player, next);
        menu.clicked(ICON, 0, ClickType.QUICK_MOVE, player);

        assertSame(menu, player.containerMenu);
        assertEquals(List.of(), view.shiftClicks);
        assertEquals(List.of(), next.shiftClicks);
        assertEquals(List.of(), next.clicks);
    }

    @Test
    void redrawingShowsTheNewIcons() {
        view.icon = Items.EMERALD;
        view.count = 3;
        ServerMenu.redraw(player);

        assertSame(menu, player.containerMenu);
        assertDisplay(menu, view);
        assertEquals(0, view.closed);
    }

    @Test
    void theNextViewReplacesIconsAndButtons() {
        TestView next = new TestView("Test", ROWS, Items.EMERALD);
        next.buttonSlot = PLAIN;
        ServerMenu.open(player, next);
        menu.clicked(PLAIN, 0, ClickType.PICKUP, player);
        menu.clicked(ICON, 0, ClickType.PICKUP, player);

        assertSame(menu, player.containerMenu);
        assertSame(next, menu.view());
        assertDisplay(menu, next);
        assertEquals(1, view.closed);
        assertEquals(0, next.closed);
        assertEquals(List.of(), view.clicks);
        assertEquals(List.of(new MenuClick(player, PLAIN, ClickKind.LEFT)), next.clicks);
    }

    @Test
    void aViewOfAnotherSizeOpensANewMenu() {
        List<ItemStack> before = player.contents();
        TestView next = new TestView("Test", ROWS + 1, Items.EMERALD);
        ServerMenu.open(player, next);

        assertNotSame(menu, player.containerMenu);
        assertDisplay((ServerMenu) player.containerMenu, next);
        assertEquals(1, view.closed);
        player.assertContents(before, "replacement");
        for (int index = 0; index < next.rows() * 9; index++) {
            assertFalse(player.containerMenu.getSlot(index).mayPickup(player));
        }
    }

    @Test
    void playerSlotsShowTheRealInventoryAndReportTheirClicks() {
        player.inventory.setItem(1, new ItemStack(Items.APPLE, 12));
        menu.clicked(FIRST_HOTBAR + 1, 0, ClickType.PICKUP, player);
        menu.clicked(SIZE, 1, ClickType.PICKUP, player);

        assertStack(Items.APPLE, 12, menu.getSlot(FIRST_HOTBAR + 1).getItem());
        assertStack(Items.OAK_LOG, 64, menu.getSlot(SIZE).getItem());
        assertEquals(List.of(new MenuClick(player, FIRST_HOTBAR + 1, ClickKind.LEFT),
                new MenuClick(player, SIZE, ClickKind.RIGHT)), view.inventoryClicks);
    }

    @Test
    void closingKeepsTheInventoryAndReportsOnce() {
        List<ItemStack> before = player.contents();
        menu.removed(player);
        menu.removed(player);

        assertEquals(1, view.closed);
        player.assertContents(before, "close");
        assertTrue(menu.getCarried().isEmpty());
        assertGivesNothing("remove after close", menu.getSlot(ICON).remove(1));
    }

    @Test
    void onlyTheLivingOnlineViewerMayUseTheMenu() throws ReflectiveOperationException {
        assertTrue(menu.stillValid(player));
        assertFalse(menu.stillValid(TestPlayer.create()));
        player.dead = true;
        assertFalse(menu.stillValid(player));
        player.dead = false;
        player.gone = true;
        assertFalse(menu.stillValid(player));
    }

    private void acceptShiftOnTheIcon() {
        view.acceptsShift = true;
        ServerMenu.redraw(player);
    }

    private void assertEmptyContainers() {
        assertTrue(menu.getContainer().isEmpty());
        for (int index = 0; index < SIZE; index++) {
            assertTrue(menu.getContainer().getItem(index).isEmpty());
            assertTrue(menu.getSlot(index).container.getItem(index).isEmpty());
        }
    }

    private static void assertDisplay(ServerMenu menu, TestView view) {
        for (int slot = 0; slot < view.rows() * 9; slot++) {
            ItemStack shown = menu.getSlot(slot).getItem();
            if (slot == ICON) {
                assertStack(view.icon, view.count, shown);
            } else if (slot == PLAIN) {
                assertStack(Items.PAPER, 1, shown);
            } else {
                assertTrue(shown.isEmpty(), "slot " + slot + " shows " + shown);
            }
        }
    }

    private static final class TestView implements MenuView {
        private final String title;
        private final int rows;
        private final List<MenuClick> clicks = new ArrayList<>();
        private final List<MenuClick> shiftClicks = new ArrayList<>();
        private final List<MenuClick> inventoryClicks = new ArrayList<>();
        private final List<ItemStack> drawn = new ArrayList<>();
        private Item icon;
        private int count = 2;
        private int buttonSlot = ICON;
        private boolean acceptsShift;
        private boolean drawsOver;
        private int closed;

        private TestView(String title, int rows, Item icon) {
            this.title = title;
            this.rows = rows;
            this.icon = icon;
        }

        @Override
        public Component title() {
            return Component.literal(title);
        }

        @Override
        public int rows() {
            return rows;
        }

        @Override
        public void draw(MenuCanvas canvas) {
            set(canvas, ICON, new ItemStack(icon, count));
            set(canvas, PLAIN, new ItemStack(Items.PAPER));
            if (drawsOver) {
                canvas.set(ICON, new ItemStack(icon, count));
            }
        }

        private void set(MenuCanvas canvas, int slot, ItemStack stack) {
            drawn.add(stack);
            if (slot == buttonSlot && acceptsShift) {
                canvas.set(slot, stack, clicks::add, shiftClicks::add);
            } else if (slot == buttonSlot) {
                canvas.set(slot, stack, clicks::add);
            } else {
                canvas.set(slot, stack);
            }
        }

        @Override
        public void clickPlayerInventory(MenuClick click) {
            inventoryClicks.add(click);
        }

        @Override
        public void closed(ServerPlayer viewer) {
            closed++;
        }
    }
}

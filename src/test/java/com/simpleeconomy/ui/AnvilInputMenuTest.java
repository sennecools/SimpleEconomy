package com.simpleeconomy.ui;

import com.simpleeconomy.ui.MenuTestKit.TestPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static com.simpleeconomy.ui.MenuTestKit.assertGivesNothing;
import static com.simpleeconomy.ui.MenuTestKit.assertStack;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnvilInputMenuTest {
    private static final int INPUT = AnvilMenu.INPUT_SLOT;
    private static final int ADDITIONAL = AnvilMenu.ADDITIONAL_SLOT;
    private static final int RESULT = AnvilMenu.RESULT_SLOT;
    private static final int DISPLAY = 3;
    private static final int FIRST_HOTBAR = DISPLAY + 27;
    private static final int LEVELS = 5;

    private final List<String> submitted = new ArrayList<>();
    private int cancelled;
    private TestPlayer player;
    private AnvilMenu menu;
    private List<ItemStack> before;

    @BeforeAll
    static void bootstrapMinecraft() {
        MenuTestKit.bootstrap();
    }

    @BeforeEach
    void openPrompt() throws ReflectiveOperationException {
        player = TestPlayer.create();
        player.inventory.setItem(0, new ItemStack(Items.PAPER, 10));
        player.inventory.setItem(9, new ItemStack(Items.OAK_LOG, 64));
        player.inventory.setItem(40, new ItemStack(Items.SHIELD));
        player.experienceLevel = LEVELS;
        before = player.contents();
        AnvilInputMenu.open(player, Component.literal("Stock"), "16",
                text -> text.equals("bad") ? Optional.of(Component.literal("Not a number")) : Optional.empty(),
                submitted::add, () -> cancelled++);
        menu = (AnvilMenu) player.containerMenu;
    }

    @Test
    void thePromptSlotsRefusePickupAndPlacing() {
        for (int index = 0; index < DISPLAY; index++) {
            Slot slot = menu.getSlot(index);
            assertFalse(slot.mayPickup(player), "pickup from " + index);
            assertFalse(slot.mayPlace(new ItemStack(Items.PAPER)), "placing in " + index);
            assertFalse(slot.allowModification(player), "modification of " + index);
        }
    }

    @Test
    void takingFromAPromptSlotGivesNothing() {
        for (int index = 0; index < DISPLAY; index++) {
            Slot slot = menu.getSlot(index);
            assertGivesNothing("safeTake", slot.safeTake(64, Integer.MAX_VALUE, player));
            assertGivesNothing("remove", slot.remove(64));
            assertGivesNothing("removeItem", slot.container.removeItem(slot.getContainerSlot(), 64));
            assertGivesNothing("removeItemNoUpdate", slot.container.removeItemNoUpdate(slot.getContainerSlot()));
            assertPrompt("16");
        }
    }

    @Test
    void puttingIntoAPromptSlotChangesNothing() {
        for (int index = 0; index < DISPLAY; index++) {
            Slot slot = menu.getSlot(index);
            ItemStack offered = new ItemStack(Items.DIAMOND, 7);
            assertStack(Items.DIAMOND, 7, slot.safeInsert(offered));
            slot.set(offered);
            slot.setByPlayer(offered);
            assertPrompt("16");
            slot.set(ItemStack.EMPTY);
            slot.container.setItem(slot.getContainerSlot(), offered);
            assertPrompt("16");
            slot.container.clearContent();
            assertPrompt("16");
            assertStack(Items.DIAMOND, 7, offered);
        }
    }

    @Test
    void changingAReturnedStackLeavesThePromptAlone() {
        for (int index : new int[] {INPUT, RESULT}) {
            menu.getSlot(index).getItem().setCount(0);
            assertPrompt("16");
            menu.getItems().get(index).grow(5);
            assertPrompt("16");
        }
    }

    @Test
    void mergingSkipsAMatchingPromptIcon() {
        ItemStack offered = menu.getSlot(INPUT).getItem().copyWithCount(7);

        assertFalse(MenuTestKit.merge(menu, offered, DISPLAY));
        assertStack(Items.PAPER, 7, offered);
        assertPrompt("16");
    }

    @Test
    void clicksMoveNothingAndCostNoExperience() {
        for (int index : new int[] {INPUT, ADDITIONAL, RESULT, DISPLAY, FIRST_HOTBAR, -999}) {
            for (ClickType type : ClickType.values()) {
                for (int button : new int[] {0, 1, 2, 8, 40}) {
                    if (index == RESULT && type == ClickType.PICKUP && button < 2) {
                        continue;
                    }
                    menu.clicked(index, button, type, player);
                    String click = type + " button " + button + " on " + index;
                    assertTrue(menu.getCarried().isEmpty(), click);
                    assertUntouched(click);
                    assertPrompt("16");
                }
            }
            if (index >= 0) {
                assertGivesNothing("quickMoveStack", menu.quickMoveStack(player, index));
            }
        }
        assertSame(menu, player.containerMenu);
        assertOutcome(List.of(), 0);
    }

    @Test
    void typingShowsTheTextAndConfirmingSubmitsItOnce() {
        menu.setItemName("32");
        assertIcon(RESULT, Items.PAPER, "32");
        menu.clicked(RESULT, 0, ClickType.PICKUP, player);
        menu.clicked(RESULT, 0, ClickType.PICKUP, player);
        player.runServerTasks();

        assertSame(player.inventoryMenu, player.containerMenu);
        assertOutcome(List.of("32"), 0);
        assertUntouched("confirm");
    }

    @Test
    void aRefusedTextKeepsThePromptOpen() {
        menu.setItemName("bad");
        menu.clicked(RESULT, 0, ClickType.PICKUP, player);

        assertSame(menu, player.containerMenu);
        assertIcon(INPUT, Items.PAPER, "bad");
        assertIcon(RESULT, Items.BARRIER, "Not a number");
        assertOutcome(List.of(), 0);

        menu.setItemName("8");
        menu.clicked(RESULT, 1, ClickType.PICKUP, player);
        assertOutcome(List.of("8"), 0);
        assertUntouched("confirm after a refusal");
    }

    @Test
    void closingCancelsOnce() {
        player.closeContainer();
        assertOutcome(List.of(), 0);
        player.runServerTasks();
        menu.removed(player);
        menu.clicked(RESULT, 0, ClickType.PICKUP, player);
        player.runServerTasks();

        assertOutcome(List.of(), 1);
        assertUntouched("close");
    }

    @Test
    void aCarriedStackComesBackOnceOnClose() {
        menu.setCarried(new ItemStack(Items.APPLE, 7));
        menu.clicked(INPUT, 0, ClickType.PICKUP, player);
        menu.clicked(ADDITIONAL, 0, ClickType.PICKUP, player);
        assertStack(Items.APPLE, 7, menu.getCarried());
        player.closeContainer();
        menu.removed(player);

        assertEquals(7, player.inventory.countItem(Items.APPLE));
        assertTrue(menu.getCarried().isEmpty());
        player.inventory.clearOrCountMatchingItems(stack -> stack.is(Items.APPLE), -1, player.inventoryMenu.getCraftSlots());
        assertUntouched("close with a carried stack");
    }

    @Test
    void anotherMenuDoesNotCancelIntoTheOldOne() {
        AnvilInputMenu.open(player, Component.literal("Price"), "1", text -> Optional.empty(), submitted::add, () -> { });
        player.runServerTasks();

        assertOutcome(List.of(), 0);
        assertUntouched("replacement");
    }

    @Test
    void deathClosesThePromptWithoutACallback() {
        player.dead = true;
        assertFalse(menu.stillValid(player));
        player.closeContainer();
        player.runServerTasks();

        assertOutcome(List.of(), 0);
        assertUntouched("death");
    }

    @Test
    void disconnectingClosesThePromptWithoutACallback() {
        player.gone = true;
        assertFalse(menu.stillValid(player));
        player.closeContainer();
        player.runServerTasks();

        assertOutcome(List.of(), 0);
        assertUntouched("disconnect");
    }

    private void assertPrompt(String text) {
        assertIcon(INPUT, Items.PAPER, text);
        assertTrue(menu.getSlot(ADDITIONAL).getItem().isEmpty());
        assertIcon(RESULT, Items.PAPER, text);
    }

    private void assertIcon(int slot, Item item, String name) {
        ItemStack shown = menu.getSlot(slot).getItem();
        assertStack(item, 1, shown);
        assertEquals(name, shown.getHoverName().getString());
    }

    private void assertOutcome(List<String> texts, int cancels) {
        assertEquals(texts, submitted);
        assertEquals(cancels, cancelled);
    }

    private void assertUntouched(String after) {
        player.assertContents(before, after);
        assertEquals(LEVELS, player.experienceLevel, "levels after " + after);
    }
}

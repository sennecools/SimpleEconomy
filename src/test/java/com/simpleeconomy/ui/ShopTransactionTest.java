package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.ui.MenuTestKit.TestPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShopTransactionTest {
    private static final int CONFIRM = 11;
    private static final int CANCEL = 15;
    private static final int PLAYER_SLOT = 27;

    private TestPlayer player;
    private int confirmed;
    private int cancelled;

    @BeforeAll
    static void bootstrapMinecraft() {
        MenuTestKit.bootstrap();
    }

    @BeforeEach
    void startEconomy() throws ReflectiveOperationException {
        MenuTestKit.startEconomy();
        player = TestPlayer.create();
    }

    @AfterEach
    void stopEconomy() throws ReflectiveOperationException {
        MenuTestKit.stopEconomy();
    }

    @Test
    void everyConfirmationNeedsAShiftLeftClick() {
        Map<String, String> actions = Map.of("Confirm purchase", "buy", "Confirm sale", "sell",
                "Buy a slot?", "buy a slot", "Feature listing?", "feature listing",
                "Cancel buy order?", "cancel buy order", "Remove listing?", "remove listing");
        actions.forEach((heading, action) -> {
            confirmed = 0;
            confirmation(heading).show();
            assertEquals("Shift-click", shown(CONFIRM).getHoverName().getString(), heading);
            assertEquals("Shift-click to " + action, firstLore(CONFIRM), heading);

            click(CONFIRM, 0, ClickType.PICKUP);
            click(PLAYER_SLOT, 1, ClickType.PICKUP);
            click(CONFIRM, 0, ClickType.PICKUP);
            click(CONFIRM, 1, ClickType.PICKUP);
            click(CONFIRM, 1, ClickType.QUICK_MOVE);
            assertEquals(0, confirmed, heading);

            click(CONFIRM, 0, ClickType.QUICK_MOVE);
            assertEquals(1, confirmed, heading);
        });
        assertEquals(0, cancelled);
    }

    @Test
    void cancelStaysAnOrdinaryButton() {
        confirmation("Confirm purchase").show();
        click(CANCEL, 0, ClickType.QUICK_MOVE);
        assertEquals(0, cancelled);
        click(CANCEL, 0, ClickType.PICKUP);

        assertEquals(1, cancelled);
        assertEquals(0, confirmed);
        assertEquals(List.of(), player.messages);
        assertEquals(List.of(), player.actionBar);
    }

    @Test
    void anAdminRemovalStaysAnOrdinaryButton() {
        ShopConfirmScreen.admin(player, "Remove listing?", runtime -> new ItemStack(Items.STONE),
                screen -> confirmed++, () -> cancelled++).show();
        assertEquals("Confirm", shown(CONFIRM).getHoverName().getString());
        click(CONFIRM, 0, ClickType.QUICK_MOVE);
        assertEquals(0, confirmed);
        click(CONFIRM, 0, ClickType.PICKUP);

        assertEquals(1, confirmed);
    }

    @Test
    void everyOrdinaryClickShowsTheActionBarButOnlyOneChatLine() {
        confirmation("Confirm sale").show();
        for (int step = 0; step < 5; step++) {
            click(CONFIRM, step % 2, ClickType.PICKUP);
            assertEquals(Collections.nCopies(step + 1, "Shift-click to sell"), text(player.actionBar));
            assertEquals(List.of("Shift-click to sell"), text(player.messages));
        }

        assertEquals(0, confirmed);
    }

    @Test
    void aSecondShiftClickWhileProcessingDoesNothing() {
        new ShopConfirmScreen(player, "Confirm purchase", runtime -> new ItemStack(Items.STONE), screen -> {
            confirmed++;
            screen.submit(new CompletableFuture<Void>(), (viewer, result) -> { });
        }, () -> cancelled++).show();
        click(CONFIRM, 0, ClickType.QUICK_MOVE);
        assertEquals("Processing...", shown(CONFIRM).getHoverName().getString());
        click(CONFIRM, 0, ClickType.QUICK_MOVE);

        assertEquals(1, confirmed);
    }

    @Test
    void aButtonDrawnWhileProcessingDoesNothing() {
        TransactionView view = new TransactionView();
        view.show();
        view.submit(new CompletableFuture<Void>(), (viewer, result) -> { });
        click(CONFIRM, 0, ClickType.QUICK_MOVE);
        click(CONFIRM, 0, ClickType.PICKUP);

        assertEquals(0, confirmed);
        assertEquals(List.of(), player.messages);
        assertEquals(List.of(), player.actionBar);
    }

    @Test
    void anotherConfirmationGetsANewContainerId() {
        confirmation("Confirm purchase").show();
        AbstractContainerMenu first = player.containerMenu;
        ShopConfirmScreen next = confirmation("Confirm purchase");
        next.show();

        assertNotSame(first, player.containerMenu);
        assertNotEquals(first.containerId, player.containerMenu.containerId);
        assertTrue(next.isCurrent());
        click(CONFIRM, 0, ClickType.QUICK_MOVE);
        assertEquals(1, confirmed);
    }

    @Test
    void refreshingAConfirmationKeepsItsContainerId() {
        ShopConfirmScreen screen = confirmation("Confirm purchase");
        screen.show();
        AbstractContainerMenu first = player.containerMenu;
        screen.refresh();
        screen.show();

        assertSame(first, player.containerMenu);
        assertTrue(screen.isCurrent());
    }

    @Test
    void anOrdinaryViewReusesItsContainerId() {
        new TransactionView().show();
        AbstractContainerMenu first = player.containerMenu;
        TransactionView next = new TransactionView();
        next.show();

        assertSame(first, player.containerMenu);
        assertTrue(next.isCurrent());
    }

    @Test
    void changedTermsAfterAConfirmationGetANewContainerId() {
        CompletableFuture<String> answer = new CompletableFuture<>();
        ShopConfirmScreen old = new ShopConfirmScreen(player, "Confirm purchase", runtime -> new ItemStack(Items.STONE),
                screen -> screen.submit(answer, (viewer, result) -> confirmation("Confirm purchase").show()),
                () -> cancelled++);
        old.show();
        AbstractContainerMenu first = player.containerMenu;
        click(CONFIRM, 0, ClickType.QUICK_MOVE);
        assertSame(first, player.containerMenu);
        assertTrue(old.pending());
        answer.complete("changed");

        assertNotEquals(first.containerId, player.containerMenu.containerId);
        assertFalse(old.isCurrent());
        assertEquals("Shift-click", shown(CONFIRM).getHoverName().getString());
        assertEquals(0, confirmed);
    }

    @Test
    void aStoppedEconomyConfirmsNothing() throws ReflectiveOperationException {
        confirmation("Confirm purchase").show();
        MenuTestKit.stopEconomy();
        click(CONFIRM, 0, ClickType.QUICK_MOVE);

        assertEquals(0, confirmed);
    }

    @Test
    void theDetailsFollowTheInstruction() {
        new TransactionView().show();

        List<String> lore = shown(CONFIRM).get(DataComponents.LORE).lines().stream().map(Component::getString).toList();
        assertEquals(List.of("Shift-click to list for sale", "First detail", "Second detail"), lore);
    }

    private ShopConfirmScreen confirmation(String heading) {
        return new ShopConfirmScreen(player, heading, runtime -> new ItemStack(Items.STONE),
                screen -> confirmed++, () -> cancelled++);
    }

    private void click(int slot, int button, ClickType type) {
        player.containerMenu.clicked(slot, button, type, player);
        assertTrue(player.containerMenu.getCarried().isEmpty());
    }

    private static List<String> text(List<Component> lines) {
        return lines.stream().map(Component::getString).toList();
    }

    private ItemStack shown(int slot) {
        return player.containerMenu.getSlot(slot).getItem();
    }

    private String firstLore(int slot) {
        return shown(slot).get(DataComponents.LORE).lines().get(0).getString();
    }

    private final class TransactionView extends ShopView {
        private TransactionView() {
            super(ShopTransactionTest.this.player);
        }

        @Override
        public Component title() {
            return ShopUi.text("Sell an item");
        }

        @Override
        public int rows() {
            return 3;
        }

        @Override
        void render(EconomyRuntime runtime) {
            transactionButton(CONFIRM, "list for sale",
                    List.of(ShopUi.text("First detail"), ShopUi.text("Second detail")), () -> confirmed++);
        }
    }
}

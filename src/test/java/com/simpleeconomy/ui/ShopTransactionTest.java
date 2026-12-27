package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.ui.MenuTestKit.TestPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
    void ordinaryClicksExplainTheShiftClickOnce() {
        confirmation("Confirm sale").show();
        for (int step = 0; step < 5; step++) {
            click(CONFIRM, step % 2, ClickType.PICKUP);
        }

        assertEquals(List.of("Shift-click to sell"), player.messages.stream().map(Component::getString).toList());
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

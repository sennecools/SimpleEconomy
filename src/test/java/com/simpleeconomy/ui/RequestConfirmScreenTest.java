package com.simpleeconomy.ui;

import com.simpleeconomy.request.ChatRequest;
import com.simpleeconomy.ui.MenuTestKit.TestPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

class RequestConfirmScreenTest {
    private static final int CONFIRM = 11;
    private static final int CANCEL = 15;

    private TestPlayer player;
    private int accepted;

    @BeforeAll
    static void bootstrapMinecraft() {
        MenuTestKit.bootstrap();
    }

    @BeforeEach
    void open() throws Exception {
        MenuTestKit.startEconomy();
        player = TestPlayer.create();
        RequestConfirmScreen.open(player, new ChatRequest(UUID.randomUUID(), "connect4", new UUID(0, 1), new UUID(0, 2),
                "stake=100", "wants to play Connect four for 100 coins.", 1), "Alex", "500 coins", () -> accepted++);
    }

    @AfterEach
    void stop() throws Exception {
        MenuTestKit.stopEconomy();
    }

    @Test
    void openingAndAPlainClickAcceptNothing() {
        assertInstanceOf(RequestConfirmScreen.class, ((ServerMenu) player.containerMenu).view());
        player.containerMenu.clicked(CONFIRM, 0, ClickType.PICKUP, player);

        assertEquals(0, accepted);
        assertInstanceOf(ServerMenu.class, player.containerMenu);
    }

    @Test
    void confirmingClosesTheScreenAndAcceptsOnce() {
        AbstractContainerMenu menu = player.containerMenu;
        menu.clicked(CONFIRM, 0, ClickType.QUICK_MOVE, player);

        assertEquals(1, accepted);
        assertSame(player.inventoryMenu, player.containerMenu);
    }

    @Test
    void cancelAcceptsNothing() {
        player.containerMenu.clicked(CANCEL, 0, ClickType.PICKUP, player);

        assertEquals(0, accepted);
        assertSame(player.inventoryMenu, player.containerMenu);
    }
}

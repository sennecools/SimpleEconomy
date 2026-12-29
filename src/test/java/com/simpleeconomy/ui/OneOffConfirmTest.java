package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.config.ConfigService;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.inventory.HandoffService;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.market.MarketService;
import com.simpleeconomy.storage.DbExecutor;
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
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Timeout(30)
class OneOffConfirmTest {
    private static final int ITEM = 4;
    private static final int BUY = 10;
    private static final int CONFIRM_ITEM = 13;
    private static final long PRICE = 1_000;

    @TempDir
    Path dir;

    private final UUID listingId = UUID.randomUUID();
    private TestPlayer player;
    private DbExecutor db;
    private EconomyService economy;

    @BeforeAll
    static void bootstrapMinecraft() {
        MenuTestKit.bootstrap();
    }

    @BeforeEach
    void listASword() throws Exception {
        player = TestPlayer.create();
        player.setUUID(UUID.randomUUID());
        Clock clock = Clock.fixed(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);
        ConfigService config = ConfigService.load(dir.resolve("config.json"));
        db = DbExecutor.open(dir.resolve("economy.sqlite"), config.current().storage(), Runnable::run, clock);
        economy = new EconomyService(db, config::current, clock);
        economy.start();
        economy.adminAdd(Optional.empty(), player.getUUID(), 5 * PRICE, UUID.randomUUID()).join();
        MarketService market = new MarketService(db, economy, new HandoffService(db, Runnable::run, clock, event -> { }),
                config::current, clock, event -> { }, new SingleStackItems(player.registryAccess()));
        UUID shopId = market.openShop(UUID.randomUUID(), "Blades").join().value().orElseThrow().shopId();
        ItemKey sword = InventoryItemCodec.encode(new ItemStack(Items.DIAMOND_SWORD), player.registryAccess());
        db.writeBlocking("test.listing", tx -> {
            try (PreparedStatement insert = tx.connection().prepareStatement("INSERT INTO listings (listing_id, shop_id, "
                    + "item_id, item_snbt, item_data_version, display_name, category, unit_price, stock, state, revision, "
                    + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'Blade', 'COMBAT', ?, 1, 'ACTIVE', 1, 1, 1)")) {
                insert.setString(1, listingId.toString());
                insert.setString(2, shopId.toString());
                insert.setString(3, sword.itemId());
                insert.setString(4, sword.snbt());
                insert.setInt(5, sword.dataVersion());
                insert.setLong(6, PRICE);
                return insert.executeUpdate();
            }
        });
        market.start();
        MenuTestKit.startEconomy();
        provide("clock", clock);
        provide("config", config);
        provide("economy", economy);
        provide("market", market);
    }

    @AfterEach
    void stop() throws Exception {
        MenuTestKit.stopEconomy();
        db.close();
    }

    private static void provide(String service, Object value) throws ReflectiveOperationException {
        Field field = EconomyRuntime.class.getDeclaredField(service);
        field.setAccessible(true);
        field.set(EconomyRuntime.require(), value);
    }

    @Test
    void theBuyConfirmHasOnlyLinesThatBetterUiKnows() {
        new MarketListingScreen(player, listingId, () -> { }).show();
        String price = "Price: " + economy.format(PRICE) + " each";
        assertEquals(List.of(price, "Per purchase: 1 item", "Stock: 1", "Sold one at a time", "Shop: Blades (Unknown player)",
                "Sold: 0"), lore(ITEM));
        assertEquals("Buy 1 item", shown(BUY).getHoverName().getString());

        player.containerMenu.clicked(BUY, 0, ClickType.PICKUP, player);

        assertEquals(List.of(price, "Per purchase: 1 item", "Stock: 1", "Shop: Blades (Unknown player)", "Sold: 0",
                "Buying: 1 item", "Total: " + economy.format(PRICE),
                "Balance: " + economy.format(economy.getBalance(player.getUUID()))), lore(CONFIRM_ITEM));
    }

    private ItemStack shown(int slot) {
        return player.containerMenu.getSlot(slot).getItem();
    }

    private List<String> lore(int slot) {
        return shown(slot).get(DataComponents.LORE).lines().stream().map(Component::getString).toList();
    }
}

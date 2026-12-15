package com.simpleeconomy.migration;

import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.market.MarketCategory;
import com.simpleeconomy.migration.LegacyData.Balances;
import com.simpleeconomy.migration.LegacyData.Dailies;
import com.simpleeconomy.migration.LegacyData.History;
import com.simpleeconomy.migration.LegacyData.Item;
import com.simpleeconomy.migration.LegacyData.PlayerData;
import com.simpleeconomy.migration.LegacyData.Shop;
import com.simpleeconomy.migration.LegacyData.ShopItem;
import com.simpleeconomy.migration.LegacyData.Shops;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyNbtReaderTest {

    private static final UUID PLAYER = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
    private static final UUID SHOP = UUID.fromString("5a000000-0000-0000-0000-000000000001");
    private static final UUID ITEM = UUID.fromString("1a000000-0000-0000-0000-000000000001");

    @TempDir
    Path dir;

    private LegacyNbtReader reader() {
        return new LegacyNbtReader(dir, (raw, count, dataVersion) -> {
            String id = LegacyNbtReader.stringValue(raw, "id");
            return id.isEmpty() ? Optional.empty()
                    : Optional.of(new Item(new ItemKey(id, raw.toString(), dataVersion), count, id, MarketCategory.MISC));
        });
    }

    private void write(LegacyComponent component, CompoundTag data) throws IOException {
        CompoundTag root = new CompoundTag();
        root.put("data", data);
        root.putInt("DataVersion", 3955);
        NbtIo.writeCompressed(root, dir.resolve(component.fileName()));
    }

    private static void putUuid(CompoundTag tag, String key, UUID uuid) {
        tag.putIntArray(key, UUIDUtil.uuidToIntArray(uuid));
    }

    private LegacySource.Loaded read(LegacyComponent component) {
        return assertInstanceOf(LegacySource.Loaded.class, reader().read(component));
    }

    @Test
    void missingAndCorruptFiles() throws IOException {
        assertInstanceOf(LegacySource.Missing.class, reader().read(LegacyComponent.ECONOMY));
        Files.write(dir.resolve(LegacyComponent.ECONOMY.fileName()), new byte[]{0x1F, (byte) 0x8B, 1, 2});
        LegacySource.Unreadable unreadable = assertInstanceOf(LegacySource.Unreadable.class,
                reader().read(LegacyComponent.ECONOMY));
        assertEquals(64, unreadable.sha256().length());
    }

    @Test
    void readsBalancesAndReportsInvalidKeys() throws IOException {
        CompoundTag balances = new CompoundTag();
        balances.putDouble(PLAYER.toString(), 123.45);
        balances.putDouble("not-a-uuid", 1.0);
        CompoundTag data = new CompoundTag();
        data.put("balances", balances);
        write(LegacyComponent.ECONOMY, data);

        LegacySource.Loaded loaded = read(LegacyComponent.ECONOMY);

        Balances parsed = assertInstanceOf(Balances.class, loaded.data());
        assertEquals(List.of(new LegacyData.Balance(PLAYER, 123.45)), parsed.balances());
        assertEquals(1, loaded.unreadableRecords());
        assertEquals(2, loaded.records());
        assertEquals(LegacyNbtReader.sha256(Files.readAllBytes(dir.resolve(LegacyComponent.ECONOMY.fileName()))),
                loaded.sha256());
    }

    @Test
    void readsShopsWithRawItemsAndFavorites() throws IOException {
        CompoundTag stack = new CompoundTag();
        stack.putString("id", "gone:widget");
        stack.putInt("count", 4);
        stack.put("components", new CompoundTag());
        CompoundTag item = new CompoundTag();
        putUuid(item, "itemId", ITEM);
        item.put("itemStack", stack);
        item.putDouble("price", 10.0);
        item.putInt("stock", -1);
        item.putLong("totalSold", 3);
        CompoundTag emptyItem = new CompoundTag();
        emptyItem.put("itemStack", new CompoundTag());
        emptyItem.putDouble("price", 1.0);
        ListTag items = new ListTag();
        items.add(item);
        items.add(emptyItem);
        CompoundTag shop = new CompoundTag();
        putUuid(shop, "shopId", SHOP);
        putUuid(shop, "ownerUUID", PLAYER);
        shop.putString("ownerName", "Alice");
        shop.putString("shopName", "Widgets");
        shop.putString("description", "d");
        shop.putLong("createdTime", 42L);
        shop.putBoolean("featured", true);
        shop.put("items", items);
        ListTag shops = new ListTag();
        shops.add(shop);
        shops.add(new CompoundTag());
        CompoundTag favorite = new CompoundTag();
        putUuid(favorite, "shopId", SHOP);
        ListTag favoriteList = new ListTag();
        favoriteList.add(favorite);
        CompoundTag favorites = new CompoundTag();
        favorites.put(PLAYER.toString(), favoriteList);
        CompoundTag data = new CompoundTag();
        data.put("shops", shops);
        data.put("favorites", favorites);
        write(LegacyComponent.SHOPS, data);

        LegacySource.Loaded loaded = read(LegacyComponent.SHOPS);

        Shops parsed = assertInstanceOf(Shops.class, loaded.data());
        Shop only = parsed.shops().getFirst();
        assertEquals(1, parsed.shops().size());
        assertEquals(1, loaded.unreadableRecords());
        assertEquals("Widgets", only.name());
        assertTrue(only.featured());
        ShopItem first = only.items().getFirst();
        assertEquals(ITEM, first.listingId());
        assertEquals(ShopItem.INFINITE_STOCK, first.stock());
        assertEquals(4, first.item().orElseThrow().count());
        assertEquals("gone:widget", first.item().orElseThrow().key().itemId());
        assertEquals(3955, first.item().orElseThrow().key().dataVersion());
        ShopItem second = only.items().get(1);
        assertTrue(second.item().isEmpty());
        assertEquals(LegacyImportWriter.derived("listing-id", SHOP + ":1"), second.listingId());
        assertEquals(List.of(new LegacyData.Favorite(PLAYER, SHOP)), parsed.favorites());
    }

    @Test
    void readsPlayerDataDailiesAndHistory() throws IOException {
        CompoundTag flag = new CompoundTag();
        putUuid(flag, "uuid", PLAYER);
        ListTag flags = new ListTag();
        flags.add(flag);
        CompoundTag sales = new CompoundTag();
        sales.putInt("saleCount", 2);
        sales.putDouble("totalCoins", 15.5);
        CompoundTag offline = new CompoundTag();
        offline.put(PLAYER.toString(), sales);
        CompoundTag playerData = new CompoundTag();
        playerData.put("receivedStartingBalance", flags);
        playerData.put("pendingOfflineSales", offline);
        write(LegacyComponent.PLAYERDATA, playerData);

        CompoundTag daily = new CompoundTag();
        daily.putInt("streak", 3);
        daily.putLong("lastClaimDay", 20_000L);
        daily.putLong("lastInterestDay", 1L);
        CompoundTag players = new CompoundTag();
        players.put(PLAYER.toString(), daily);
        CompoundTag dailies = new CompoundTag();
        dailies.put("players", players);
        write(LegacyComponent.DAILY_REWARDS, dailies);

        CompoundTag line = new CompoundTag();
        line.putString("type", "SALE");
        line.putDouble("amount", 2.5);
        line.putString("description", "Sold Stone");
        line.putLong("timestamp", 99L);
        ListTag list = new ListTag();
        list.add(line);
        CompoundTag transactions = new CompoundTag();
        transactions.put(PLAYER.toString(), list);
        CompoundTag history = new CompoundTag();
        history.put("transactions", transactions);
        write(LegacyComponent.TRANSACTIONS, history);

        PlayerData parsedPlayers = assertInstanceOf(PlayerData.class, read(LegacyComponent.PLAYERDATA).data());
        assertEquals(List.of(PLAYER), parsedPlayers.startingFlags());
        assertEquals(List.of(new LegacyData.OfflineSales(PLAYER, 2, 15.5)), parsedPlayers.offlineSales());
        Dailies parsedDailies = assertInstanceOf(Dailies.class, read(LegacyComponent.DAILY_REWARDS).data());
        assertEquals(List.of(new LegacyData.Daily(PLAYER, 3, 20_000L)), parsedDailies.dailies());
        History parsedHistory = assertInstanceOf(History.class, read(LegacyComponent.TRANSACTIONS).data());
        assertEquals(List.of(new LegacyData.HistoryLine(PLAYER, "SALE", 2.5, "Sold Stone", 99L)), parsedHistory.lines());
    }

    @Test
    void stackCountHandlesBothFormats() {
        CompoundTag modern = new CompoundTag();
        modern.putInt("count", 16);
        CompoundTag old = new CompoundTag();
        old.putByte("Count", (byte) 3);
        assertEquals(16, LegacyNbtReader.stackCount(modern));
        assertEquals(3, LegacyNbtReader.stackCount(old));
        assertEquals(1, LegacyNbtReader.stackCount(new CompoundTag()));
    }
}

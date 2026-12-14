package com.simpleeconomy.migration;

import com.simpleeconomy.migration.LegacyData.Balance;
import com.simpleeconomy.migration.LegacyData.Balances;
import com.simpleeconomy.migration.LegacyData.ComponentData;
import com.simpleeconomy.migration.LegacyData.Dailies;
import com.simpleeconomy.migration.LegacyData.Daily;
import com.simpleeconomy.migration.LegacyData.Favorite;
import com.simpleeconomy.migration.LegacyData.History;
import com.simpleeconomy.migration.LegacyData.HistoryLine;
import com.simpleeconomy.migration.LegacyData.Item;
import com.simpleeconomy.migration.LegacyData.OfflineSales;
import com.simpleeconomy.migration.LegacyData.PlayerData;
import com.simpleeconomy.migration.LegacyData.Shop;
import com.simpleeconomy.migration.LegacyData.ShopItem;
import com.simpleeconomy.migration.LegacyData.Shops;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Reads the raw v1 {@code SavedData} NBT without the v1 classes; item stacks stay raw tags, so missing-mod items survive. */
final class LegacyNbtReader {

    /** Resolves a raw v1 item stack tag; returns empty when the tag holds no item. */
    @FunctionalInterface
    interface ItemResolver {
        Optional<Item> resolve(CompoundTag rawItem, int count, int dataVersion);
    }

    private final Path worldDataDir;
    private final ItemResolver items;

    LegacyNbtReader(Path worldDataDir, ItemResolver items) {
        this.worldDataDir = Objects.requireNonNull(worldDataDir, "worldDataDir");
        this.items = Objects.requireNonNull(items, "items");
    }

    LegacySource read(LegacyComponent component) {
        Path file = worldDataDir.resolve(component.fileName());
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (NoSuchFileException missing) {
            return new LegacySource.Missing(component);
        } catch (IOException e) {
            return new LegacySource.Unreadable(component, "", e.toString());
        }
        String sha256 = sha256(bytes);
        CompoundTag root;
        try {
            root = parse(bytes);
        } catch (IOException | RuntimeException e) {
            return new LegacySource.Unreadable(component, sha256, e.toString());
        }
        Parse parse = new Parse();
        int dataVersion;
        if (root.contains("DataVersion", Tag.TAG_ANY_NUMERIC)) {
            dataVersion = root.getInt("DataVersion");
        } else {
            dataVersion = SharedConstants.getCurrentVersion().getDataVersion().getVersion();
            parse.problems.add(component.fileName() + " has no DataVersion; items assumed to be from data version "
                    + dataVersion);
        }
        CompoundTag data = root.contains("data", Tag.TAG_COMPOUND) ? root.getCompound("data") : root;
        ComponentData parsed = switch (component) {
            case ECONOMY -> parse.balances(data);
            case PLAYERDATA -> parse.playerData(data);
            case SHOPS -> parse.shops(data, dataVersion);
            case DAILY_REWARDS -> parse.dailies(data);
            case TRANSACTIONS -> parse.history(data);
        };
        return new LegacySource.Loaded(component, sha256, parsed, parse.unreadable, parse.problems);
    }

    static CompoundTag parse(byte[] bytes) throws IOException {
        boolean gzip = bytes.length >= 2 && (bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x8B;
        if (gzip) {
            return NbtIo.readCompressed(new ByteArrayInputStream(bytes), NbtAccounter.unlimitedHeap());
        }
        return NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes)), NbtAccounter.unlimitedHeap());
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private final class Parse {
        final List<String> problems = new ArrayList<>();
        int unreadable;

        Balances balances(CompoundTag data) {
            List<Balance> balances = new ArrayList<>();
            CompoundTag tag = data.getCompound("balances");
            for (String key : tag.getAllKeys()) {
                uuid(key, "balance").ifPresent(player -> balances.add(new Balance(player, tag.getDouble(key))));
            }
            return new Balances(balances);
        }

        PlayerData playerData(CompoundTag data) {
            List<UUID> flags = new ArrayList<>();
            ListTag list = data.getList("receivedStartingBalance", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                CompoundTag entry = list.getCompound(i);
                if (entry.hasUUID("uuid")) {
                    flags.add(entry.getUUID("uuid"));
                } else {
                    reject("receivedStartingBalance[" + i + "] has no uuid");
                }
            }
            List<OfflineSales> sales = new ArrayList<>();
            CompoundTag offline = data.getCompound("pendingOfflineSales");
            for (String key : offline.getAllKeys()) {
                CompoundTag entry = offline.getCompound(key);
                uuid(key, "pending offline sales").ifPresent(player ->
                        sales.add(new OfflineSales(player, entry.getInt("saleCount"), entry.getDouble("totalCoins"))));
            }
            return new PlayerData(flags, sales);
        }

        Shops shops(CompoundTag data, int dataVersion) {
            List<Shop> shops = new ArrayList<>();
            ListTag list = data.getList("shops", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                CompoundTag tag = list.getCompound(i);
                if (!tag.hasUUID("shopId") || !tag.hasUUID("ownerUUID")) {
                    reject("shops[" + i + "] has no shopId or ownerUUID; its "
                            + tag.getList("items", Tag.TAG_COMPOUND).size() + " item(s) cannot be attributed");
                    continue;
                }
                UUID shopId = tag.getUUID("shopId");
                List<ShopItem> shopItems = new ArrayList<>();
                ListTag itemTags = tag.getList("items", Tag.TAG_COMPOUND);
                for (int j = 0; j < itemTags.size(); j++) {
                    shopItem(shopId, j, itemTags.getCompound(j), dataVersion).ifPresent(shopItems::add);
                }
                shops.add(new Shop(shopId, tag.getUUID("ownerUUID"), tag.getString("ownerName"), tag.getString("shopName"),
                        tag.getString("description"), tag.getLong("createdTime"), tag.getBoolean("featured"), shopItems));
            }
            List<Favorite> favorites = new ArrayList<>();
            CompoundTag favoritesTag = data.getCompound("favorites");
            for (String key : favoritesTag.getAllKeys()) {
                Optional<UUID> player = uuid(key, "favorites");
                if (player.isEmpty()) {
                    continue;
                }
                ListTag entries = favoritesTag.getList(key, Tag.TAG_COMPOUND);
                for (int i = 0; i < entries.size(); i++) {
                    CompoundTag entry = entries.getCompound(i);
                    if (entry.hasUUID("shopId")) {
                        favorites.add(new Favorite(player.get(), entry.getUUID("shopId")));
                    } else {
                        reject("favorites of " + key + "[" + i + "] has no shopId");
                    }
                }
            }
            return new Shops(shops, favorites);
        }

        private Optional<ShopItem> shopItem(UUID shopId, int index, CompoundTag tag, int dataVersion) {
            UUID listingId = tag.hasUUID("itemId") ? tag.getUUID("itemId")
                    : LegacyImportWriter.derived("listing-id", shopId + ":" + index);
            CompoundTag stack = tag.getCompound("itemStack");
            int count = stackCount(stack);
            Optional<Item> item;
            try {
                item = items.resolve(stack, count, dataVersion);
            } catch (RuntimeException e) {
                reject("listing " + listingId + " in shop " + shopId + ": item stack could not be encoded (" + e + ")");
                return Optional.empty();
            }
            return Optional.of(new ShopItem(listingId, item, tag.getDouble("price"), tag.getInt("stock"),
                    tag.getLong("totalSold")));
        }

        Dailies dailies(CompoundTag data) {
            List<Daily> dailies = new ArrayList<>();
            CompoundTag players = data.getCompound("players");
            for (String key : players.getAllKeys()) {
                CompoundTag entry = players.getCompound(key);
                uuid(key, "daily rewards").ifPresent(player ->
                        dailies.add(new Daily(player, entry.getInt("streak"), entry.getLong("lastClaimDay"))));
            }
            return new Dailies(dailies);
        }

        History history(CompoundTag data) {
            List<HistoryLine> lines = new ArrayList<>();
            CompoundTag transactions = data.getCompound("transactions");
            for (String key : transactions.getAllKeys()) {
                Optional<UUID> player = uuid(key, "transactions");
                if (player.isEmpty()) {
                    continue;
                }
                ListTag list = transactions.getList(key, Tag.TAG_COMPOUND);
                for (int i = 0; i < list.size(); i++) {
                    CompoundTag entry = list.getCompound(i);
                    lines.add(new HistoryLine(player.get(), entry.getString("type"), entry.getDouble("amount"),
                            entry.getString("description"), entry.getLong("timestamp")));
                }
            }
            return new History(lines);
        }

        private Optional<UUID> uuid(String key, String where) {
            try {
                return Optional.of(UUID.fromString(key));
            } catch (IllegalArgumentException e) {
                reject(where + ": invalid player UUID key '" + key + "'");
                return Optional.empty();
            }
        }

        private void reject(String problem) {
            problems.add(problem + "; skipped");
            unreadable++;
        }
    }

    /** 1.20.5+ stacks store {@code count} as an int; older stacks a {@code Count} byte. */
    static int stackCount(CompoundTag stack) {
        int count;
        if (stack.contains("count", Tag.TAG_ANY_NUMERIC)) {
            count = stack.getInt("count");
        } else if (stack.contains("Count", Tag.TAG_ANY_NUMERIC)) {
            count = stack.getByte("Count");
        } else {
            count = 1;
        }
        return Math.max(1, count);
    }
}

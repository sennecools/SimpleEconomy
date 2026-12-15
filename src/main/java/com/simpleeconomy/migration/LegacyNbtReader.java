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
//? if >=1.21.5 {
/*import net.minecraft.core.UUIDUtil;
*///?}
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
//? if >=1.21.5 {
/*import net.minecraft.nbt.NumericTag;
*///?}
//? if <1.21.5 {
import net.minecraft.nbt.Tag;
//?}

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
import java.util.Set;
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
        if (hasNumber(root, "DataVersion")) {
            dataVersion = intValue(root, "DataVersion");
        } else {
//? if >=1.21.6 {
/*            dataVersion = SharedConstants.getCurrentVersion().dataVersion().version();
*///?} else {
            dataVersion = SharedConstants.getCurrentVersion().getDataVersion().getVersion();
//?}
            parse.problems.add(component.fileName() + " has no DataVersion; items assumed to be from data version "
                    + dataVersion);
        }
        CompoundTag data = hasCompound(root, "data") ? compound(root, "data") : root;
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
            CompoundTag tag = compound(data, "balances");
            for (String key : keys(tag)) {
                uuid(key, "balance").ifPresent(player -> balances.add(new Balance(player, doubleValue(tag, key))));
            }
            return new Balances(balances);
        }

        PlayerData playerData(CompoundTag data) {
            List<UUID> flags = new ArrayList<>();
            List<CompoundTag> list = compounds(data, "receivedStartingBalance");
            for (int i = 0; i < list.size(); i++) {
                Optional<UUID> flag = storedUuid(list.get(i), "uuid");
                if (flag.isPresent()) {
                    flags.add(flag.get());
                } else {
                    reject("receivedStartingBalance[" + i + "] has no uuid");
                }
            }
            List<OfflineSales> sales = new ArrayList<>();
            CompoundTag offline = compound(data, "pendingOfflineSales");
            for (String key : keys(offline)) {
                CompoundTag entry = compound(offline, key);
                uuid(key, "pending offline sales").ifPresent(player ->
                        sales.add(new OfflineSales(player, intValue(entry, "saleCount"), doubleValue(entry, "totalCoins"))));
            }
            return new PlayerData(flags, sales);
        }

        Shops shops(CompoundTag data, int dataVersion) {
            List<Shop> shops = new ArrayList<>();
            List<CompoundTag> list = compounds(data, "shops");
            for (int i = 0; i < list.size(); i++) {
                CompoundTag tag = list.get(i);
                Optional<UUID> shop = storedUuid(tag, "shopId");
                Optional<UUID> owner = storedUuid(tag, "ownerUUID");
                if (shop.isEmpty() || owner.isEmpty()) {
                    reject("shops[" + i + "] has no shopId or ownerUUID; its "
                            + compounds(tag, "items").size() + " item(s) cannot be attributed");
                    continue;
                }
                UUID shopId = shop.get();
                List<ShopItem> shopItems = new ArrayList<>();
                List<CompoundTag> itemTags = compounds(tag, "items");
                for (int j = 0; j < itemTags.size(); j++) {
                    shopItem(shopId, j, itemTags.get(j), dataVersion).ifPresent(shopItems::add);
                }
                shops.add(new Shop(shopId, owner.get(), stringValue(tag, "ownerName"), stringValue(tag, "shopName"),
                        stringValue(tag, "description"), longValue(tag, "createdTime"), booleanValue(tag, "featured"),
                        shopItems));
            }
            List<Favorite> favorites = new ArrayList<>();
            CompoundTag favoritesTag = compound(data, "favorites");
            for (String key : keys(favoritesTag)) {
                Optional<UUID> player = uuid(key, "favorites");
                if (player.isEmpty()) {
                    continue;
                }
                List<CompoundTag> entries = compounds(favoritesTag, key);
                for (int i = 0; i < entries.size(); i++) {
                    Optional<UUID> shopId = storedUuid(entries.get(i), "shopId");
                    if (shopId.isPresent()) {
                        favorites.add(new Favorite(player.get(), shopId.get()));
                    } else {
                        reject("favorites of " + key + "[" + i + "] has no shopId");
                    }
                }
            }
            return new Shops(shops, favorites);
        }

        private Optional<ShopItem> shopItem(UUID shopId, int index, CompoundTag tag, int dataVersion) {
            UUID listingId = storedUuid(tag, "itemId")
                    .orElseGet(() -> LegacyImportWriter.derived("listing-id", shopId + ":" + index));
            CompoundTag stack = compound(tag, "itemStack");
            int count = stackCount(stack);
            Optional<Item> item;
            try {
                item = items.resolve(stack, count, dataVersion);
            } catch (RuntimeException e) {
                reject("listing " + listingId + " in shop " + shopId + ": item stack could not be encoded (" + e + ")");
                return Optional.empty();
            }
            return Optional.of(new ShopItem(listingId, item, doubleValue(tag, "price"), intValue(tag, "stock"),
                    longValue(tag, "totalSold")));
        }

        Dailies dailies(CompoundTag data) {
            List<Daily> dailies = new ArrayList<>();
            CompoundTag players = compound(data, "players");
            for (String key : keys(players)) {
                CompoundTag entry = compound(players, key);
                uuid(key, "daily rewards").ifPresent(player ->
                        dailies.add(new Daily(player, intValue(entry, "streak"), longValue(entry, "lastClaimDay"))));
            }
            return new Dailies(dailies);
        }

        History history(CompoundTag data) {
            List<HistoryLine> lines = new ArrayList<>();
            CompoundTag transactions = compound(data, "transactions");
            for (String key : keys(transactions)) {
                Optional<UUID> player = uuid(key, "transactions");
                if (player.isEmpty()) {
                    continue;
                }
                for (CompoundTag entry : compounds(transactions, key)) {
                    lines.add(new HistoryLine(player.get(), stringValue(entry, "type"), doubleValue(entry, "amount"),
                            stringValue(entry, "description"), longValue(entry, "timestamp")));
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
        if (hasNumber(stack, "count")) {
            count = intValue(stack, "count");
        } else if (hasNumber(stack, "Count")) {
            count = byteValue(stack, "Count");
        } else {
            count = 1;
        }
        return Math.max(1, count);
    }

    static String stringValue(CompoundTag tag, String key) {
//? if >=1.21.5 {
/*        return tag.getStringOr(key, "");
*///?} else {
        return tag.getString(key);
//?}
    }

//? if >=1.21.5 {
/*private static boolean hasNumber(CompoundTag tag, String key) {
        return tag.get(key) instanceof NumericTag;
    }

    private static boolean hasCompound(CompoundTag tag, String key) {
        return tag.get(key) instanceof CompoundTag;
    }

    private static Set<String> keys(CompoundTag tag) {
        return tag.keySet();
    }

    private static CompoundTag compound(CompoundTag tag, String key) {
        return tag.getCompoundOrEmpty(key);
    }

    private static List<CompoundTag> compounds(CompoundTag tag, String key) {
        ListTag list = tag.getListOrEmpty(key);
        List<CompoundTag> compounds = list.compoundStream().toList();
        return compounds.size() == list.size() ? compounds : List.of();
    }

    private static Optional<UUID> storedUuid(CompoundTag tag, String key) {
        return tag.getIntArray(key).filter(ints -> ints.length == 4).map(UUIDUtil::uuidFromIntArray);
    }

    private static byte byteValue(CompoundTag tag, String key) {
        return tag.getByteOr(key, (byte) 0);
    }

    private static int intValue(CompoundTag tag, String key) {
        return tag.getIntOr(key, 0);
    }

    private static long longValue(CompoundTag tag, String key) {
        return tag.getLongOr(key, 0L);
    }

    private static double doubleValue(CompoundTag tag, String key) {
        return tag.getDoubleOr(key, 0.0);
    }

    private static boolean booleanValue(CompoundTag tag, String key) {
        return tag.getBooleanOr(key, false);
    }
*///?} else {
    private static boolean hasNumber(CompoundTag tag, String key) {
        return tag.contains(key, Tag.TAG_ANY_NUMERIC);
    }

    private static boolean hasCompound(CompoundTag tag, String key) {
        return tag.contains(key, Tag.TAG_COMPOUND);
    }

    private static Set<String> keys(CompoundTag tag) {
        return tag.getAllKeys();
    }

    private static CompoundTag compound(CompoundTag tag, String key) {
        return tag.getCompound(key);
    }

    private static List<CompoundTag> compounds(CompoundTag tag, String key) {
        ListTag list = tag.getList(key, Tag.TAG_COMPOUND);
        List<CompoundTag> compounds = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            compounds.add(list.getCompound(i));
        }
        return compounds;
    }

    private static Optional<UUID> storedUuid(CompoundTag tag, String key) {
        return tag.hasUUID(key) ? Optional.of(tag.getUUID(key)) : Optional.empty();
    }

    private static byte byteValue(CompoundTag tag, String key) {
        return tag.getByte(key);
    }

    private static int intValue(CompoundTag tag, String key) {
        return tag.getInt(key);
    }

    private static long longValue(CompoundTag tag, String key) {
        return tag.getLong(key);
    }

    private static double doubleValue(CompoundTag tag, String key) {
        return tag.getDouble(key);
    }

    private static boolean booleanValue(CompoundTag tag, String key) {
        return tag.getBoolean(key);
    }
//?}
}

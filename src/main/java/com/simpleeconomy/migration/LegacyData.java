package com.simpleeconomy.migration;

import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.market.MarketCategory;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Loader-free model of the v1 SavedData contents; money stays the raw v1 {@code double} until conversion. */
public final class LegacyData {

    private LegacyData() {
    }

    public sealed interface ComponentData permits Balances, PlayerData, Shops, Dailies, History {
        int records();
    }

    public record Balance(UUID player, double amount) {
    }

    public record Balances(List<Balance> balances) implements ComponentData {
        public Balances {
            balances = List.copyOf(balances);
        }

        @Override
        public int records() {
            return balances.size();
        }
    }

    public record OfflineSales(UUID player, int saleCount, double totalCoins) {
    }

    public record PlayerData(List<UUID> startingFlags, List<OfflineSales> offlineSales) implements ComponentData {
        public PlayerData {
            startingFlags = List.copyOf(startingFlags);
            offlineSales = List.copyOf(offlineSales);
        }

        @Override
        public int records() {
            return startingFlags.size() + offlineSales.size();
        }
    }

    /** An item stack from v1; {@code count} is the stack size one v1 stock unit and one v1 price stand for. */
    public record Item(ItemKey key, int count, String displayName, MarketCategory category) {
        public Item {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(displayName, "displayName");
            Objects.requireNonNull(category, "category");
        }
    }

    /** {@code item} is empty when the v1 stack tag had no item id (nothing left to keep). */
    public record ShopItem(UUID listingId, Optional<Item> item, double price, int stock, long totalSold) {
        public static final int INFINITE_STOCK = -1;
    }

    public record Shop(UUID shopId, UUID owner, String ownerName, String name, String description, long createdTime,
                       boolean featured, List<ShopItem> items) {
        public Shop {
            items = List.copyOf(items);
        }
    }

    public record Favorite(UUID player, UUID shopId) {
    }

    public record Shops(List<Shop> shops, List<Favorite> favorites) implements ComponentData {
        public Shops {
            shops = List.copyOf(shops);
            favorites = List.copyOf(favorites);
        }

        @Override
        public int records() {
            return shops.size() + shops.stream().mapToInt(shop -> shop.items().size()).sum() + favorites.size();
        }
    }

    /** {@code lastClaimEpochDay} is a v1 epoch day; 0 means never claimed. */
    public record Daily(UUID player, int streak, long lastClaimEpochDay) {
    }

    public record Dailies(List<Daily> dailies) implements ComponentData {
        public Dailies {
            dailies = List.copyOf(dailies);
        }

        @Override
        public int records() {
            return dailies.size();
        }
    }

    public record HistoryLine(UUID player, String type, double amount, String description, long timestamp) {
    }

    public record History(List<HistoryLine> lines) implements ComponentData {
        public History {
            lines = List.copyOf(lines);
        }

        @Override
        public int records() {
            return lines.size();
        }
    }
}

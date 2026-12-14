package com.simpleeconomy.market;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/** Immutable committed market state; holds ACTIVE listings and OPEN buy orders only. */
final class MarketSnapshot implements MarketView {

    private static final Comparator<ListingRecord> NEWEST = Comparator.comparingLong(ListingRecord::createdAt).reversed()
            .thenComparing(ListingRecord::listingId);
    private static final Comparator<ShopRecord> SHOP_ORDER = Comparator.comparing(ShopRecord::kind,
                    Comparator.comparing(kind -> kind == ShopKind.PLAYER))
            .thenComparing(ShopRecord::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(ShopRecord::shopId);
    private static final Comparator<BuyOrderRecord> ORDER_ORDER = Comparator.comparingLong(BuyOrderRecord::createdAt)
            .reversed().thenComparing(BuyOrderRecord::orderId);

    private final Clock clock;
    private final Map<UUID, ShopRecord> shops;
    private final Map<UUID, ShopRecord> shopsByOwner;
    private final List<ShopRecord> shopList;
    private final Map<UUID, ListingRecord> listings;
    private final Map<UUID, List<ListingRecord>> listingsByShop;
    private final List<ListingRecord> listingList;
    private final Map<UUID, BuyOrderRecord> orders;
    private final List<BuyOrderRecord> orderList;
    private final Map<UUID, Set<UUID>> favorites;

    MarketSnapshot(Clock clock, Collection<ShopRecord> shops, Collection<ListingRecord> listings,
            Collection<BuyOrderRecord> orders, Map<UUID, Set<UUID>> favorites) {
        this.clock = clock;
        Map<UUID, ShopRecord> shopMap = new HashMap<>();
        Map<UUID, ShopRecord> byOwner = new HashMap<>();
        for (ShopRecord shop : shops) {
            shopMap.put(shop.shopId(), shop);
            shop.owner().ifPresent(owner -> byOwner.put(owner, shop));
        }
        this.shops = Map.copyOf(shopMap);
        this.shopsByOwner = Map.copyOf(byOwner);
        this.shopList = shopMap.values().stream().sorted(SHOP_ORDER).toList();

        Map<UUID, ListingRecord> listingMap = new HashMap<>();
        for (ListingRecord listing : listings) {
            if (listing.state() == ListingState.ACTIVE) {
                listingMap.put(listing.listingId(), listing);
            }
        }
        this.listings = Map.copyOf(listingMap);
        this.listingList = listingMap.values().stream().sorted(NEWEST).toList();
        Map<UUID, List<ListingRecord>> byShop = new HashMap<>();
        for (ListingRecord listing : listingList) {
            byShop.computeIfAbsent(listing.shopId(), id -> new ArrayList<>()).add(listing);
        }
        Map<UUID, List<ListingRecord>> frozenByShop = new HashMap<>();
        byShop.forEach((shopId, list) -> frozenByShop.put(shopId, List.copyOf(list)));
        this.listingsByShop = Map.copyOf(frozenByShop);

        Map<UUID, BuyOrderRecord> orderMap = new HashMap<>();
        for (BuyOrderRecord order : orders) {
            if (order.state() == BuyOrderState.OPEN) {
                orderMap.put(order.orderId(), order);
            }
        }
        this.orders = Map.copyOf(orderMap);
        this.orderList = orderMap.values().stream().sorted(ORDER_ORDER).toList();

        Map<UUID, Set<UUID>> favoriteMap = new HashMap<>();
        favorites.forEach((player, set) -> {
            if (!set.isEmpty()) {
                favoriteMap.put(player, Set.copyOf(set));
            }
        });
        this.favorites = Map.copyOf(favoriteMap);
    }

    static MarketSnapshot empty(Clock clock) {
        return new MarketSnapshot(clock, List.of(), List.of(), List.of(), Map.of());
    }

    MarketSnapshot apply(MarketChanges changes) {
        Map<UUID, ShopRecord> shopMap = new HashMap<>(shops);
        changes.shops.forEach(shop -> shopMap.put(shop.shopId(), shop));
        Map<UUID, ListingRecord> listingMap = new HashMap<>(listings);
        changes.listings.forEach(listing -> listingMap.put(listing.listingId(), listing));
        Map<UUID, BuyOrderRecord> orderMap = new HashMap<>(orders);
        changes.orders.forEach(order -> orderMap.put(order.orderId(), order));
        Map<UUID, Set<UUID>> favoriteMap = new HashMap<>();
        favorites.forEach((player, set) -> favoriteMap.put(player, new HashSet<>(set)));
        for (MarketChanges.Favorite change : changes.favorites) {
            Set<UUID> set = favoriteMap.computeIfAbsent(change.player(), id -> new HashSet<>());
            if (change.favorite()) {
                set.add(change.shopId());
            } else {
                set.remove(change.shopId());
            }
        }
        return new MarketSnapshot(clock, shopMap.values(), listingMap.values(), orderMap.values(), favoriteMap);
    }

    @Override
    public Page<ListingRecord> search(MarketQuery query) {
        long now = clock.millis();
        String needle = query.search().strip().toLowerCase(Locale.ROOT);
        Set<UUID> favoriteShops = query.favoritesOnly() ? favorites(query.viewer()) : Set.of();
        Stream<ListingRecord> stream = query.shopId().map(id -> listingsByShop.getOrDefault(id, List.of()))
                .orElse(listingList).stream()
                .filter(listing -> query.category().map(category -> listing.category() == category).orElse(true))
                .filter(listing -> !query.favoritesOnly() || favoriteShops.contains(listing.shopId()))
                .filter(listing -> needle.isEmpty()
                        || listing.displayName().toLowerCase(Locale.ROOT).contains(needle)
                        || listing.item().itemId().toLowerCase(Locale.ROOT).contains(needle));
        List<ListingRecord> matches = stream.sorted(comparator(query.sort(), now)).toList();
        int pageCount = Math.max(1, (matches.size() + query.pageSize() - 1) / query.pageSize());
        int page = Math.clamp(query.page(), 0, pageCount - 1);
        int from = Math.min(matches.size(), page * query.pageSize());
        int to = Math.min(matches.size(), from + query.pageSize());
        return new Page<>(matches.subList(from, to), page, pageCount);
    }

    private static Comparator<ListingRecord> comparator(MarketSort sort, long now) {
        Comparator<ListingRecord> primary = switch (sort) {
            case NEWEST -> Comparator.<ListingRecord, Boolean>comparing(listing -> !featured(listing, now))
                    .thenComparing(NEWEST);
            case PRICE_LOW -> Comparator.comparingLong(ListingRecord::unitPrice);
            case PRICE_HIGH -> Comparator.comparingLong(ListingRecord::unitPrice).reversed();
            case NAME -> Comparator.comparing(ListingRecord::displayName, String.CASE_INSENSITIVE_ORDER);
            case BEST_SELLING -> Comparator.comparingLong(ListingRecord::totalSold).reversed();
        };
        return primary.thenComparing(NEWEST);
    }

    private static boolean featured(ListingRecord listing, long now) {
        return listing.featuredUntil().isPresent() && listing.featuredUntil().getAsLong() > now;
    }

    @Override
    public Optional<ShopRecord> shop(UUID shopId) {
        return Optional.ofNullable(shops.get(shopId));
    }

    @Override
    public Optional<ShopRecord> shopOf(UUID owner) {
        return Optional.ofNullable(shopsByOwner.get(owner));
    }

    @Override
    public List<ShopRecord> shops() {
        return shopList;
    }

    @Override
    public Optional<ListingRecord> listing(UUID listingId) {
        return Optional.ofNullable(listings.get(listingId));
    }

    @Override
    public List<ListingRecord> listingsOf(UUID shopId) {
        return listingsByShop.getOrDefault(shopId, List.of());
    }

    @Override
    public List<ListingRecord> featured(long now) {
        return listingList.stream()
                .filter(listing -> featured(listing, now))
                .sorted(Comparator.comparingLong((ListingRecord listing) -> listing.featuredUntil().getAsLong())
                        .reversed().thenComparing(NEWEST))
                .toList();
    }

    @Override
    public List<BuyOrderRecord> openBuyOrders() {
        return orderList;
    }

    @Override
    public Set<UUID> favorites(UUID player) {
        return favorites.getOrDefault(player, Set.of());
    }

    Optional<BuyOrderRecord> order(UUID orderId) {
        return Optional.ofNullable(orders.get(orderId));
    }
}

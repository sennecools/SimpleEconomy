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
import java.util.function.Predicate;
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
        return page(matches(query), query);
    }

    @Override
    public Page<ListingGroup> searchGroups(MarketQuery query, Predicate<ListingRecord> oneOff) {
        List<ListingRecord> matches = matches(query);
        return page(inOwnShop(query) ? matches.stream().map(listing -> new ListingGroup(List.of(listing))).toList()
                : group(matches, oneOff), query);
    }

    private List<ListingRecord> matches(MarketQuery query) {
        long now = clock.millis();
        String needle = query.search().strip().toLowerCase(Locale.ROOT);
        Set<UUID> favoriteShops = query.favoritesOnly() ? favorites(query.viewer()) : Set.of();
        List<ListingRecord> source = query.featuredOnly() ? featured(now) : listingList;
        Stream<ListingRecord> stream = source.stream()
                .filter(listing -> query.shopId().map(listing.shopId()::equals).orElse(true))
                .filter(listing -> query.category().map(category -> listing.category() == category).orElse(true))
                .filter(listing -> !query.favoritesOnly() || favoriteShops.contains(listing.shopId()))
                .filter(listing -> needle.isEmpty()
                        || listing.displayName().toLowerCase(Locale.ROOT).contains(needle)
                        || listing.item().itemId().toLowerCase(Locale.ROOT).contains(needle));
        if (!query.featuredOnly()) {
            stream = stream.sorted(comparator(query.sort(), now));
        }
        if (!inOwnShop(query)) {
            stream = stream.sorted(Comparator.comparing(ListingRecord::soldOut));
        }
        return stream.toList();
    }

    private boolean inOwnShop(MarketQuery query) {
        return query.shopId().isPresent() && query.shopId().equals(shopOf(query.viewer()).map(ShopRecord::shopId));
    }

    private static List<ListingGroup> group(List<ListingRecord> listings, Predicate<ListingRecord> oneOff) {
        Map<GroupKey, Integer> candidates = new HashMap<>();
        for (ListingRecord listing : listings) {
            if (oneItemLeft(listing)) {
                candidates.merge(GroupKey.of(listing), 1, Integer::sum);
            }
        }
        List<List<ListingRecord>> groups = new ArrayList<>();
        Map<GroupKey, List<ListingRecord>> variants = new HashMap<>();
        for (ListingRecord listing : listings) {
            GroupKey key = GroupKey.of(listing);
            // Testing a listing decodes its item, so listings without a possible partner skip it.
            if (!oneItemLeft(listing) || candidates.get(key) < 2 || !oneOff.test(listing)) {
                groups.add(List.of(listing));
                continue;
            }
            variants.computeIfAbsent(key, first -> {
                List<ListingRecord> group = new ArrayList<>();
                groups.add(group);
                return group;
            }).add(listing);
        }
        return groups.stream().map(ListingGroup::new).toList();
    }

    private static boolean oneItemLeft(ListingRecord listing) {
        return listing.stock().orElse(0) == 1 && !listing.soldOut();
    }

    private record GroupKey(UUID shopId, String itemId, long price) {
        static GroupKey of(ListingRecord listing) {
            return new GroupKey(listing.shopId(), listing.item().itemId(), listing.price());
        }
    }

    private static <T> Page<T> page(List<T> matches, MarketQuery query) {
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
            case PRICE_LOW -> Comparator.comparingLong(ListingRecord::price);
            case PRICE_HIGH -> Comparator.comparingLong(ListingRecord::price).reversed();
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

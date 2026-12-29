package com.simpleeconomy.market;

import com.simpleeconomy.inventory.ItemKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What one market icon stands for and where it is. A listing's name says which one it is. */
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class MarketGroupTest {

    private static final long NOW = 1_000_000;
    private static final Predicate<ListingRecord> ONE_OFF = listing -> listing.item().itemId().endsWith("_sword")
            && listing.bundleSize() == 1 && listing.stock().equals(OptionalLong.of(1)) && listing.totalSold() == 0;

    private final UUID owner = UUID.randomUUID();
    private final UUID viewer = UUID.randomUUID();
    private final ShopRecord shop = shop(owner);
    private final ShopRecord otherShop = shop(UUID.randomUUID());
    private final List<ListingRecord> listings = new ArrayList<>();
    private long created;

    private static ShopRecord shop(UUID owner) {
        return new ShopRecord(UUID.randomUUID(), ShopKind.PLAYER, Optional.of(owner), "Shop", "", 0, 1, 1);
    }

    /** Each listing is older than the one before, so NEWEST keeps the order of these calls. */
    private ListingRecord add(ShopRecord in, String name, String item, long price, long bundleSize, OptionalLong stock,
            long sold, long featuredUntil) {
        ListingRecord listing = new ListingRecord(UUID.randomUUID(), in.shopId(),
                new ItemKey("minecraft:" + item, "{name:\"" + name + "\"}", 3955), name, MarketCategory.MISC, price, bundleSize,
                stock, OptionalLong.empty(), OptionalLong.empty(), ListingState.ACTIVE, 1,
                featuredUntil > 0 ? OptionalLong.of(featuredUntil) : OptionalLong.empty(), sold, --created, created);
        listings.add(listing);
        return listing;
    }

    private ListingRecord sword(ShopRecord in, String name, long price) {
        return add(in, name, "iron_sword", price, 1, OptionalLong.of(1), 0, 0);
    }

    private void stone(String name, long price, long stock) {
        add(shop, name, "stone", price, 1, OptionalLong.of(stock), 0, 0);
    }

    private MarketSnapshot view(Map<UUID, Set<UUID>> favorites) {
        return new MarketSnapshot(Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC), List.of(shop, otherShop), listings,
                List.of(), favorites);
    }

    private MarketQuery query(UUID who, String search, MarketSort sort, Optional<UUID> in, boolean featured, int page, int size) {
        return new MarketQuery(who, Optional.empty(), search, sort, in, false, featured, page, size);
    }

    private List<List<String>> groups(MarketQuery query) {
        return names(view(Map.of()).searchGroups(query, ONE_OFF));
    }

    private static List<List<String>> names(Page<ListingGroup> page) {
        return page.items().stream()
                .map(group -> group.listings().stream().map(ListingRecord::displayName).toList()).toList();
    }

    private static List<List<String>> singles(String... names) {
        return List.of(names).stream().map(List::of).toList();
    }

    @Test
    void onlyAvailableOneOffsOfTheSameShopItemAndPriceShareAnIcon() {
        ListingRecord first = sword(shop, "a", 100);
        sword(otherShop, "other shop", 100);
        sword(shop, "other price", 101);
        add(shop, "other item", "gold_sword", 100, 1, OptionalLong.of(1), 0, 0);
        add(shop, "bulk", "iron_sword", 100, 1, OptionalLong.of(2), 0, 0);
        add(shop, "bulk rest", "iron_sword", 100, 1, OptionalLong.of(1), 1, 0);
        add(shop, "bundle", "iron_sword", 100, 2, OptionalLong.of(2), 0, 0);
        ListingRecord second = sword(shop, "b", 100);
        stone("stone", 100, 1);
        stone("more stone", 100, 1);
        add(shop, "sold", "iron_sword", 100, 1, OptionalLong.of(0), 1, 0);

        Page<ListingGroup> page = view(Map.of()).searchGroups(
                query(viewer, "", MarketSort.NEWEST, Optional.empty(), false, 0, 50), ONE_OFF);

        assertEquals(List.of(List.of("a", "b"), List.of("other shop"), List.of("other price"), List.of("other item"),
                List.of("bulk"), List.of("bulk rest"), List.of("bundle"), List.of("stone"), List.of("more stone"),
                List.of("sold")), names(page));
        ListingGroup group = page.items().getFirst();
        assertEquals(List.of(first, second), group.listings());
        assertEquals(first, group.lead());
        assertTrue(group.hasVariants());
        assertEquals(OptionalLong.of(2), group.stock());
        assertFalse(page.items().get(4).hasVariants());
        assertEquals(OptionalLong.of(2), page.items().get(4).stock());
    }

    @Test
    void anUnlimitedListingStaysUnlimited() {
        add(shop, "endless", "stone", 100, 1, OptionalLong.empty(), 0, 0);
        assertEquals(OptionalLong.empty(), new ListingGroup(listings).stock());
    }

    @Test
    void pagesCountIconsSoAGroupIsNeverSplitOrRepeated() {
        sword(shop, "a", 100);
        stone("stone", 5, 9);
        sword(shop, "b", 100);
        stone("brick", 6, 9);
        sword(shop, "c", 100);
        sword(shop, "dear", 900);
        stone("sand", 7, 9);

        List<List<String>> all = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            Page<ListingGroup> shown = view(Map.of()).searchGroups(
                    query(viewer, "", MarketSort.NEWEST, Optional.empty(), false, page, 2), ONE_OFF);
            assertEquals(3, shown.pageCount());
            assertEquals(page, shown.page());
            all.addAll(names(shown));
        }

        assertEquals(List.of(List.of("a", "b", "c"), List.of("stone"), List.of("brick"), List.of("dear"), List.of("sand")), all);
        Page<ListingGroup> last = view(Map.of()).searchGroups(
                query(viewer, "", MarketSort.NEWEST, Optional.empty(), false, 99, 2), ONE_OFF);
        assertEquals(2, last.page());
        assertEquals(singles("sand"), names(last));
        assertEquals(4, view(Map.of()).search(query(viewer, "", MarketSort.NEWEST, Optional.empty(), false, 0, 2)).pageCount());
    }

    @Test
    void theFilterDecidesWhichVariantsAreInAGroup() {
        sword(shop, "Fire blade", 100);
        sword(shop, "Ice blade", 100);
        sword(shop, "Fire edge", 100);
        sword(otherShop, "Fire dagger", 100);

        assertEquals(List.of(List.of("Fire blade", "Fire edge"), List.of("Fire dagger")),
                groups(query(viewer, "fire", MarketSort.NEWEST, Optional.empty(), false, 0, 10)));
        assertEquals(List.of(List.of("Fire dagger")), names(view(Map.of(viewer, Set.of(otherShop.shopId()))).searchGroups(
                new MarketQuery(viewer, Optional.empty(), "", MarketSort.NEWEST, Optional.empty(), true, 0, 10), ONE_OFF)));
    }

    @ParameterizedTest
    @EnumSource(MarketSort.class)
    void soldOutListingsComeLastInEverySortExceptInYourOwnShop(MarketSort sort) {
        add(shop, "d empty", "stone", 1, 1, OptionalLong.of(0), 90, NOW + 50);
        add(shop, "c", "stone", 30, 1, OptionalLong.of(5), 10, 0);
        add(shop, "a too few", "stone", 99, 8, OptionalLong.of(7), 80, 0);
        add(shop, "b", "stone", 20, 1, OptionalLong.empty(), 20, 0);
        add(shop, "e", "stone", 40, 1, OptionalLong.of(5), 5, NOW + 10);
        List<List<String>> expected = switch (sort) {
            case NEWEST -> singles("e", "c", "b", "d empty", "a too few");
            case PRICE_LOW -> singles("b", "c", "e", "d empty", "a too few");
            case PRICE_HIGH -> singles("e", "c", "b", "a too few", "d empty");
            case NAME -> singles("b", "c", "e", "a too few", "d empty");
            case BEST_SELLING -> singles("b", "c", "e", "d empty", "a too few");
        };
        List<List<String>> own = switch (sort) {
            case NEWEST -> singles("d empty", "e", "c", "a too few", "b");
            case PRICE_LOW -> singles("d empty", "b", "c", "e", "a too few");
            case PRICE_HIGH -> singles("a too few", "e", "c", "b", "d empty");
            case NAME -> singles("a too few", "b", "c", "d empty", "e");
            case BEST_SELLING -> singles("d empty", "a too few", "b", "c", "e");
        };

        assertEquals(expected, groups(query(viewer, "", sort, Optional.empty(), false, 0, 10)));
        assertEquals(expected, groups(query(viewer, "", sort, Optional.of(shop.shopId()), false, 0, 10)));
        assertEquals(expected, groups(query(owner, "", sort, Optional.empty(), false, 0, 10)));
        assertEquals(own, groups(query(owner, "", sort, Optional.of(shop.shopId()), false, 0, 10)));
        assertEquals(expected, view(Map.of()).search(query(viewer, "", sort, Optional.empty(), false, 0, 10)).items().stream()
                .map(listing -> List.of(listing.displayName())).toList());
    }

    @ParameterizedTest
    @EnumSource(MarketSort.class)
    void featuredOnlyShowsTheLongestFirstAndSoldOutLast(MarketSort sort) {
        add(shop, "empty", "stone", 1, 1, OptionalLong.of(0), 0, NOW + 900);
        add(shop, "short", "stone", 2, 1, OptionalLong.of(5), 0, NOW + 10);
        add(shop, "long", "stone", 3, 1, OptionalLong.of(5), 0, NOW + 500);
        add(shop, "over", "stone", 4, 1, OptionalLong.of(5), 0, NOW);
        stone("plain", 5, 5);
        add(shop, "blade", "iron_sword", 6, 1, OptionalLong.of(1), 0, NOW + 100);
        add(shop, "blade two", "iron_sword", 6, 1, OptionalLong.of(1), 0, NOW + 5);

        assertEquals(List.of(List.of("long"), List.of("blade", "blade two"), List.of("short"), List.of("empty")),
                groups(query(viewer, "", sort, Optional.empty(), true, 0, 10)));
        assertEquals(List.of(), groups(query(viewer, "", sort, Optional.of(otherShop.shopId()), true, 0, 10)));
    }

    @ParameterizedTest
    @EnumSource(MarketSort.class)
    void sellersSeeEveryListingOfTheirOwnShopSeparately(MarketSort sort) {
        ListingRecord first = sword(shop, "a", 100);
        ListingRecord second = sword(shop, "b", 100);

        assertEquals(singles("a", "b"), groups(query(owner, "", sort, Optional.of(shop.shopId()), false, 0, 10)));
        assertEquals(List.of(List.of("a", "b")), groups(query(viewer, "", sort, Optional.of(shop.shopId()), false, 0, 10)));
        assertEquals(List.of(first, second), view(Map.of()).listingsOf(shop.shopId()));
    }
}

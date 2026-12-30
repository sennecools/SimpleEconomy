package com.simpleeconomy.market;

import com.simpleeconomy.config.MarketSettings;
import com.simpleeconomy.economy.SystemAccounts;
import com.simpleeconomy.inventory.ItemKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarketServiceTest {

    private static final ItemKey DIAMOND = new ItemKey("minecraft:diamond", "{count:1,id:\"minecraft:diamond\"}", 3955);
    private static final ItemKey STONE = new ItemKey("minecraft:stone", "{count:1,id:\"minecraft:stone\"}", 3955);
    private static final long PRICE = 1_000;
    private static final long WRAPS_TO_TWO = 6_148_914_691_236_517_206L;

    @TempDir
    Path dir;

    private MarketTestKit kit;
    private MarketService market;
    private final UUID sellerId = UUID.randomUUID();
    private final UUID buyerId = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID();
    private FakeSeller seller;

    @BeforeEach
    void setUp() throws Exception {
        kit = new MarketTestKit(dir);
        market = kit.market;
        seller = new FakeSeller(sellerId);
        kit.account(sellerId);
    }

    @AfterEach
    void tearDown() throws Exception {
        kit.assertLedgerConsistent();
        kit.close();
    }

    private ShopRecord openShop() {
        MarketResult<ShopRecord> result = market.openShop(sellerId, "Gems").join();
        assertEquals(MarketStatus.SUCCESS, result.status());
        return result.value().orElseThrow();
    }

    private ListingRecord list(ItemKey item, long quantity, long price) {
        seller.give(item, quantity);
        MarketResult<ListingRecord> result = market.createListing(seller, item, "Diamond", MarketCategory.MISC, quantity,
                price).join();
        assertEquals(MarketStatus.SUCCESS, result.status());
        return result.value().orElseThrow();
    }

    private ListingRecord listBundle(ItemKey item, long quantity, long price, long bundleSize) {
        seller.give(item, quantity);
        MarketResult<ListingRecord> result = market.createListing(seller, item, "Diamond", MarketCategory.MISC, quantity,
                price, bundleSize).join();
        assertEquals(MarketStatus.SUCCESS, result.status());
        return result.value().orElseThrow();
    }

    private ListingRecord adminBundle(UUID shopId, OptionalLong stock, long price, long bundleSize, OptionalLong buyback) {
        MarketResult<ListingRecord> result = market.upsertAdminListing(adminId, shopId, Optional.empty(), 0, DIAMOND,
                "Diamond", MarketCategory.MISC, stock, price, bundleSize, buyback, OptionalLong.empty()).join();
        assertEquals(MarketStatus.SUCCESS, result.status());
        return result.value().orElseThrow();
    }

    private ListingRecord current(ListingRecord listing) {
        return market.view().listing(listing.listingId()).orElseThrow();
    }

    /** Buys on the terms in {@code seen}, as a menu opened at that moment would. */
    private CompletableFuture<MarketResult<Purchase>> buy(UUID buyer, ListingRecord seen, long purchases, UUID requestId) {
        return market.purchase(buyer, seen.listingId(), seen.revision(), seen.price(), seen.bundleSize(), purchases,
                requestId);
    }

    private MarketStatus buyStatus(ListingRecord seen, long purchases) {
        return buy(buyerId, seen, purchases, UUID.randomUUID()).join().status();
    }

    private void limits(long maxPrice, long maxStock) {
        kit.market(m -> new MarketSettings(m.salesTaxBps(), m.baseSlots(), m.maxExtraSlots(), m.extraSlotPrice(),
                m.featuredPrice(), m.featuredDurationSeconds(), m.maxFeaturedListings(), maxPrice, maxStock,
                m.maxShopNameLength(), m.buyOrdersEnabled(), m.maxOpenBuyOrders()));
    }

    private long noticeRows() throws Exception {
        return kit.count("SELECT COUNT(*) FROM sale_notices");
    }

    private List<MarketService.SaleNotice> claim(UUID account) {
        MarketResult<List<MarketService.SaleNotice>> result = market.claimSaleNotices(account).join();
        assertEquals(MarketStatus.SUCCESS, result.status());
        return result.value().orElseThrow();
    }

    private static MarketService.SaleNotice notice(ListingRecord listing, UUID buyer, Optional<String> name, long sales,
            long items, long income, long stock) {
        return new MarketService.SaleNotice(listing.listingId(), listing.displayName(), listing.item(), buyer, name, sales, items, income,
                MarketTestKit.START.toEpochMilli(), OptionalLong.of(stock));
    }

    private static <T> List<T> race(List<Supplier<CompletableFuture<T>>> calls) throws Exception {
        CyclicBarrier start = new CyclicBarrier(calls.size());
        List<T> results = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(calls.size())) {
            List<Future<T>> running = new ArrayList<>();
            for (Supplier<CompletableFuture<T>> call : calls) {
                running.add(threads.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return call.get().get(10, TimeUnit.SECONDS);
                }));
            }
            for (Future<T> result : running) {
                results.add(result.get());
            }
        }
        return results;
    }

    @Test
    void openShopIsIdempotentAndValidatesNames() {
        ShopRecord first = openShop();
        assertEquals(first, market.openShop(sellerId, "Other").join().value().orElseThrow());
        assertEquals(MarketStatus.INVALID, market.openShop(UUID.randomUUID(), "  ").join().status());
        assertEquals(MarketStatus.INVALID, market.openShop(UUID.randomUUID(), "§cRed").join().status());
        assertEquals("Shiny", market.renameShop(sellerId, " Shiny ").join().value().orElseThrow().name());
        assertEquals("Shiny", market.view().shopOf(sellerId).orElseThrow().name());
        assertEquals(MarketStatus.NOT_FOUND, market.renameShop(buyerId, "Nope").join().status());
    }

    @Test
    void createListingMovesItemsIntoStockAndRespectsSlots() throws Exception {
        kit.market(m -> MarketTestKit.with(m, 1, 18, 7, 5, true));
        assertEquals(MarketStatus.NOT_FOUND, market.createListing(seller, DIAMOND, "Diamond", MarketCategory.MISC, 1, PRICE)
                .join().status());
        openShop();
        ListingRecord listing = list(DIAMOND, 10, PRICE);
        assertEquals(OptionalLong.of(10), listing.stock());
        assertEquals(1, listing.revision());
        assertEquals(0, seller.count(DIAMOND));
        assertEquals(Optional.of(listing), market.view().listing(listing.listingId()));

        seller.give(STONE, 5);
        assertEquals(MarketStatus.NO_FREE_SLOT, market.createListing(seller, STONE, "Stone", MarketCategory.BUILDING, 5,
                PRICE).join().status());
        assertEquals(5, seller.count(STONE));
        assertEquals(MarketStatus.ITEMS_MISSING, market.restock(seller, listing.listingId(), 3).join().status());
        assertEquals(10, kit.unitsInStorage(DIAMOND));
    }

    @Test
    void itemWithTooMuchDataIsRefusedAndKept() throws Exception {
        openShop();
        ItemKey huge = new ItemKey("minecraft:paper", "x".repeat(60_001), 3955);
        seller.give(huge, 1);
        assertEquals(MarketStatus.TOO_MUCH_DATA, market.createListing(seller, huge, "Paper", MarketCategory.MISC, 1, PRICE)
                .join().status());
        assertEquals(1, seller.count(huge));
        assertEquals(0, kit.unitsInStorage(huge));
    }

    @Test
    void purchaseFromPlayerShopMovesMoneyTaxAndItemsAtomically() throws Exception {
        openShop();
        ListingRecord listing = list(DIAMOND, 10, PRICE);
        kit.fund(buyerId, 100_000);
        long sinkBefore = kit.system(SystemAccounts.SINK);

        MarketResult<Purchase> result = market.purchase(buyerId, listing.listingId(), 1, PRICE, 4, UUID.randomUUID()).join();

        assertEquals(MarketStatus.SUCCESS, result.status());
        Purchase purchase = result.value().orElseThrow();
        assertEquals(4_000, purchase.totalPrice());
        assertEquals(200, purchase.tax());
        assertEquals(1, purchase.inboxIds().size());
        assertEquals(96_000, kit.balance(buyerId));
        assertEquals(3_800, kit.balance(sellerId));
        assertEquals(sinkBefore + 200, kit.system(SystemAccounts.SINK));
        ListingRecord after = market.view().listing(listing.listingId()).orElseThrow();
        assertEquals(OptionalLong.of(6), after.stock());
        assertEquals(4, after.totalSold());
        assertEquals(1, after.revision());
        assertEquals(4, kit.inbox(buyerId, "MARKET_PURCHASE"));
        assertEquals(List.of(new MarketEvent.Sale(sellerId, buyerId, listing.listingId(), "Diamond", 4, 3_800)), kit.events);
        assertEquals(10, kit.unitsInStorage(DIAMOND));
    }

    @Test
    void purchaseReplaysTheSameRequestWithoutChargingTwice() throws Exception {
        openShop();
        ListingRecord listing = list(DIAMOND, 4, PRICE);
        kit.fund(buyerId, 100_000);
        UUID requestId = UUID.randomUUID();

        Purchase first = market.purchase(buyerId, listing.listingId(), 1, PRICE, 4, requestId).join().value().orElseThrow();
        MarketResult<Purchase> again = market.purchase(buyerId, listing.listingId(), 1, PRICE, 4, requestId).join();

        assertEquals(MarketStatus.SUCCESS, again.status());
        assertTrue(again.value().orElseThrow().ledger().replayed());
        assertEquals(first.ledger().transactionId(), again.value().orElseThrow().ledger().transactionId());
        assertEquals(96_000, kit.balance(buyerId));
        assertEquals(OptionalLong.of(0), market.view().listing(listing.listingId()).orElseThrow().stock());
        assertEquals(4, kit.inbox(buyerId, "MARKET_PURCHASE"));
        assertEquals(1, kit.events.size());
    }

    @Test
    void purchaseRejectsStaleTermsOwnListingAndShortFundsWithoutSideEffects() throws Exception {
        openShop();
        ListingRecord listing = list(DIAMOND, 5, PRICE);
        kit.fund(buyerId, 1_500);
        UUID id = listing.listingId();

        ListingRecord repriced = market.changePrice(sellerId, id, 1, 2 * PRICE).join().value().orElseThrow();
        assertEquals(2, repriced.revision());
        assertEquals(MarketStatus.STALE_TERMS, market.changePrice(sellerId, id, 1, PRICE).join().status());
        assertEquals(MarketStatus.NOT_OWNER, market.changePrice(buyerId, id, 2, PRICE).join().status());
        assertEquals(MarketStatus.STALE_TERMS, market.purchase(buyerId, id, 1, PRICE, 1, UUID.randomUUID()).join().status());
        assertEquals(MarketStatus.STALE_TERMS, market.purchase(buyerId, id, 2, PRICE, 1, UUID.randomUUID()).join().status());
        assertEquals(MarketStatus.OUT_OF_STOCK, market.purchase(buyerId, id, 2, 2 * PRICE, 6, UUID.randomUUID()).join()
                .status());
        assertEquals(MarketStatus.INSUFFICIENT_FUNDS, market.purchase(buyerId, id, 2, 2 * PRICE, 1, UUID.randomUUID())
                .join().status());
        assertEquals(MarketStatus.INVALID, market.purchase(sellerId, id, 2, 2 * PRICE, 1, UUID.randomUUID()).join()
                .status());
        assertEquals(MarketStatus.NOT_FOUND, market.purchase(buyerId, UUID.randomUUID(), 1, PRICE, 1, UUID.randomUUID())
                .join().status());

        assertEquals(1_500, kit.balance(buyerId));
        assertEquals(OptionalLong.of(5), market.view().listing(id).orElseThrow().stock());
        assertEquals(0, kit.inbox(buyerId, "MARKET_PURCHASE"));
        assertEquals(5, kit.unitsInStorage(DIAMOND));
    }

    @Test
    void concurrentBuyersNeverOversellAndConserveMoneyAndItems() throws Exception {
        openShop();
        ListingRecord listing = list(DIAMOND, 5, PRICE);
        List<UUID> buyers = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            UUID buyer = UUID.randomUUID();
            kit.fund(buyer, 10_000);
            buyers.add(buyer);
        }
        List<Supplier<CompletableFuture<MarketStatus>>> calls = new ArrayList<>();
        for (UUID buyer : buyers) {
            calls.add(() -> market.purchase(buyer, listing.listingId(), 1, PRICE, 1, UUID.randomUUID())
                    .thenApply(MarketResult::status));
        }
        List<MarketStatus> results = race(calls);
        long sold = results.stream().filter(MarketStatus.SUCCESS::equals).count();
        long outOfStock = results.stream().filter(MarketStatus.OUT_OF_STOCK::equals).count();

        assertEquals(5, sold);
        assertEquals(7, outOfStock);
        assertEquals(OptionalLong.of(0), market.view().listing(listing.listingId()).orElseThrow().stock());
        assertEquals(5, kit.count("SELECT COALESCE(SUM(quantity), 0) FROM inbox_items WHERE source = 'MARKET_PURCHASE'"));
        long spent = buyers.stream().mapToLong(b -> 10_000 - kit.balance(b)).sum();
        assertEquals(5 * PRICE, spent);
        assertEquals(5 * PRICE - 5 * 50, kit.balance(sellerId));
        assertEquals(5, kit.unitsInStorage(DIAMOND));
    }

    @Test
    void priceChangeRacingAPurchaseLetsExactlyOneTermsWin() throws Exception {
        openShop();
        ListingRecord listing = list(DIAMOND, 5, PRICE);
        kit.fund(buyerId, 100_000);

        CompletableFuture<MarketResult<ListingRecord>> reprice = market.changePrice(sellerId, listing.listingId(), 1, 5 * PRICE);
        CompletableFuture<MarketResult<Purchase>> buy = market.purchase(buyerId, listing.listingId(), 1, PRICE, 1,
                UUID.randomUUID());

        assertEquals(MarketStatus.SUCCESS, reprice.join().status());
        assertEquals(MarketStatus.STALE_TERMS, buy.join().status());
        assertEquals(100_000, kit.balance(buyerId));
        ListingRecord current = market.view().listing(listing.listingId()).orElseThrow();
        assertEquals(5 * PRICE, current.price());
        assertEquals(MarketStatus.SUCCESS, market.purchase(buyerId, current.listingId(), current.revision(),
                current.price(), 1, UUID.randomUUID()).join().status());
    }

    @Test
    void withdrawRemoveAndRestockKeepEveryUnitAccountedFor() throws Exception {
        openShop();
        ListingRecord listing = list(DIAMOND, 10, PRICE);
        UUID id = listing.listingId();

        assertEquals(MarketStatus.NOT_OWNER, market.withdrawStock(buyerId, id, 1).join().status());
        assertEquals(MarketStatus.OUT_OF_STOCK, market.withdrawStock(sellerId, id, 11).join().status());
        assertEquals(OptionalLong.of(7), market.withdrawStock(sellerId, id, 3).join().value().orElseThrow().stock());
        assertEquals(3, kit.inbox(sellerId, "LISTING_WITHDRAW"));

        seller.give(DIAMOND, 4);
        assertEquals(OptionalLong.of(11), market.restock(seller, id, 4).join().value().orElseThrow().stock());
        assertEquals(1, market.view().listing(id).orElseThrow().revision());

        assertEquals(MarketStatus.STALE_TERMS, market.removeListing(sellerId, id, 2).join().status());
        ListingRecord removed = market.removeListing(sellerId, id, 1).join().value().orElseThrow();
        assertEquals(ListingState.REMOVED, removed.state());
        assertEquals(OptionalLong.of(0), removed.stock());
        assertEquals(2, removed.revision());
        assertEquals(11, kit.inbox(sellerId, "LISTING_REMOVED"));
        assertTrue(market.view().listing(id).isEmpty());
        assertTrue(market.view().listingsOf(listing.shopId()).isEmpty());
        assertEquals(14, kit.unitsInStorage(DIAMOND));
    }

    @Test
    void restockRacingARemovalReturnsTheTakenItemsToTheInbox() throws Exception {
        openShop();
        ListingRecord listing = list(DIAMOND, 2, PRICE);
        seller.give(DIAMOND, 5);
        AtomicReference<CompletableFuture<MarketResult<ListingRecord>>> removal = new AtomicReference<>();
        seller.duringTake = () -> removal.set(market.removeListing(sellerId, listing.listingId(), 1));

        MarketResult<ListingRecord> restock = market.restock(seller, listing.listingId(), 5).join();

        assertEquals(MarketStatus.SUCCESS, removal.get().join().status());
        assertEquals(MarketStatus.STALE_TERMS, restock.status());
        assertEquals(0, seller.count(DIAMOND));
        assertEquals(2, kit.inbox(sellerId, "LISTING_REMOVED"));
        assertEquals(5, kit.inbox(sellerId, "HANDOFF_RETURN"));
        assertEquals(7, kit.unitsInStorage(DIAMOND));
    }

    @Test
    void extraSlotsAreChargedOnceAndCapped() throws Exception {
        kit.market(m -> MarketTestKit.with(m, 1, 1, 7, 5, true));
        openShop();
        long price = kit.config.get().market().extraSlotPrice();
        kit.fund(sellerId, 3 * price);
        UUID requestId = UUID.randomUUID();

        assertEquals(1, market.buyExtraSlot(sellerId, requestId).join().value().orElseThrow().extraSlots());
        assertEquals(1, market.buyExtraSlot(sellerId, requestId).join().value().orElseThrow().extraSlots());
        assertEquals(2 * price, kit.balance(sellerId));
        assertEquals(MarketStatus.LIMIT_EXCEEDED, market.buyExtraSlot(sellerId, UUID.randomUUID()).join().status());
        assertEquals(2 * price, kit.balance(sellerId));
        assertEquals(MarketStatus.NOT_FOUND, market.buyExtraSlot(buyerId, UUID.randomUUID()).join().status());

        list(DIAMOND, 1, PRICE);
        list(STONE, 1, PRICE);
        assertEquals(2, market.view().listingsOf(market.view().shopOf(sellerId).orElseThrow().shopId()).size());
    }

    @Test
    void featuringChargesRespectsTheLimitAndSortsFirst() throws Exception {
        kit.market(m -> MarketTestKit.with(m, 9, 18, 1, 5, true));
        openShop();
        long price = kit.config.get().market().featuredPrice();
        kit.fund(sellerId, 2 * price);
        ListingRecord older = list(DIAMOND, 1, PRICE);
        ListingRecord other = list(STONE, 1, PRICE);
        UUID requestId = UUID.randomUUID();

        ListingRecord featured = market.feature(sellerId, older.listingId(), requestId).join().value().orElseThrow();
        long expectedUntil = MarketTestKit.START.toEpochMilli() + kit.config.get().market().featuredDurationSeconds() * 1000;
        assertEquals(OptionalLong.of(expectedUntil), featured.featuredUntil());
        assertEquals(1, featured.revision());
        assertEquals(MarketStatus.SUCCESS, market.feature(sellerId, older.listingId(), requestId).join().status());
        assertEquals(price, kit.balance(sellerId));
        assertEquals(MarketStatus.INVALID, market.feature(sellerId, older.listingId(), UUID.randomUUID()).join().status());
        assertEquals(MarketStatus.FEATURE_LIMIT, market.feature(sellerId, other.listingId(), UUID.randomUUID()).join()
                .status());
        assertEquals(MarketStatus.NOT_OWNER, market.feature(buyerId, other.listingId(), UUID.randomUUID()).join().status());
        assertEquals(price, kit.balance(sellerId));

        Page<ListingRecord> page = market.view().search(new MarketQuery(buyerId, Optional.empty(), "", MarketSort.NEWEST,
                Optional.empty(), false, 0, 10));
        assertEquals(older.listingId(), page.items().getFirst().listingId());
        assertEquals(List.of(older.listingId()),
                market.view().featured(MarketTestKit.START.toEpochMilli()).stream().map(ListingRecord::listingId).toList());
    }

    @Test
    void searchFiltersSortsPagesAndFavorites() throws Exception {
        ShopRecord shop = openShop();
        list(DIAMOND, 1, 3 * PRICE);
        seller.give(STONE, 2);
        market.createListing(seller, STONE, "Smooth Stone", MarketCategory.BUILDING, 2, PRICE).join();

        MarketView view = market.view();
        assertEquals(List.of("Smooth Stone"), names(view.search(query("stone", MarketSort.NAME, false, 0))));
        assertEquals(List.of("Smooth Stone"), names(view.search(query("MINECRAFT:STONE", MarketSort.NAME, false, 0))));
        assertEquals(List.of("Smooth Stone", "Diamond"), names(view.search(query("", MarketSort.PRICE_LOW, false, 0))));
        assertEquals(List.of("Diamond", "Smooth Stone"), names(view.search(query("", MarketSort.PRICE_HIGH, false, 0))));
        assertEquals(List.of(), names(view.search(query("", MarketSort.NAME, true, 0))));
        assertEquals(List.of("Smooth Stone"), names(view.search(new MarketQuery(buyerId,
                Optional.of(MarketCategory.BUILDING), "", MarketSort.NAME, Optional.empty(), false, 0, 10))));

        Page<ListingRecord> clamped = view.search(new MarketQuery(buyerId, Optional.empty(), "", MarketSort.NAME,
                Optional.of(shop.shopId()), false, 7, 1));
        assertEquals(1, clamped.page());
        assertEquals(2, clamped.pageCount());
        assertEquals(List.of("Smooth Stone"), names(clamped));

        assertEquals(MarketStatus.SUCCESS, market.setFavorite(buyerId, shop.shopId(), true).join().status());
        assertEquals(2, market.view().search(query("", MarketSort.NAME, true, 0)).items().size());
        assertEquals(java.util.Set.of(shop.shopId()), market.view().favorites(buyerId));
        market.setFavorite(buyerId, shop.shopId(), false).join();
        assertTrue(market.view().favorites(buyerId).isEmpty());
        assertEquals(MarketStatus.NOT_FOUND, market.setFavorite(buyerId, UUID.randomUUID(), true).join().status());
    }

    private MarketQuery query(String search, MarketSort sort, boolean favorites, int page) {
        return new MarketQuery(buyerId, Optional.empty(), search, sort, Optional.empty(), favorites, page, 10);
    }

    private static List<String> names(Page<ListingRecord> page) {
        return page.items().stream().map(ListingRecord::displayName).toList();
    }

    @Test
    void adminShopSellsFromLimitedAndUnlimitedStockIntoTheSink() throws Exception {
        UUID admin = UUID.randomUUID();
        ShopRecord shop = market.createAdminShop(admin, "Server").join().value().orElseThrow();
        assertEquals(ShopKind.ADMIN, shop.kind());
        ListingRecord unlimited = market.upsertAdminListing(admin, shop.shopId(), Optional.empty(), 0, STONE, "Stone",
                MarketCategory.BUILDING, OptionalLong.empty(), PRICE, OptionalLong.empty(), OptionalLong.empty()).join()
                .value().orElseThrow();
        ListingRecord limited = market.upsertAdminListing(admin, shop.shopId(), Optional.empty(), 0, DIAMOND, "Diamond",
                MarketCategory.MISC, OptionalLong.of(2), PRICE, OptionalLong.empty(), OptionalLong.empty()).join()
                .value().orElseThrow();
        kit.fund(buyerId, 100_000);
        long sink = kit.system(SystemAccounts.SINK);

        assertEquals(0, market.purchase(buyerId, unlimited.listingId(), 1, PRICE, 64, UUID.randomUUID()).join().value()
                .orElseThrow().tax());
        assertEquals(MarketStatus.OUT_OF_STOCK, market.purchase(buyerId, limited.listingId(), 1, PRICE, 3,
                UUID.randomUUID()).join().status());
        assertEquals(MarketStatus.SUCCESS, market.purchase(buyerId, limited.listingId(), 1, PRICE, 2, UUID.randomUUID())
                .join().status());

        assertEquals(sink + 66 * PRICE, kit.system(SystemAccounts.SINK));
        assertEquals(100_000 - 66 * PRICE, kit.balance(buyerId));
        assertEquals(OptionalLong.empty(), market.view().listing(unlimited.listingId()).orElseThrow().stock());
        assertEquals(64, market.view().listing(unlimited.listingId()).orElseThrow().totalSold());
        assertTrue(kit.events.isEmpty());

        ListingRecord soldOut = market.view().listing(limited.listingId()).orElseThrow();
        assertEquals(2, soldOut.revision());
        assertEquals(1, market.view().listing(unlimited.listingId()).orElseThrow().revision());
        MarketResult<ListingRecord> staleRestock = market.upsertAdminListing(admin, shop.shopId(),
                Optional.of(limited.listingId()), 1, DIAMOND, "Diamond", MarketCategory.MISC, OptionalLong.of(2), PRICE,
                OptionalLong.empty(), OptionalLong.empty()).join();
        assertEquals(MarketStatus.STALE_TERMS, staleRestock.status());
        assertEquals(Optional.of(soldOut), staleRestock.value());
        ListingRecord restocked = market.upsertAdminListing(admin, shop.shopId(), Optional.of(limited.listingId()), 2,
                DIAMOND, "Shiny Diamond", MarketCategory.MISC, OptionalLong.of(9), PRICE, OptionalLong.empty(),
                OptionalLong.empty()).join().value().orElseThrow();
        assertEquals(3, restocked.revision());
        assertEquals(OptionalLong.of(9), restocked.stock());
        assertEquals(restocked, market.upsertAdminListing(admin, shop.shopId(), Optional.of(limited.listingId()), 3,
                DIAMOND, "Shiny Diamond", MarketCategory.MISC, OptionalLong.of(9), PRICE, OptionalLong.empty(),
                OptionalLong.empty()).join().value().orElseThrow());
        assertEquals(MarketStatus.STALE_TERMS, market.upsertAdminListing(admin, shop.shopId(),
                Optional.of(limited.listingId()), 2, DIAMOND, "x", MarketCategory.MISC, OptionalLong.empty(), PRICE,
                OptionalLong.empty(), OptionalLong.empty()).join().status());
        openShop();
        assertEquals(MarketStatus.INVALID, market.upsertAdminListing(admin, market.view().shopOf(sellerId).orElseThrow()
                .shopId(), Optional.empty(), 0, DIAMOND, "x", MarketCategory.MISC, OptionalLong.empty(), PRICE,
                OptionalLong.empty(), OptionalLong.empty()).join().status());
        assertEquals(MarketStatus.SUCCESS, market.removeListing(admin, unlimited.listingId(), 1).join().status());
    }

    @Test
    void buybackPaysFromTheMintAndHonoursTheBudget() throws Exception {
        UUID admin = UUID.randomUUID();
        ShopRecord shop = market.createAdminShop(admin, "Server").join().value().orElseThrow();
        ListingRecord limited = market.upsertAdminListing(admin, shop.shopId(), Optional.empty(), 0, DIAMOND, "Diamond",
                MarketCategory.MISC, OptionalLong.of(0), 2 * PRICE, OptionalLong.of(PRICE), OptionalLong.of(3 * PRICE))
                .join().value().orElseThrow();
        ListingRecord consumed = market.upsertAdminListing(admin, shop.shopId(), Optional.empty(), 0, STONE, "Stone",
                MarketCategory.BUILDING, OptionalLong.empty(), PRICE, OptionalLong.of(10), OptionalLong.empty())
                .join().value().orElseThrow();
        seller.give(DIAMOND, 10);
        seller.give(STONE, 64);
        long mint = kit.system(SystemAccounts.MINT);

        Buyback sold = market.sellToBuyback(seller, limited.listingId(), 1, PRICE, 2).join().value().orElseThrow();
        assertEquals(2 * PRICE, sold.totalPaid());
        assertEquals(MarketStatus.STALE_TERMS, market.sellToBuyback(seller, limited.listingId(), 1, PRICE, 1).join()
                .status());
        assertEquals(MarketStatus.BUDGET_EXHAUSTED, market.sellToBuyback(seller, limited.listingId(), 2, PRICE, 2).join()
                .status());
        assertEquals(MarketStatus.STALE_TERMS, market.sellToBuyback(seller, limited.listingId(), 2, PRICE + 1, 1).join()
                .status());
        ListingRecord after = market.view().listing(limited.listingId()).orElseThrow();
        assertEquals(OptionalLong.of(2), after.stock());
        assertEquals(OptionalLong.of(PRICE), after.buybackBudget());
        assertEquals(2, after.revision());
        assertEquals(MarketStatus.STALE_TERMS, market.upsertAdminListing(admin, shop.shopId(),
                Optional.of(limited.listingId()), 1, DIAMOND, "Diamond", MarketCategory.MISC, OptionalLong.of(0),
                2 * PRICE, OptionalLong.of(PRICE), OptionalLong.of(3 * PRICE)).join().status());
        assertEquals(OptionalLong.of(PRICE), market.view().listing(limited.listingId()).orElseThrow().buybackBudget());

        assertEquals(MarketStatus.SUCCESS, market.sellToBuyback(seller, consumed.listingId(), 1, 10, 64).join().status());
        assertEquals(1, market.view().listing(consumed.listingId()).orElseThrow().revision());
        assertEquals(2 * PRICE + 640, kit.balance(sellerId));
        assertEquals(mint - 2 * PRICE - 640, kit.system(SystemAccounts.MINT));
        assertEquals(8, seller.count(DIAMOND));
        assertEquals(0, seller.count(STONE));
        assertEquals(0, kit.unitsInStorage(STONE));
        assertEquals(2, kit.unitsInStorage(DIAMOND));
        openShop();
        assertEquals(MarketStatus.INVALID, market.sellToBuyback(seller, list(DIAMOND, 1, PRICE).listingId(), 1, PRICE, 1)
                .join().status());
    }

    @Test
    void adminBuybackCannotExceedTheSalePrice() throws Exception {
        UUID admin = UUID.randomUUID();
        ShopRecord shop = market.createAdminShop(admin, "Server").join().value().orElseThrow();
        assertEquals(MarketStatus.INVALID, market.upsertAdminListing(admin, shop.shopId(), Optional.empty(), 0, DIAMOND,
                "Diamond", MarketCategory.MISC, OptionalLong.empty(), PRICE, OptionalLong.of(PRICE + 1),
                OptionalLong.empty()).join().status());
        ListingRecord listing = market.upsertAdminListing(admin, shop.shopId(), Optional.empty(), 0, DIAMOND, "Diamond",
                MarketCategory.MISC, OptionalLong.empty(), PRICE, OptionalLong.of(PRICE), OptionalLong.empty())
                .join().value().orElseThrow();
        assertEquals(MarketStatus.INVALID, market.upsertAdminListing(admin, shop.shopId(), Optional.of(listing.listingId()),
                1, DIAMOND, "Diamond", MarketCategory.MISC, OptionalLong.empty(), PRICE, OptionalLong.of(PRICE + 1),
                OptionalLong.empty()).join().status());
        assertEquals(1, market.view().listing(listing.listingId()).orElseThrow().revision());

        seller.give(DIAMOND, 1);
        MarketResult<Buyback> sold = market.sellToBuyback(seller, listing.listingId(), 1, PRICE, 1).join();
        assertEquals(MarketStatus.SUCCESS, sold.status());
        assertEquals(PRICE, sold.value().orElseThrow().totalPaid());

        kit.db.writeBlocking("test.legacyBuyback", tx -> {
            try (PreparedStatement update = tx.connection().prepareStatement(
                    "UPDATE listings SET buyback_unit_price = ?, revision = revision + 1 WHERE listing_id = ?")) {
                update.setLong(1, PRICE + 1);
                update.setString(2, listing.listingId().toString());
                return update.executeUpdate();
            }
        });
        market.start();
        seller.give(DIAMOND, 1);
        assertEquals(MarketStatus.INVALID, market.sellToBuyback(seller, listing.listingId(), 2, PRICE + 1, 1).join()
                .status());
        assertEquals(PRICE, kit.balance(sellerId));
    }

    @Test
    void buyOrdersEscrowFillAndRefundConservingMoneyAndItems() throws Exception {
        kit.fund(buyerId, 20_000);
        long escrow = kit.system(SystemAccounts.ESCROW);
        BuyOrderRecord order = market.placeBuyOrder(buyerId, DIAMOND, "Diamond", MarketCategory.MISC, 10, PRICE).join()
                .value().orElseThrow();
        assertEquals(10_000, kit.balance(buyerId));
        assertEquals(escrow + 10_000, kit.system(SystemAccounts.ESCROW));
        seller.give(DIAMOND, 10);

        assertEquals(MarketStatus.STALE_TERMS, market.fillBuyOrder(seller, order.orderId(), 1, PRICE + 1, 1).join().status());
        assertEquals(MarketStatus.OUT_OF_STOCK, market.fillBuyOrder(seller, order.orderId(), 1, PRICE, 11).join().status());
        BuyOrderRecord partial = market.fillBuyOrder(seller, order.orderId(), 1, PRICE, 4).join().value().orElseThrow();
        assertEquals(4, partial.quantityFilled());
        assertEquals(6_000, partial.escrowRemaining());
        assertEquals(1, partial.revision());
        assertEquals(3_800, kit.balance(sellerId));
        assertEquals(4, kit.inbox(buyerId, "BUY_ORDER_FILL"));
        assertEquals(List.of(new MarketEvent.BuyOrderFilled(buyerId, order.orderId(), order.item(), "Diamond", 4, 4, 10)), kit.events);

        assertEquals(MarketStatus.NOT_OWNER, market.cancelBuyOrder(sellerId, order.orderId()).join().status());
        BuyOrderRecord cancelled = market.cancelBuyOrder(buyerId, order.orderId()).join().value().orElseThrow();
        assertEquals(BuyOrderState.CANCELLED, cancelled.state());
        assertEquals(0, cancelled.escrowRemaining());
        assertEquals(16_000, kit.balance(buyerId));
        assertEquals(escrow, kit.system(SystemAccounts.ESCROW));
        assertTrue(market.view().openBuyOrders().isEmpty());
        assertEquals(MarketStatus.NOT_FOUND, market.fillBuyOrder(seller, order.orderId(), 1, PRICE, 1).join().status());
        assertEquals(6, seller.count(DIAMOND));
    }

    @Test
    void fullyFilledOrderClosesAndSelfFillIsRefused() throws Exception {
        kit.fund(buyerId, 5_000);
        BuyOrderRecord order = market.placeBuyOrder(buyerId, DIAMOND, "Diamond", MarketCategory.MISC, 2, PRICE).join()
                .value().orElseThrow();
        FakeSeller self = new FakeSeller(buyerId);
        self.give(DIAMOND, 2);
        assertEquals(MarketStatus.INVALID, market.fillBuyOrder(self, order.orderId(), 1, PRICE, 2).join().status());
        seller.give(DIAMOND, 2);
        BuyOrderRecord filled = market.fillBuyOrder(seller, order.orderId(), 1, PRICE, 2).join().value().orElseThrow();
        assertEquals(BuyOrderState.FILLED, filled.state());
        assertEquals(0, filled.escrowRemaining());
        assertEquals(2, filled.revision());
        assertFalse(market.view().openBuyOrders().contains(filled));
        assertEquals(MarketStatus.STALE_TERMS, market.cancelBuyOrder(buyerId, order.orderId()).join().status());
    }

    @Test
    void fillRacingACancelReturnsItemsAndKeepsEscrowBalanced() throws Exception {
        kit.fund(buyerId, 5_000);
        BuyOrderRecord order = market.placeBuyOrder(buyerId, DIAMOND, "Diamond", MarketCategory.MISC, 3, PRICE).join()
                .value().orElseThrow();
        seller.give(DIAMOND, 3);
        long escrow = kit.system(SystemAccounts.ESCROW);
        AtomicReference<CompletableFuture<MarketResult<BuyOrderRecord>>> cancel = new AtomicReference<>();
        seller.duringTake = () -> cancel.set(market.cancelBuyOrder(buyerId, order.orderId()));

        MarketResult<BuyOrderRecord> fill = market.fillBuyOrder(seller, order.orderId(), 1, PRICE, 3).join();

        assertEquals(MarketStatus.SUCCESS, cancel.get().join().status());
        assertEquals(MarketStatus.STALE_TERMS, fill.status());
        assertEquals(BuyOrderState.CANCELLED, fill.value().orElseThrow().state());
        assertEquals(5_000, kit.balance(buyerId));
        assertEquals(0, kit.balance(sellerId));
        assertEquals(escrow - 3 * PRICE, kit.system(SystemAccounts.ESCROW));
        assertEquals(3, kit.inbox(sellerId, "HANDOFF_RETURN"));
        assertEquals(0, kit.inbox(buyerId, "BUY_ORDER_FILL"));
        assertTrue(kit.events.isEmpty());
    }

    @Test
    void cancelRefundsEscrowEvenWhenTheBuyerIsAtTheBalanceCap() throws Exception {
        kit.fund(buyerId, 20_000);
        long escrow = kit.system(SystemAccounts.ESCROW);
        BuyOrderRecord order = market.placeBuyOrder(buyerId, DIAMOND, "Diamond", MarketCategory.MISC, 10, PRICE).join()
                .value().orElseThrow();
        kit.maxBalance(15_000);

        MarketResult<BuyOrderRecord> cancelled = market.cancelBuyOrder(buyerId, order.orderId()).join();

        assertEquals(MarketStatus.SUCCESS, cancelled.status());
        assertEquals(BuyOrderState.CANCELLED, cancelled.value().orElseThrow().state());
        assertEquals(20_000, kit.balance(buyerId));
        assertEquals(escrow, kit.system(SystemAccounts.ESCROW));
        assertTrue(market.view().openBuyOrders().isEmpty());
    }

    @Test
    void buyOrderLimitsAndDisabledSwitch() {
        kit.fund(buyerId, 100_000);
        kit.market(m -> MarketTestKit.with(m, 9, 18, 7, 1, true));
        assertEquals(MarketStatus.SUCCESS, market.placeBuyOrder(buyerId, DIAMOND, "Diamond", MarketCategory.MISC, 1, PRICE)
                .join().status());
        assertEquals(MarketStatus.LIMIT_EXCEEDED, market.placeBuyOrder(buyerId, STONE, "Stone", MarketCategory.MISC, 1,
                PRICE).join().status());
        assertEquals(MarketStatus.INSUFFICIENT_FUNDS, market.placeBuyOrder(sellerId, STONE, "Stone", MarketCategory.MISC, 1,
                PRICE).join().status());
        kit.market(m -> MarketTestKit.with(m, 9, 18, 7, 1, false));
        assertEquals(MarketStatus.DISABLED, market.placeBuyOrder(sellerId, STONE, "Stone", MarketCategory.MISC, 1, PRICE)
                .join().status());
        assertEquals(99_000, kit.balance(buyerId));
    }

    @Test
    void restartReloadsTheSameCommittedView() throws Exception {
        ShopRecord shop = openShop();
        ListingRecord listing = list(DIAMOND, 3, PRICE);
        kit.fund(buyerId, 10_000);
        BuyOrderRecord order = market.placeBuyOrder(buyerId, STONE, "Stone", MarketCategory.MISC, 2, PRICE).join().value()
                .orElseThrow();
        market.setFavorite(buyerId, shop.shopId(), true).join();
        MarketView before = market.view();

        MarketService reloaded = new MarketService(kit.db, kit.economy, kit.handoffs, kit.config::get, kit.clock, e -> {});
        assertTrue(reloaded.view().shops().isEmpty());
        reloaded.start();

        MarketView after = reloaded.view();
        assertEquals(before.shops(), after.shops());
        assertEquals(Optional.of(listing), after.listing(listing.listingId()));
        assertEquals(List.of(order), after.openBuyOrders());
        assertEquals(before.favorites(buyerId), after.favorites(buyerId));
    }

    @Test
    void sizeOneBundleGivesTheSameResultAsAPerItemPurchase() throws Exception {
        openShop();
        ListingRecord old = list(DIAMOND, 10, PRICE);
        ListingRecord single = listBundle(DIAMOND, 10, PRICE, 1);
        kit.fund(buyerId, 100_000);
        assertEquals(1, old.bundleSize());
        assertEquals(OptionalLong.of(10), old.purchasesLeft());

        Purchase before = market.purchase(buyerId, old.listingId(), 1, PRICE, 4, UUID.randomUUID()).join().value()
                .orElseThrow();
        Purchase after = buy(buyerId, single, 4, UUID.randomUUID()).join().value().orElseThrow();

        assertEquals(List.of(4L, 4_000L, 200L), List.of(before.quantity(), before.totalPrice(), before.tax()));
        assertEquals(List.of(4L, 4_000L, 200L), List.of(after.quantity(), after.totalPrice(), after.tax()));
        assertEquals(current(old).stock(), current(single).stock());
        assertEquals(current(old).totalSold(), current(single).totalSold());
        assertEquals(current(old).revision(), current(single).revision());
        assertEquals(List.of(new MarketEvent.Sale(sellerId, buyerId, old.listingId(), "Diamond", 4, 3_800),
                new MarketEvent.Sale(sellerId, buyerId, single.listingId(), "Diamond", 4, 3_800)), kit.events);
        assertEquals(92_000, kit.balance(buyerId));
    }

    @Test
    void bundlePurchaseMultipliesTheBundlePriceAndFloorsTaxOnceOnTheTotal() throws Exception {
        openShop();
        ListingRecord listing = listBundle(DIAMOND, 60, 1_019, 16);
        kit.fund(buyerId, 10_000);
        long sink = kit.system(SystemAccounts.SINK);

        Purchase purchase = buy(buyerId, listing, 3, UUID.randomUUID()).join().value().orElseThrow();

        assertEquals(48, purchase.quantity());
        assertEquals(3_057, purchase.totalPrice());
        assertEquals(152, purchase.tax());
        assertEquals(10_000 - 3_057, kit.balance(buyerId));
        assertEquals(2_905, kit.balance(sellerId));
        assertEquals(sink + 152, kit.system(SystemAccounts.SINK));
        ListingRecord after = current(listing);
        assertEquals(OptionalLong.of(12), after.stock());
        assertEquals(48, after.totalSold());
        assertEquals(1, after.revision());
        assertEquals(48, kit.inbox(buyerId, "MARKET_PURCHASE"));
        assertEquals(List.of(new MarketEvent.Sale(sellerId, buyerId, listing.listingId(), "Diamond", 48, 2_905)), kit.events);
        assertEquals(60, kit.unitsInStorage(DIAMOND));
    }

    @Test
    void bundleCheaperThanOneMinorUnitPerItemIsNeverRoundedToFree() throws Exception {
        openShop();
        ListingRecord listing = listBundle(DIAMOND, 128, 19, 64);
        kit.fund(buyerId, 40);

        Purchase purchase = buy(buyerId, listing, 1, UUID.randomUUID()).join().value().orElseThrow();
        assertEquals(List.of(64L, 19L, 0L), List.of(purchase.quantity(), purchase.totalPrice(), purchase.tax()));
        assertEquals(21, kit.balance(buyerId));
        assertEquals(19, kit.balance(sellerId));

        assertEquals(MarketStatus.SUCCESS, buyStatus(listing, 1));
        assertEquals(2, kit.balance(buyerId));
        assertEquals(38, kit.balance(sellerId));
    }

    @Test
    void stockSmallerThanABundleIsSoldOutUntilRestockedAndStaysWithTheSeller() throws Exception {
        openShop();
        ListingRecord listing = listBundle(DIAMOND, 20, PRICE, 16);
        kit.fund(buyerId, 100_000);
        assertEquals(OptionalLong.of(1), listing.purchasesLeft());
        assertFalse(listing.soldOut());

        assertEquals(MarketStatus.OUT_OF_STOCK, buyStatus(listing, 2));
        assertEquals(MarketStatus.SUCCESS, buyStatus(listing, 1));
        ListingRecord rest = current(listing);
        assertEquals(OptionalLong.of(4), rest.stock());
        assertEquals(OptionalLong.of(0), rest.purchasesLeft());
        assertTrue(rest.soldOut());
        assertEquals(MarketStatus.OUT_OF_STOCK, buyStatus(rest, 1));
        assertEquals(100_000 - PRICE, kit.balance(buyerId));
        assertEquals(16, kit.inbox(buyerId, "MARKET_PURCHASE"));

        seller.give(DIAMOND, 13);
        assertEquals(MarketStatus.SUCCESS, market.restock(seller, listing.listingId(), 13).join().status());
        assertEquals(OptionalLong.of(1), current(listing).purchasesLeft());
        assertEquals(MarketStatus.SUCCESS, buyStatus(listing, 1));
        assertEquals(OptionalLong.of(1), current(listing).stock());
        assertEquals(MarketStatus.SUCCESS, market.removeListing(sellerId, listing.listingId(), 1).join().status());
        assertEquals(1, kit.inbox(sellerId, "LISTING_REMOVED"));
        assertEquals(33, kit.unitsInStorage(DIAMOND));
    }

    @Test
    void createRefusesImpossibleBundleSizesAndLeavesTheItemsWithTheSeller() throws Exception {
        openShop();
        limits(1_000_000, 64);
        seller.give(DIAMOND, 64);
        Map<Long, MarketStatus> refused = Map.of(Long.MIN_VALUE, MarketStatus.INVALID, -1L, MarketStatus.INVALID,
                0L, MarketStatus.INVALID, 17L, MarketStatus.INVALID, 65L, MarketStatus.LIMIT_EXCEEDED,
                Long.MAX_VALUE, MarketStatus.LIMIT_EXCEEDED);
        refused.forEach((size, status) -> assertEquals(status, market.createListing(seller, DIAMOND, "Diamond",
                MarketCategory.MISC, 16, PRICE, size).join().status(), "bundle size " + size));
        assertEquals(64, seller.count(DIAMOND));
        assertEquals(0, kit.count("SELECT COUNT(*) FROM listings"));
        assertEquals(MarketStatus.SUCCESS, market.createListing(seller, DIAMOND, "Diamond", MarketCategory.MISC, 16, PRICE,
                16).join().status());
    }

    @Test
    void itemCountOverflowIsRefusedEvenWhenItWrapsToASmallAmount() throws Exception {
        limits(Long.MAX_VALUE, Long.MAX_VALUE);
        openShop();
        ListingRecord listing = listBundle(DIAMOND, 5, 1, 3);
        kit.fund(buyerId, 100_000);
        assertEquals(2, 3 * WRAPS_TO_TWO);

        assertEquals(MarketStatus.LIMIT_EXCEEDED, buyStatus(listing, WRAPS_TO_TWO));
        assertEquals(MarketStatus.LIMIT_EXCEEDED, buyStatus(listing, Long.MAX_VALUE));
        assertEquals(MarketStatus.INVALID, buyStatus(listing, 0));
        assertEquals(MarketStatus.INVALID, buyStatus(listing, -1));

        assertNothingSold(listing, 5);
    }

    @Test
    void priceOverflowIsRefusedEvenWhenItWrapsToASmallAmount() throws Exception {
        limits(Long.MAX_VALUE, 100_000);
        openShop();
        ListingRecord listing = listBundle(DIAMOND, 64, WRAPS_TO_TWO, 16);
        kit.fund(buyerId, 100_000);

        assertEquals(2, 3 * listing.price());
        assertEquals(MarketStatus.LIMIT_EXCEEDED, buyStatus(listing, 3));
        assertEquals(MarketStatus.LIMIT_EXCEEDED, buyStatus(listing, 4));

        assertNothingSold(listing, 64);
    }

    private void assertNothingSold(ListingRecord listing, long stock) throws Exception {
        assertEquals(100_000, kit.balance(buyerId));
        assertEquals(0, kit.balance(sellerId));
        assertEquals(listing, current(listing));
        assertEquals(OptionalLong.of(stock), current(listing).stock());
        assertEquals(0, kit.inbox(buyerId, "MARKET_PURCHASE"));
        assertEquals(0, noticeRows());
        assertTrue(kit.events.isEmpty());
    }

    @Test
    void lastBundleGoesToExactlyOneOfManyBuyers() throws Exception {
        openShop();
        ListingRecord listing = listBundle(DIAMOND, 31, PRICE, 16);
        List<UUID> buyers = new ArrayList<>();
        List<Supplier<CompletableFuture<MarketStatus>>> calls = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            UUID buyer = UUID.randomUUID();
            kit.fund(buyer, 10_000);
            buyers.add(buyer);
            calls.add(() -> buy(buyer, listing, 1, UUID.randomUUID()).thenApply(MarketResult::status));
        }

        List<MarketStatus> results = race(calls);

        assertEquals(1, results.stream().filter(MarketStatus.SUCCESS::equals).count());
        assertEquals(11, results.stream().filter(MarketStatus.OUT_OF_STOCK::equals).count());
        for (int i = 0; i < buyers.size(); i++) {
            boolean won = results.get(i) == MarketStatus.SUCCESS;
            assertEquals(won ? 10_000 - PRICE : 10_000, kit.balance(buyers.get(i)));
            assertEquals(won ? 16 : 0, kit.inbox(buyers.get(i), "MARKET_PURCHASE"));
        }
        assertEquals(OptionalLong.of(15), current(listing).stock());
        assertEquals(PRICE - 50, kit.balance(sellerId));
        assertEquals(1, noticeRows());
        assertEquals(31, kit.unitsInStorage(DIAMOND));
    }

    @Test
    void changedTermsRaiseTheRevisionAndRefuseEveryStaleMenu() throws Exception {
        openShop();
        ListingRecord seen = list(DIAMOND, 64, PRICE);
        kit.fund(buyerId, 100_000);
        UUID id = seen.listingId();

        ListingRecord bundled = market.changeTerms(sellerId, id, 1, PRICE, 16).join().value().orElseThrow();
        assertEquals(List.of(2L, PRICE, 16L), List.of(bundled.revision(), bundled.price(), bundled.bundleSize()));
        assertEquals(bundled, current(seen));
        assertEquals(MarketStatus.STALE_TERMS, buyStatus(seen, 1));
        assertEquals(MarketStatus.STALE_TERMS, market.purchase(buyerId, id, 2, PRICE, 1, 1, UUID.randomUUID()).join()
                .status());
        assertEquals(MarketStatus.STALE_TERMS, market.purchase(buyerId, id, 2, PRICE - 1, 16, 1, UUID.randomUUID()).join()
                .status());
        assertEquals(MarketStatus.STALE_TERMS, market.purchase(buyerId, id, 1, PRICE, 16, 1, UUID.randomUUID()).join()
                .status());
        assertEquals(MarketStatus.STALE_TERMS, market.purchase(buyerId, id, 2, PRICE, 1, UUID.randomUUID()).join()
                .status());

        assertEquals(MarketStatus.STALE_TERMS, market.changeTerms(sellerId, id, 1, PRICE, 8).join().status());
        assertEquals(MarketStatus.NOT_OWNER, market.changeTerms(buyerId, id, 2, PRICE, 8).join().status());
        assertEquals(MarketStatus.INVALID, market.changeTerms(sellerId, id, 2, PRICE, 0).join().status());
        assertEquals(MarketStatus.INVALID, market.changeTerms(sellerId, id, 2, 0, 8).join().status());
        assertEquals(MarketStatus.LIMIT_EXCEEDED, market.changeTerms(sellerId, id, 2, PRICE,
                kit.config.get().market().maxListingStock() + 1).join().status());
        assertEquals(bundled, market.changeTerms(sellerId, id, 2, PRICE, 16).join().value().orElseThrow());
        assertEquals(bundled, current(seen));

        assertEquals(100_000, kit.balance(buyerId));
        assertEquals(0, noticeRows());
        assertEquals(MarketStatus.SUCCESS, buyStatus(bundled, 2));
        assertEquals(32, kit.inbox(buyerId, "MARKET_PURCHASE"));
        assertEquals(100_000 - 2 * PRICE, kit.balance(buyerId));
    }

    @Test
    void perItemPriceChangeCannotRepriceABundle() throws Exception {
        openShop();
        ListingRecord bundled = listBundle(DIAMOND, 64, PRICE, 16);

        assertEquals(MarketStatus.STALE_TERMS, market.changePrice(sellerId, bundled.listingId(), 1, 20).join().status());

        assertEquals(bundled, current(bundled));
    }

    @Test
    void editQueuedBeforeOrAfterAPurchaseSettlesOnOneSetOfTerms() throws Exception {
        openShop();
        ListingRecord listing = listBundle(DIAMOND, 64, PRICE, 16);
        kit.fund(buyerId, 100_000);

        CompletableFuture<MarketResult<Purchase>> first = buy(buyerId, listing, 1, UUID.randomUUID());
        CompletableFuture<MarketResult<ListingRecord>> edit = market.changeTerms(sellerId, listing.listingId(), 1, 700, 8);
        CompletableFuture<MarketResult<Purchase>> late = buy(buyerId, listing, 1, UUID.randomUUID());

        assertEquals(16, first.join().value().orElseThrow().quantity());
        assertEquals(MarketStatus.SUCCESS, edit.join().status());
        assertEquals(MarketStatus.STALE_TERMS, late.join().status());
        assertEquals(100_000 - PRICE, kit.balance(buyerId));
        assertEquals(OptionalLong.of(48), current(listing).stock());
        assertEquals(8, buy(buyerId, current(listing), 1, UUID.randomUUID()).join().value().orElseThrow().quantity());
        assertEquals(100_000 - PRICE - 700, kit.balance(buyerId));
    }

    @Test
    void editRacingPurchasesNeverMixesOldAndNewTerms() throws Exception {
        openShop();
        ListingRecord listing = listBundle(DIAMOND, 10_000, 1_000, 16);
        kit.fund(buyerId, 1_000_000);
        long spent = 0;
        long received = 0;
        for (int round = 0; round < 25; round++) {
            ListingRecord seen = current(listing);
            long newPrice = seen.price() == 1_000 ? 700 : 1_000;
            long newSize = seen.bundleSize() == 16 ? 5 : 16;
            List<MarketStatus> results = race(List.of(
                    () -> buy(buyerId, seen, 1, UUID.randomUUID()).thenApply(MarketResult::status),
                    () -> market.changeTerms(sellerId, seen.listingId(), seen.revision(), newPrice, newSize)
                            .thenApply(MarketResult::status),
                    () -> buy(buyerId, seen, 2, UUID.randomUUID()).thenApply(MarketResult::status)));

            assertEquals(MarketStatus.SUCCESS, results.get(1));
            for (int purchases = 1; purchases <= 2; purchases++) {
                MarketStatus status = results.get(purchases == 1 ? 0 : 2);
                if (status == MarketStatus.SUCCESS) {
                    spent += purchases * seen.price();
                    received += purchases * seen.bundleSize();
                } else {
                    assertEquals(MarketStatus.STALE_TERMS, status);
                }
            }
            assertEquals(1_000_000 - spent, kit.balance(buyerId));
            assertEquals(received, kit.inbox(buyerId, "MARKET_PURCHASE"));
            assertEquals(OptionalLong.of(10_000 - received), current(listing).stock());
            assertEquals(seen.revision() + 1, current(listing).revision());
        }
    }

    @Test
    void replayedBundlePurchaseHasNoSecondEffectEvenAfterTheTermsChanged() throws Exception {
        openShop();
        ListingRecord listing = listBundle(DIAMOND, 64, PRICE, 16);
        kit.fund(buyerId, 100_000);
        UUID requestId = UUID.randomUUID();
        Purchase first = buy(buyerId, listing, 2, requestId).join().value().orElseThrow();
        assertFalse(first.ledger().replayed());
        assertEquals(MarketStatus.SUCCESS, market.changeTerms(sellerId, listing.listingId(), 1, 3 * PRICE, 4).join()
                .status());

        Purchase again = buy(buyerId, listing, 2, requestId).join().value().orElseThrow();
        assertTrue(again.ledger().replayed());
        assertEquals(first.ledger().transactionId(), again.ledger().transactionId());
        assertEquals(List.of(32L, 2 * PRICE, 100L), List.of(again.quantity(), again.totalPrice(), again.tax()));
        assertEquals(List.of(), again.inboxIds());
        assertEquals(MarketStatus.INVALID, buy(buyerId, listing, 1, requestId).join().status());

        assertEquals(100_000 - 2 * PRICE, kit.balance(buyerId));
        assertEquals(2 * PRICE - 100, kit.balance(sellerId));
        assertEquals(32, kit.inbox(buyerId, "MARKET_PURCHASE"));
        assertEquals(OptionalLong.of(32), current(listing).stock());
        assertEquals(1, kit.events.size());
        assertEquals(32, kit.count("SELECT SUM(items) FROM sale_notices"));
        assertEquals(2 * PRICE - 100, kit.count("SELECT SUM(income) FROM sale_notices"));
    }

    @Test
    void sameRequestSentTwiceAtOnceBuysOneBundle() throws Exception {
        openShop();
        ListingRecord listing = listBundle(DIAMOND, 64, PRICE, 16);
        kit.fund(buyerId, 100_000);
        UUID requestId = UUID.randomUUID();

        List<Purchase> results = race(List.of(
                () -> buy(buyerId, listing, 1, requestId).thenApply(r -> r.value().orElseThrow()),
                () -> buy(buyerId, listing, 1, requestId).thenApply(r -> r.value().orElseThrow())));

        assertEquals(1, results.stream().filter(purchase -> purchase.ledger().replayed()).count());
        assertEquals(100_000 - PRICE, kit.balance(buyerId));
        assertEquals(16, kit.inbox(buyerId, "MARKET_PURCHASE"));
        assertEquals(1, kit.count("SELECT SUM(sales) FROM sale_notices"));
    }

    @Test
    void adminBundlesSellFromLimitedAndUnlimitedStockWithoutTaxOrNotice() throws Exception {
        ShopRecord shop = market.createAdminShop(adminId, "Server").join().value().orElseThrow();
        ListingRecord unlimited = adminBundle(shop.shopId(), OptionalLong.empty(), 1_019, 16, OptionalLong.empty());
        ListingRecord limited = adminBundle(shop.shopId(), OptionalLong.of(20), 1_019, 16, OptionalLong.empty());
        kit.fund(buyerId, 100_000);
        long sink = kit.system(SystemAccounts.SINK);
        assertEquals(OptionalLong.empty(), unlimited.purchasesLeft());
        assertFalse(unlimited.soldOut());

        Purchase purchase = buy(buyerId, unlimited, 3, UUID.randomUUID()).join().value().orElseThrow();
        assertEquals(List.of(48L, 3_057L, 0L), List.of(purchase.quantity(), purchase.totalPrice(), purchase.tax()));
        assertEquals(1, current(unlimited).revision());
        assertEquals(MarketStatus.OUT_OF_STOCK, buyStatus(limited, 2));
        assertEquals(MarketStatus.SUCCESS, buyStatus(limited, 1));
        assertEquals(MarketStatus.STALE_TERMS, buyStatus(limited, 1));
        ListingRecord rest = current(limited);
        assertEquals(2, rest.revision());
        assertEquals(OptionalLong.of(4), rest.stock());
        assertTrue(rest.soldOut());
        assertEquals(MarketStatus.OUT_OF_STOCK, buyStatus(rest, 1));

        assertEquals(MarketStatus.STALE_TERMS, market.upsertAdminListing(adminId, shop.shopId(),
                Optional.of(rest.listingId()), 2, DIAMOND, "Diamond", MarketCategory.MISC, rest.stock(), 64,
                OptionalLong.empty(), OptionalLong.empty()).join().status());
        assertEquals(rest, current(limited));
        ListingRecord resized = market.upsertAdminListing(adminId, shop.shopId(), Optional.of(rest.listingId()), 2, DIAMOND,
                "Diamond", MarketCategory.MISC, rest.stock(), 1_019, 4, OptionalLong.empty(), OptionalLong.empty()).join()
                .value().orElseThrow();
        assertEquals(List.of(3L, 4L), List.of(resized.revision(), resized.bundleSize()));
        assertEquals(MarketStatus.STALE_TERMS, buyStatus(rest, 1));
        assertEquals(MarketStatus.SUCCESS, buyStatus(resized, 1));
        assertEquals(sink + 5 * 1_019, kit.system(SystemAccounts.SINK));
        assertEquals(68, kit.inbox(buyerId, "MARKET_PURCHASE"));
        assertEquals(0, noticeRows());
        assertTrue(kit.events.isEmpty());
    }

    @Test
    void buybackStaysPerItemAndABundleCanNeverBeSoldBackAtAProfit() throws Exception {
        ShopRecord shop = market.createAdminShop(adminId, "Server").join().value().orElseThrow();
        assertEquals(MarketStatus.INVALID, upsertBuyback(shop, Optional.empty(), 0, 16, 63));
        assertEquals(MarketStatus.INVALID, upsertBuyback(shop, Optional.empty(), 0, 16, PRICE));
        assertEquals(0, kit.count("SELECT COUNT(*) FROM listings"));
        ListingRecord listing = adminBundle(shop.shopId(), OptionalLong.empty(), PRICE, 16, OptionalLong.of(62));
        Optional<UUID> id = Optional.of(listing.listingId());
        assertEquals(MarketStatus.INVALID, upsertBuyback(shop, id, 1, 16, 63));
        assertEquals(MarketStatus.INVALID, upsertBuyback(shop, id, 1, 17, 62));
        assertEquals(listing, current(listing));

        kit.fund(sellerId, PRICE);
        assertEquals(16, buy(sellerId, listing, 1, UUID.randomUUID()).join().value().orElseThrow().quantity());
        seller.give(DIAMOND, 16);
        Buyback sold = market.sellToBuyback(seller, listing.listingId(), 1, 62, 5).join().value().orElseThrow();
        assertEquals(List.of(5L, 310L), List.of(sold.quantity(), sold.totalPaid()));
        assertEquals(MarketStatus.SUCCESS, market.sellToBuyback(seller, listing.listingId(), 1, 62, 11).join().status());
        assertEquals(992, kit.balance(sellerId));

        kit.db.writeBlocking("test.unsafeBuyback", tx -> {
            try (PreparedStatement update = tx.connection().prepareStatement(
                    "UPDATE listings SET bundle_size = 17 WHERE listing_id = ?")) {
                update.setString(1, listing.listingId().toString());
                return update.executeUpdate();
            }
        });
        market.start();
        seller.give(DIAMOND, 1);
        assertEquals(MarketStatus.INVALID, market.sellToBuyback(seller, listing.listingId(), 1, 62, 1).join().status());
        assertEquals(1, seller.count(DIAMOND));
        assertEquals(992, kit.balance(sellerId));
    }

    @Test
    void buybackLimitOverflowIsRefusedEvenWhenItWrapsToASmallAmount() throws Exception {
        limits(Long.MAX_VALUE, 100_000);
        ShopRecord shop = market.createAdminShop(adminId, "Server").join().value().orElseThrow();

        assertEquals(MarketStatus.INVALID, upsertBuyback(shop, Optional.empty(), 0, 3, WRAPS_TO_TWO));

        assertEquals(0, kit.count("SELECT COUNT(*) FROM listings"));
    }

    private MarketStatus upsertBuyback(ShopRecord shop, Optional<UUID> listingId, long revision, long bundleSize,
            long buyback) {
        return market.upsertAdminListing(adminId, shop.shopId(), listingId, revision, DIAMOND, "Diamond",
                MarketCategory.MISC, OptionalLong.empty(), PRICE, bundleSize, OptionalLong.of(buyback),
                OptionalLong.empty()).join().status();
    }

    @Test
    void saleNoticesAddUpPerListingAndBuyerAndAreClaimedOnce() throws Exception {
        openShop();
        ListingRecord bundles = listBundle(DIAMOND, 64, 1_019, 16);
        ListingRecord singles = list(STONE, 10, 100);
        UUID other = UUID.randomUUID();
        kit.db.writeBlocking("test.name", tx -> {
            kit.economy.ledger().ensureAccount(tx, buyerId, Optional.of("Alex"));
            return null;
        });
        kit.fund(buyerId, 5_000);
        kit.fund(other, 1_000);

        assertEquals(MarketStatus.SUCCESS, buyStatus(bundles, 2));
        assertEquals(MarketStatus.SUCCESS, buyStatus(bundles, 1));
        assertEquals(MarketStatus.SUCCESS, buyStatus(singles, 3));
        assertEquals(MarketStatus.SUCCESS, buy(other, singles, 1, UUID.randomUUID()).join().status());
        assertEquals(MarketStatus.INSUFFICIENT_FUNDS, buy(other, bundles, 1, UUID.randomUUID()).join().status());
        assertEquals(MarketStatus.OUT_OF_STOCK, buyStatus(bundles, 2));
        assertEquals(MarketStatus.STALE_TERMS, market.purchase(buyerId, bundles.listingId(), 1, 1_019, 8, 1,
                UUID.randomUUID()).join().status());

        assertEquals(List.of(), claim(buyerId));
        List<MarketService.SaleNotice> notices = claim(sellerId);
        assertEquals(List.of(notice(bundles, buyerId, Optional.of("Alex"), 2, 48, 1_937 + 969, 16),
                notice(singles, buyerId, Optional.of("Alex"), 1, 3, 285, 6),
                notice(singles, other, Optional.empty(), 1, 1, 95, 6)), notices);
        assertEquals(kit.balance(sellerId), notices.stream().mapToLong(MarketService.SaleNotice::income).sum());
        assertEquals(List.of(), claim(sellerId));
    }

    @Test
    void saleNoticesAndBundleTermsSurviveARestartAndARemovedListing() throws Exception {
        openShop();
        ListingRecord sold = listBundle(DIAMOND, 32, PRICE, 16);
        ListingRecord kept = listBundle(STONE, 20, 700, 5);
        kit.fund(buyerId, 10_000);
        assertEquals(MarketStatus.SUCCESS, buyStatus(sold, 1));
        assertEquals(MarketStatus.SUCCESS, market.removeListing(sellerId, sold.listingId(), 1).join().status());

        kit.close();
        kit = new MarketTestKit(dir);
        market = kit.market;

        assertEquals(kept, current(kept));
        assertEquals(List.of(notice(sold, buyerId, Optional.empty(), 1, 16, 950, 0)), claim(sellerId));
        assertEquals(0, noticeRows());
    }

    @Test
    void restoredNoticesMergeWithSalesMadeSinceTheClaim() throws Exception {
        openShop();
        ListingRecord listing = listBundle(DIAMOND, 64, PRICE, 16);
        kit.fund(buyerId, 10_000);
        assertEquals(MarketStatus.SUCCESS, buyStatus(listing, 2));
        List<MarketService.SaleNotice> claimed = claim(sellerId);
        assertEquals(MarketStatus.SUCCESS, buyStatus(listing, 1));

        assertEquals(MarketStatus.SUCCESS, market.restoreSaleNotices(sellerId, claimed).join().status());

        assertEquals(List.of(notice(listing, buyerId, Optional.empty(), 2, 48, 2_850, 16)), claim(sellerId));
        assertEquals(MarketStatus.SUCCESS, market.restoreSaleNotices(sellerId, List.of()).join().status());
        assertEquals(List.of(), claim(sellerId));
    }

    @Test
    void claimsRacingSalesReportEverySaleExactlyOnce() throws Exception {
        openShop();
        ListingRecord listing = listBundle(DIAMOND, 1_000, PRICE, 16);
        AtomicLong items = new AtomicLong();
        AtomicLong income = new AtomicLong();
        Supplier<CompletableFuture<MarketStatus>> claim = () -> market.claimSaleNotices(sellerId).thenApply(result -> {
            for (MarketService.SaleNotice notice : result.value().orElseThrow()) {
                items.addAndGet(notice.items());
                income.addAndGet(notice.income());
            }
            return result.status();
        });
        List<Supplier<CompletableFuture<MarketStatus>>> calls = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            UUID buyer = UUID.randomUUID();
            kit.fund(buyer, 10_000);
            calls.add(() -> buy(buyer, listing, 1, UUID.randomUUID()).thenApply(MarketResult::status));
            calls.add(claim);
        }

        assertEquals(List.of(MarketStatus.SUCCESS), race(calls).stream().distinct().toList());
        assertEquals(MarketStatus.SUCCESS, claim.get().join());

        assertEquals(12 * 16, items.get());
        assertEquals(12 * 950, income.get());
        assertEquals(12 * 950, kit.balance(sellerId));
        assertEquals(0, noticeRows());
    }

    @Test
    void fullNoticeTotalsNeverBlockASale() throws Exception {
        openShop();
        ListingRecord listing = listBundle(DIAMOND, 32, PRICE, 16);
        kit.fund(buyerId, 10_000);
        MarketService.SaleNotice full = notice(listing, buyerId, Optional.empty(), Long.MAX_VALUE, Long.MAX_VALUE,
                Long.MAX_VALUE, 16);
        assertEquals(MarketStatus.SUCCESS, market.restoreSaleNotices(sellerId, List.of(full)).join().status());

        assertEquals(MarketStatus.SUCCESS, buyStatus(listing, 1));

        assertEquals(950, kit.balance(sellerId));
        assertEquals(List.of(full), claim(sellerId));
    }

    @Test
    void saleAndNoticeCommitTogetherOrNotAtAll() throws Exception {
        openShop();
        ListingRecord listing = listBundle(DIAMOND, 32, PRICE, 16);
        kit.fund(buyerId, 100_000);
        sql("CREATE TRIGGER refuse_notice BEFORE INSERT ON sale_notices BEGIN SELECT RAISE(ABORT, 'refused'); END");

        assertEquals(MarketStatus.FAILED, buyStatus(listing, 1));
        assertNothingSold(listing, 32);

        sql("DROP TRIGGER refuse_notice");
        assertEquals(MarketStatus.SUCCESS, buyStatus(listing, 1));
        assertEquals(1, noticeRows());
    }

    private void sql(String statement) throws Exception {
        kit.db.writeBlocking("test.sql", tx -> {
            try (PreparedStatement ps = tx.connection().prepareStatement(statement)) {
                return ps.executeUpdate();
            }
        });
    }
}

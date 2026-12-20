package com.simpleeconomy.market;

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
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarketServiceTest {

    private static final ItemKey DIAMOND = new ItemKey("minecraft:diamond", "{count:1,id:\"minecraft:diamond\"}", 3955);
    private static final ItemKey STONE = new ItemKey("minecraft:stone", "{count:1,id:\"minecraft:stone\"}", 3955);
    private static final long PRICE = 1_000;

    @TempDir
    Path dir;

    private MarketTestKit kit;
    private MarketService market;
    private final UUID sellerId = UUID.randomUUID();
    private final UUID buyerId = UUID.randomUUID();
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
        List<CompletableFuture<MarketResult<Purchase>>> futures = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        for (UUID buyer : buyers) {
            CompletableFuture<MarketResult<Purchase>> slot = new CompletableFuture<>();
            futures.add(slot);
            threads.add(Thread.ofPlatform().start(() -> market.purchase(buyer, listing.listingId(), 1, PRICE, 1,
                    UUID.randomUUID()).whenComplete((r, e) -> {
                        if (e != null) {
                            slot.completeExceptionally(e);
                        } else {
                            slot.complete(r);
                        }
                    })));
        }
        for (Thread thread : threads) {
            thread.join();
        }
        long sold = futures.stream().map(CompletableFuture::join).filter(r -> r.status() == MarketStatus.SUCCESS).count();
        long outOfStock = futures.stream().map(CompletableFuture::join)
                .filter(r -> r.status() == MarketStatus.OUT_OF_STOCK).count();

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
        assertEquals(5 * PRICE, current.unitPrice());
        assertEquals(MarketStatus.SUCCESS, market.purchase(buyerId, current.listingId(), current.revision(),
                current.unitPrice(), 1, UUID.randomUUID()).join().status());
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
        assertEquals(List.of(new MarketEvent.BuyOrderFilled(buyerId, order.orderId(), "Diamond", 4)), kit.events);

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
}

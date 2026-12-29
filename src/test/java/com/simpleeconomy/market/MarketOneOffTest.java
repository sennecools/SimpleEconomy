package com.simpleeconomy.market;

import com.simpleeconomy.economy.SystemAccounts;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.ui.InventoryItemCodec;
import com.simpleeconomy.ui.SingleStackItems;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Player listings of one unstackable item: they close with their item and never on anything else. */
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class MarketOneOffTest {

    private static final ItemKey DIAMOND = new ItemKey("minecraft:diamond", "{count:1,id:\"minecraft:diamond\"}", 3955);
    private static final ItemKey UNKNOWN = new ItemKey("othermod:blade", "{count:1,id:\"othermod:blade\"}", 3955);
    private static final ItemKey OLD_SWORD = new ItemKey("minecraft:diamond_sword",
            "{Count:1b,id:\"minecraft:diamond_sword\",tag:{Damage:7}}", 3465);
    private static final long PRICE = 1_000;
    private static final List<String> OTHER_TABLES = List.of("accounts", "ledger_tx", "ledger_entry", "shops", "inbox_items",
            "buy_orders", "sale_notices", "handoff_journal", "favorite_shops");

    private static ItemKey sword;
    private static SingleStackItems singleStack;

    @TempDir
    Path dir;

    private final UUID sellerId = UUID.randomUUID();
    private final UUID buyerId = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID();
    private final FakeSeller seller = new FakeSeller(sellerId);
    // Runs inside the transaction that is about to close a listing, on the writer thread.
    private volatile Runnable beforeClosing = () -> { };
    private MarketTestKit kit;
    private MarketService market;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        singleStack = new SingleStackItems(registries);
        sword = InventoryItemCodec.encode(new ItemStack(Items.DIAMOND_SWORD), registries);
    }

    @BeforeEach
    void openMarket() throws Exception {
        open(dir.resolve("server"), item -> {
            beforeClosing.run();
            return singleStack.test(item);
        });
        kit.account(sellerId);
        kit.fund(buyerId, 100_000);
        assertEquals(MarketStatus.SUCCESS, market.openShop(sellerId, "Blades").join().status());
    }

    @AfterEach
    void closeMarket() throws Exception {
        kit.assertLedgerConsistent();
        kit.close();
    }

    private void open(Path folder, Predicate<ItemKey> classifier) throws Exception {
        kit = new MarketTestKit(folder, classifier);
        kit.market(m -> MarketTestKit.with(m, 20, 18, 7, 5, true));
        market = kit.market;
    }

    private void reopen(Path folder, Predicate<ItemKey> classifier) throws Exception {
        kit.assertLedgerConsistent();
        kit.close();
        open(folder, classifier);
    }

    private ListingRecord list(ItemKey item, long quantity, long bundleSize) {
        seller.give(item, quantity);
        return value(market.createListing(seller, item, "Blade", MarketCategory.COMBAT, quantity, PRICE, bundleSize));
    }

    private ListingRecord list(ItemKey item, long quantity) {
        return list(item, quantity, 1);
    }

    private static <T> T value(CompletableFuture<MarketResult<T>> call) {
        MarketResult<T> result = call.join();
        assertEquals(MarketStatus.SUCCESS, result.status());
        return result.value().orElseThrow();
    }

    private CompletableFuture<MarketResult<Purchase>> buy(UUID buyer, ListingRecord seen, UUID requestId) {
        return market.purchase(buyer, seen.listingId(), seen.revision(), seen.price(), seen.bundleSize(), 1, requestId);
    }

    private ListingRecord stored(ListingRecord listing) throws Exception {
        return kit.db.readBlocking("test.listing", c -> MarketRows.listing(c, listing.listingId()).orElseThrow());
    }

    private void assertClosed(ListingRecord listing, long sold) throws Exception {
        ListingRecord closed = stored(listing);
        assertEquals(List.of(ListingState.REMOVED, OptionalLong.of(0), sold, listing.revision() + 1),
                List.of(closed.state(), closed.stock(), closed.totalSold(), closed.revision()));
        assertEquals(Optional.empty(), market.view().listing(listing.listingId()));
    }

    private void assertUntouched(ListingRecord listing) throws Exception {
        assertEquals(listing, stored(listing));
        assertEquals(Optional.of(listing), market.view().listing(listing.listingId()));
        assertEquals(100_000, kit.balance(buyerId));
        assertEquals(0, kit.balance(sellerId));
        assertEquals(0, kit.count("SELECT COUNT(*) FROM inbox_items"));
        assertEquals(0, kit.count("SELECT COUNT(*) FROM sale_notices"));
        assertEquals(List.of(), kit.events);
    }

    private void sql(String statement) throws Exception {
        kit.db.writeBlocking("test.sql", tx -> {
            try (PreparedStatement ps = tx.connection().prepareStatement(statement)) {
                return ps.executeUpdate();
            }
        });
    }

    private List<String> rows(String table) throws Exception {
        return kit.db.readBlocking("test.rows", c -> {
            List<String> rows = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + table); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, String> row = new TreeMap<>();
                    for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                        row.put(rs.getMetaData().getColumnName(i), String.valueOf(rs.getString(i)));
                    }
                    rows.add(row.toString());
                }
            }
            Collections.sort(rows);
            return rows;
        });
    }

    private Map<String, List<String>> otherTables() throws Exception {
        Map<String, List<String>> tables = new TreeMap<>();
        for (String table : OTHER_TABLES) {
            tables.put(table, rows(table));
        }
        return tables;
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
    void startupClosesOnlySoldOutOneOffsInACopiedDatabaseAndOnlyOnce() throws Exception {
        Path before = dir.resolve("before");
        reopen(before, item -> false);
        kit.account(sellerId);
        kit.fund(buyerId, 100_000);
        market.openShop(sellerId, "Blades").join();

        ListingRecord sold = list(sword, 1);
        value(buy(buyerId, sold, UUID.randomUUID()));
        ListingRecord withdrawn = list(sword, 1);
        value(market.withdrawStock(sellerId, withdrawn.listingId(), 1));
        ListingRecord oldFormat = list(OLD_SWORD, 1);
        value(buy(buyerId, oldFormat, UUID.randomUUID()));
        List<ListingRecord> closing = List.of(stored(sold), stored(withdrawn), stored(oldFormat));

        list(sword, 1);
        ListingRecord bulk = list(sword, 2);
        value(buy(buyerId, bulk, UUID.randomUUID()));
        value(buy(buyerId, bulk, UUID.randomUUID()));
        ListingRecord bundle = list(sword, 1);
        value(buy(buyerId, bundle, UUID.randomUUID()));
        value(market.changeTerms(sellerId, bundle.listingId(), 1, PRICE, 2));
        value(buy(buyerId, list(DIAMOND, 1), UUID.randomUUID()));
        value(buy(buyerId, list(UNKNOWN, 1), UUID.randomUUID()));
        ListingRecord imported = list(OLD_SWORD, 1);
        value(buy(buyerId, imported, UUID.randomUUID()));
        sql("UPDATE listings SET total_sold = 5 WHERE listing_id = '" + imported.listingId() + "'");
        UUID adminShop = value(market.createAdminShop(adminId, "Server")).shopId();
        value(buy(buyerId, adminListing(adminShop), UUID.randomUUID()));
        value(market.placeBuyOrder(buyerId, sword, "Blade", MarketCategory.COMBAT, 2, PRICE));
        List<String> listingsBefore = rows("listings");
        Map<String, List<String>> othersBefore = otherTables();
        assertEquals(10, kit.count("SELECT COUNT(*) FROM listings WHERE state = 'ACTIVE'"));
        kit.close();

        Path copy = MarketTestKit.copyDatabase(before, dir.resolve("copy"));
        open(copy, singleStack);

        List<String> expected = new ArrayList<>(listingsBefore);
        for (ListingRecord listing : closing) {
            String row = expected.stream().filter(text -> text.contains("listing_id=" + listing.listingId())).findFirst()
                    .orElseThrow();
            expected.set(expected.indexOf(row), row.replace("state=ACTIVE", "state=REMOVED")
                    .replace("revision=" + listing.revision() + ",", "revision=" + (listing.revision() + 1) + ","));
            assertEquals(Optional.empty(), market.view().listing(listing.listingId()));
        }
        Collections.sort(expected);
        assertEquals(expected, rows("listings"));
        assertEquals(othersBefore, otherTables());

        reopen(copy, singleStack);
        market.start();
        assertEquals(expected, rows("listings"));
        assertEquals(othersBefore, otherTables());
    }

    private ListingRecord adminListing(UUID shopId) {
        return value(market.upsertAdminListing(adminId, shopId, Optional.empty(), 0, sword, "Blade", MarketCategory.COMBAT,
                OptionalLong.of(1), PRICE, OptionalLong.empty(), OptionalLong.empty()));
    }

    @Test
    void oneOfManyRacingBuyersGetsTheItemAndClosesTheListing() throws Exception {
        ListingRecord listing = list(sword, 1);
        assertTrue(market.isOneOff(listing));
        List<UUID> buyers = new ArrayList<>();
        List<Supplier<CompletableFuture<MarketResult<Purchase>>>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            UUID buyer = UUID.randomUUID();
            kit.fund(buyer, 5_000);
            buyers.add(buyer);
            calls.add(() -> buy(buyer, listing, UUID.randomUUID()));
        }

        List<MarketStatus> results = race(calls).stream().map(MarketResult::status).toList();

        assertEquals(1, Collections.frequency(results, MarketStatus.SUCCESS));
        assertEquals(7, Collections.frequency(results, MarketStatus.STALE_TERMS));
        assertClosed(listing, 1);
        assertEquals(8 * 5_000 - PRICE, buyers.stream().mapToLong(kit::balance).sum());
        assertEquals(950, kit.balance(sellerId));
        assertEquals(1, kit.unitsInStorage(sword));
        assertEquals(1, kit.events.size());
    }

    @Test
    void aDoubleClickBuysOnceAlsoWhenTheServerCrashedBeforeItAnswered() throws Exception {
        ListingRecord listing = list(sword, 1);
        UUID request = UUID.randomUUID();
        List<MarketResult<Purchase>> both = race(List.of(() -> buy(buyerId, listing, request),
                () -> buy(buyerId, listing, request)));
        assertEquals(List.of(MarketStatus.SUCCESS, MarketStatus.SUCCESS), both.stream().map(MarketResult::status).toList());
        assertEquals(1, both.stream().filter(result -> result.value().orElseThrow().ledger().replayed()).count());
        assertEquals(MarketStatus.STALE_TERMS, buy(buyerId, listing, UUID.randomUUID()).join().status());

        Path crashed = MarketTestKit.copyDatabase(dir.resolve("server"), dir.resolve("crashed"));
        reopen(crashed, singleStack);
        Purchase again = value(buy(buyerId, listing, request));

        assertTrue(again.ledger().replayed());
        assertEquals(List.of(), again.inboxIds());
        assertClosed(listing, 1);
        assertEquals(99_000, kit.balance(buyerId));
        assertEquals(1, kit.inbox(buyerId, "MARKET_PURCHASE"));
        assertEquals(1, kit.unitsInStorage(sword));
    }

    @Test
    void aFailedCloseUndoesTheWholePurchaseAndWithdrawal() throws Exception {
        ListingRecord listing = list(sword, 1);
        UUID request = UUID.randomUUID();
        sql("CREATE TRIGGER refuse_close BEFORE UPDATE OF state ON listings BEGIN SELECT RAISE(ABORT, 'refused'); END");

        assertEquals(MarketStatus.FAILED, buy(buyerId, listing, request).join().status());
        assertUntouched(listing);
        assertEquals(MarketStatus.FAILED, market.withdrawStock(sellerId, listing.listingId(), 1).join().status());
        assertUntouched(listing);

        sql("DROP TRIGGER refuse_close");
        assertFalse(value(buy(buyerId, listing, request)).ledger().replayed());
        assertClosed(listing, 1);
    }

    @Test
    void aCrashInsideThePurchaseLeavesTheListingForSale() throws Exception {
        ListingRecord listing = list(sword, 1);
        UUID request = UUID.randomUUID();
        List<Exception> failures = new ArrayList<>();
        Path crashed = dir.resolve("crashed");
        beforeClosing = () -> {
            beforeClosing = () -> { };
            try {
                MarketTestKit.copyDatabase(dir.resolve("server"), crashed);
            } catch (Exception e) {
                failures.add(e);
            }
        };
        value(buy(buyerId, listing, request));
        assertEquals(List.of(), failures);
        assertClosed(listing, 1);

        reopen(crashed, singleStack);
        assertUntouched(listing);
        assertFalse(value(buy(buyerId, listing, request)).ledger().replayed());
        assertClosed(listing, 1);
        assertEquals(1, kit.unitsInStorage(sword));
    }

    @Test
    void withdrawingTheItemClosesTheListingAndFreesItsSlot() throws Exception {
        kit.market(m -> MarketTestKit.with(m, 1, 18, 7, 5, true));
        ListingRecord listing = list(sword, 1);

        ListingRecord result = value(market.withdrawStock(sellerId, listing.listingId(), 1));

        assertEquals(ListingState.REMOVED, result.state());
        assertClosed(listing, 0);
        assertEquals(1, kit.inbox(sellerId, "LISTING_WITHDRAW"));
        assertEquals(MarketStatus.STALE_TERMS, market.withdrawStock(sellerId, listing.listingId(), 1).join().status());
        assertEquals(MarketStatus.STALE_TERMS, market.removeListing(sellerId, listing.listingId(), 1).join().status());
        assertEquals(MarketStatus.STALE_TERMS, buy(buyerId, listing, UUID.randomUUID()).join().status());
        assertEquals(1, kit.unitsInStorage(sword));
        list(DIAMOND, 1);
    }

    @Test
    void aWithdrawalRacingAPurchaseGivesTheItemToExactlyOneOfThem() throws Exception {
        for (int round = 1; round <= 10; round++) {
            ListingRecord listing = list(sword, 1);
            List<MarketStatus> results = race(List.<Supplier<CompletableFuture<MarketStatus>>>of(
                    () -> buy(buyerId, listing, UUID.randomUUID()).thenApply(MarketResult::status),
                    () -> market.withdrawStock(sellerId, listing.listingId(), 1).thenApply(MarketResult::status)));
            boolean bought = results.getFirst() == MarketStatus.SUCCESS;
            assertEquals(bought ? List.of(MarketStatus.SUCCESS, MarketStatus.STALE_TERMS)
                    : List.of(MarketStatus.STALE_TERMS, MarketStatus.SUCCESS), results);
            assertClosed(listing, bought ? 1 : 0);
            assertEquals(round, kit.unitsInStorage(sword));
        }
        long sales = kit.inbox(buyerId, "MARKET_PURCHASE");
        assertEquals(10 - sales, kit.inbox(sellerId, "LISTING_WITHDRAW"));
        assertEquals(100_000 - sales * PRICE, kit.balance(buyerId));
        assertEquals(sales * 950, kit.balance(sellerId));
    }

    @Test
    void identicalCopiesStayAnOrdinaryListing() throws Exception {
        ListingRecord bulk = list(sword, 3);
        assertFalse(market.isOneOff(bulk));
        value(buy(buyerId, bulk, UUID.randomUUID()));
        seller.give(sword, 1);
        assertEquals(OptionalLong.of(3), value(market.restock(seller, bulk.listingId(), 1)).stock());
        ListingRecord pairs = value(market.changeTerms(sellerId, bulk.listingId(), 1, PRICE, 3));
        value(buy(buyerId, pairs, UUID.randomUUID()));

        ListingRecord soldOut = stored(bulk);
        assertEquals(List.of(ListingState.ACTIVE, OptionalLong.of(0), 4L),
                List.of(soldOut.state(), soldOut.stock(), soldOut.totalSold()));
        seller.give(sword, 1);
        assertEquals(OptionalLong.of(1), value(market.restock(seller, bulk.listingId(), 1)).stock());
    }

    @Test
    void anEmptyBundleThatBecomesAOneOffClosesAtOnce() throws Exception {
        ListingRecord pair = list(sword, 2, 2);
        ListingRecord empty = value(market.withdrawStock(sellerId, pair.listingId(), 2));
        assertEquals(List.of(ListingState.ACTIVE, 1L), List.of(empty.state(), empty.revision()));

        ListingRecord result = value(market.changeTerms(sellerId, pair.listingId(), 1, PRICE, 1));

        assertEquals(List.of(ListingState.REMOVED, OptionalLong.of(0), 1L, 3L),
                List.of(result.state(), result.stock(), result.bundleSize(), result.revision()));
        assertEquals(result, stored(pair));
        assertEquals(Optional.empty(), market.view().listing(pair.listingId()));
        assertEquals(2, kit.inbox(sellerId, "LISTING_WITHDRAW"));
        assertEquals(2, kit.unitsInStorage(sword));
    }

    @Test
    void aOneOffRefusesRestockAndBundlesButTakesANewPrice() throws Exception {
        ListingRecord listing = list(sword, 1);
        seller.give(sword, 1);

        assertEquals(MarketStatus.INVALID, market.restock(seller, listing.listingId(), 1).join().status());
        assertEquals(1, seller.count(sword));
        assertEquals(MarketStatus.INVALID, market.changeTerms(sellerId, listing.listingId(), 1, PRICE, 2).join().status());
        assertUntouched(listing);
        ListingRecord repriced = value(market.changePrice(sellerId, listing.listingId(), 1, 2 * PRICE));
        assertTrue(market.isOneOff(repriced));
        assertEquals(MarketStatus.STALE_TERMS, buy(buyerId, listing, UUID.randomUUID()).join().status());
        value(buy(buyerId, repriced, UUID.randomUUID()));
        assertClosed(repriced, 1);
    }

    @Test
    void aRestockThatEndsAtAOneOffReturnsTheTakenItem() throws Exception {
        ListingRecord bulk = list(sword, 2);
        seller.give(sword, 1);
        AtomicReference<CompletableFuture<MarketResult<ListingRecord>>> withdrawal = new AtomicReference<>();
        // Only queued: this hook runs on the writer thread, so waiting here would never end.
        seller.duringTake = () -> withdrawal.set(market.withdrawStock(sellerId, bulk.listingId(), 1));

        assertEquals(MarketStatus.INVALID, market.restock(seller, bulk.listingId(), 1).join().status());

        value(withdrawal.get());
        assertEquals(OptionalLong.of(1), stored(bulk).stock());
        assertEquals(0, seller.count(sword));
        assertEquals(1, kit.inbox(sellerId, "HANDOFF_RETURN"));
        assertEquals(1, kit.inbox(sellerId, "LISTING_WITHDRAW"));
        assertEquals(3, kit.unitsInStorage(sword));
    }

    @Test
    void buyOrdersAndAdminListingsOfTheSameItemKeepTheirOwnRules() throws Exception {
        long escrow = kit.system(SystemAccounts.ESCROW);
        ListingRecord listing = list(sword, 1);
        BuyOrderRecord order = value(market.placeBuyOrder(buyerId, sword, "Blade", MarketCategory.COMBAT, 2, PRICE));
        value(buy(buyerId, listing, UUID.randomUUID()));
        assertClosed(listing, 1);
        assertEquals(List.of(order), market.view().openBuyOrders());
        assertEquals(escrow + 2 * PRICE, kit.system(SystemAccounts.ESCROW));

        seller.give(sword, 1);
        BuyOrderRecord partial = value(market.fillBuyOrder(seller, order.orderId(), 1, PRICE, 1));
        assertEquals(List.of(BuyOrderState.OPEN, 1L), List.of(partial.state(), partial.quantityFilled()));
        assertEquals(1, kit.inbox(buyerId, "BUY_ORDER_FILL"));
        value(market.cancelBuyOrder(buyerId, order.orderId()));
        assertEquals(escrow, kit.system(SystemAccounts.ESCROW));

        ListingRecord admin = adminListing(value(market.createAdminShop(adminId, "Server")).shopId());
        assertFalse(market.isOneOff(admin));
        value(buy(buyerId, admin, UUID.randomUUID()));
        assertEquals(ListingState.ACTIVE, stored(admin).state());
        assertEquals(OptionalLong.of(0), market.view().listing(admin.listingId()).orElseThrow().stock());
    }
}

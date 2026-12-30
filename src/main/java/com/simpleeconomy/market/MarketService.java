package com.simpleeconomy.market;

import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.api.TransactionType;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.config.MarketSettings;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.economy.LedgerRequest;
import com.simpleeconomy.economy.PostResult;
import com.simpleeconomy.economy.Posting;
import com.simpleeconomy.economy.SystemAccounts;
import com.simpleeconomy.inventory.DepositDecision;
import com.simpleeconomy.inventory.DepositEffect;
import com.simpleeconomy.inventory.DepositResult;
import com.simpleeconomy.inventory.HandoffService;
import com.simpleeconomy.inventory.InboxSource;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.inventory.ItemLine;
import com.simpleeconomy.inventory.PlayerInventoryPort;
import com.simpleeconomy.inventory.TakeRequest;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;
import com.simpleeconomy.storage.StorageRejectedException;
import com.simpleeconomy.storage.Tx;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Player and admin shops, listings and buy orders (contracts section 11). */
public final class MarketService {

    private static final Logger LOG = LoggerFactory.getLogger(MarketService.class);
    private static final int MAX_DISPLAY_NAME_LENGTH = 256;
    private static final int MAX_REASON_LENGTH = 256;
    private static final int SCHEMA_MAX_SHOP_NAME_LENGTH = 64;

    /** Unseen sales of one listing to one buyer; income is after tax, names and remaining stock are as of the claim. */
    public record SaleNotice(UUID listingId, String displayName, ItemKey item, UUID buyerId,
                             Optional<String> buyerName, long sales,
            long items, long income, long lastAt, OptionalLong stock) {

        public SaleNotice {
            Objects.requireNonNull(listingId, "listingId");
            Objects.requireNonNull(displayName, "displayName");
            Objects.requireNonNull(buyerId, "buyerId");
            Objects.requireNonNull(buyerName, "buyerName");
            Objects.requireNonNull(stock, "stock");
            if (sales <= 0 || items <= 0 || income < 0) {
                throw new IllegalArgumentException("invalid sale notice: " + sales + " sales, " + items + " items, " + income);
            }
        }

        public SaleNotice(UUID listingId, String displayName, ItemKey item, UUID buyerId, Optional<String> buyerName,
                long sales, long items, long income, long lastAt) {
            this(listingId, displayName, item, buyerId, buyerName, sales, items, income, lastAt, OptionalLong.empty());
        }
    }

    private final DbExecutor db;
    private final EconomyService economy;
    private final HandoffService handoffs;
    private final Supplier<EconomyConfig> config;
    private final Clock clock;
    private final Consumer<MarketEvent> events;
    private final Predicate<ItemKey> singleStack;
    private volatile MarketSnapshot snapshot;

    /** Treats every item as stackable, so no listing is a one-off. */
    public MarketService(DbExecutor db, EconomyService economy, HandoffService handoffs, Supplier<EconomyConfig> config,
            Clock clock, Consumer<MarketEvent> events) {
        this(db, economy, handoffs, config, clock, events, item -> false);
    }

    /** {@code singleStack} matches items with a maximum stack size of one; it also runs on the writer thread. */
    public MarketService(DbExecutor db, EconomyService economy, HandoffService handoffs, Supplier<EconomyConfig> config,
            Clock clock, Consumer<MarketEvent> events, Predicate<ItemKey> singleStack) {
        this.db = Objects.requireNonNull(db, "db");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.handoffs = Objects.requireNonNull(handoffs, "handoffs");
        this.config = Objects.requireNonNull(config, "config");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.events = Objects.requireNonNull(events, "events");
        this.singleStack = Objects.requireNonNull(singleStack, "singleStack");
        this.snapshot = MarketSnapshot.empty(clock);
    }

    /** Closes exhausted one-offs, then a blocking full (re)load on the writer thread, ordered with every market write. */
    public void start() throws StorageException {
        db.writeBlocking("market.load", tx -> {
            Connection c = tx.connection();
            List<ShopRecord> shops = MarketRows.allShops(c);
            long closed = closeExhaustedOneOffs(c, shops);
            MarketSnapshot loaded = new MarketSnapshot(clock, shops, MarketRows.activeListings(c),
                    MarketRows.openOrders(c), MarketRows.favorites(c));
            tx.afterCommit(() -> {
                snapshot = loaded;
                if (closed > 0) {
                    LOG.info("Closed {} sold out one-off listings", closed);
                }
            });
            return null;
        });
    }

    public MarketView view() {
        return snapshot;
    }

    /** A player listing of one unstackable item: it cannot be restocked or bundled and closes when its item is gone. */
    public boolean isOneOff(ListingRecord listing) {
        return isOneOff(listing, snapshot.shop(listing.shopId()));
    }

    public CompletableFuture<MarketResult<ShopRecord>> openShop(UUID owner, String name) {
        Objects.requireNonNull(owner, "owner");
        Optional<String> clean = shopName(name);
        if (clean.isEmpty()) {
            return completed(MarketStatus.INVALID);
        }
        return write("market.shop.open", tx -> {
            Connection c = tx.connection();
            Optional<ShopRecord> existing = MarketRows.shopOf(c, owner);
            if (existing.isPresent()) {
                return ok(existing.get());
            }
            economy.ledger().ensureAccount(tx, owner, Optional.empty());
            ShopRecord shop = new ShopRecord(UUID.randomUUID(), ShopKind.PLAYER, Optional.of(owner), clean.get(), "", 0,
                    tx.now(), tx.now());
            MarketRows.insertShop(c, shop);
            publish(tx, new MarketChanges().shop(shop));
            return ok(shop);
        });
    }

    public CompletableFuture<MarketResult<ShopRecord>> renameShop(UUID owner, String name) {
        Objects.requireNonNull(owner, "owner");
        Optional<String> clean = shopName(name);
        if (clean.isEmpty()) {
            return completed(MarketStatus.INVALID);
        }
        return write("market.shop.rename", tx -> {
            Connection c = tx.connection();
            Optional<ShopRecord> shop = MarketRows.shopOf(c, owner);
            if (shop.isEmpty()) {
                return fail(MarketStatus.NOT_FOUND);
            }
            MarketRows.updateOne(c, "UPDATE shops SET name = ?, updated_at = ? WHERE shop_id = ?", clean.get(), tx.now(),
                    shop.get().shopId().toString());
            return okShop(tx, shop.get().shopId());
        });
    }

    public CompletableFuture<MarketResult<ShopRecord>> buyExtraSlot(UUID owner, UUID requestId) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(requestId, "requestId");
        MarketSettings settings = settings();
        long price = settings.extraSlotPrice();
        String key = "shop:slot:" + requestId;
        return write("market.shop.slot", tx -> {
            Connection c = tx.connection();
            Optional<ShopRecord> found = MarketRows.shopOf(c, owner);
            if (found.isEmpty()) {
                return fail(MarketStatus.NOT_FOUND);
            }
            ShopRecord shop = found.get();
            LedgerRequest request = new LedgerRequest(TransactionType.SHOP_SLOT_PURCHASE, key, "Bought a shop slot",
                    Optional.of(owner), postings(new Posting(owner, -price), new Posting(SystemAccounts.SINK, price)));
            if (price > 0 && MarketRows.ledgerKeyUsed(c, key)) {
                return replayed(tx, request, shop);
            }
            if (shop.extraSlots() >= settings.maxExtraSlots()) {
                return fail(MarketStatus.LIMIT_EXCEEDED, shop);
            }
            if (price > 0) {
                PostResult posted = economy.ledger().post(tx, request);
                if (posted instanceof PostResult.Rejected rejected) {
                    return fail(ledgerStatus(rejected.status()));
                }
            }
            MarketRows.updateOne(c, "UPDATE shops SET extra_slots = extra_slots + 1, updated_at = ? "
                    + "WHERE shop_id = ? AND extra_slots = ?", tx.now(), shop.shopId().toString(), shop.extraSlots());
            return okShop(tx, shop.shopId());
        });
    }

    public CompletableFuture<MarketResult<ListingRecord>> createListing(PlayerInventoryPort seller, ItemKey item,
            String displayName, MarketCategory category, long quantity, long unitPrice) {
        return createListing(seller, item, displayName, category, quantity, unitPrice, 1);
    }

    /** Quantity counts items and may leave a rest smaller than one purchase. */
    public CompletableFuture<MarketResult<ListingRecord>> createListing(PlayerInventoryPort seller, ItemKey item,
            String displayName, MarketCategory category, long quantity, long price, long bundleSize) {
        Objects.requireNonNull(seller, "seller");
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(category, "category");
        MarketSettings settings = settings();
        UUID owner = seller.playerId();
        Optional<String> name = displayName(displayName);
        MarketStatus invalid = firstProblem(name.isEmpty() ? MarketStatus.INVALID : null,
                quantityProblem(quantity, settings), priceProblem(price, settings), quantityProblem(bundleSize, settings),
                quantity < bundleSize ? MarketStatus.INVALID : null);
        if (invalid != null) {
            return completed(invalid);
        }
        Optional<ShopRecord> cachedShop = snapshot.shopOf(owner);
        if (cachedShop.isEmpty()) {
            return completed(MarketStatus.NOT_FOUND);
        }
        if (snapshot.listingsOf(cachedShop.get().shopId()).size() >= slotLimit(cachedShop.get(), settings)) {
            return completed(MarketStatus.NO_FREE_SLOT);
        }
        return deposit(seller, "market.listing.create", item, quantity, (tx, handoffId) -> {
            Connection c = tx.connection();
            Optional<ShopRecord> shop = MarketRows.shopOf(c, owner);
            if (shop.isEmpty()) {
                return fail(MarketStatus.NOT_FOUND);
            }
            if (MarketRows.activeListingCount(c, shop.get().shopId()) >= slotLimit(shop.get(), settings())) {
                return fail(MarketStatus.NO_FREE_SLOT);
            }
            if (quantity > settings().maxListingStock()) {
                return fail(MarketStatus.LIMIT_EXCEEDED);
            }
            ListingRecord listing = new ListingRecord(UUID.randomUUID(), shop.get().shopId(), item, name.get(), category,
                    price, bundleSize, OptionalLong.of(quantity), OptionalLong.empty(), OptionalLong.empty(),
                    ListingState.ACTIVE, 1, OptionalLong.empty(), 0, tx.now(), tx.now());
            MarketRows.insertListing(c, listing);
            publish(tx, new MarketChanges().listing(listing));
            return ok(listing);
        });
    }

    public CompletableFuture<MarketResult<ListingRecord>> restock(PlayerInventoryPort seller, UUID listingId, long quantity) {
        Objects.requireNonNull(seller, "seller");
        Objects.requireNonNull(listingId, "listingId");
        MarketSettings settings = settings();
        UUID owner = seller.playerId();
        MarketStatus invalid = quantityProblem(quantity, settings);
        if (invalid != null) {
            return completed(invalid);
        }
        Optional<ListingRecord> cached = snapshot.listing(listingId);
        if (cached.isEmpty()) {
            return completed(MarketStatus.NOT_FOUND);
        }
        ListingRecord current = cached.get();
        if (!ownsPlayerShop(snapshot.shop(current.shopId()), owner)) {
            return completed(MarketStatus.NOT_OWNER);
        }
        if (current.stock().isEmpty() || current.stock().getAsLong() > settings.maxListingStock() - quantity) {
            return completed(MarketStatus.LIMIT_EXCEEDED, current);
        }
        if (isOneOff(current)) {
            return completed(MarketStatus.INVALID, current);
        }
        return deposit(seller, "market.listing.restock", current.item(), quantity, (tx, handoffId) -> {
            Connection c = tx.connection();
            Optional<ListingRecord> found = MarketRows.listing(c, listingId);
            if (found.isEmpty()) {
                return fail(MarketStatus.NOT_FOUND);
            }
            ListingRecord listing = found.get();
            Optional<ShopRecord> shop = MarketRows.shop(c, listing.shopId());
            if (!ownsPlayerShop(shop, owner)) {
                return fail(MarketStatus.NOT_OWNER);
            }
            if (listing.state() != ListingState.ACTIVE || !listing.item().equals(current.item())
                    || listing.stock().isEmpty()) {
                return fail(MarketStatus.STALE_TERMS, listing);
            }
            if (isOneOff(listing, shop)) {
                return fail(MarketStatus.INVALID, listing);
            }
            long max = settings().maxListingStock();
            if (listing.stock().getAsLong() > max - quantity) {
                return fail(MarketStatus.LIMIT_EXCEEDED, listing);
            }
            MarketRows.updateOne(c, "UPDATE listings SET stock = stock + ?, updated_at = ? WHERE listing_id = ? "
                    + "AND state = 'ACTIVE' AND stock IS NOT NULL AND stock <= ?", quantity, tx.now(), listingId.toString(),
                    max - quantity);
            return okListing(tx, listingId);
        });
    }

    /** Single-item listings only; a bundle answers STALE_TERMS. */
    public CompletableFuture<MarketResult<ListingRecord>> changePrice(UUID actor, UUID listingId, long expectedRevision,
            long unitPrice) {
        return changeTerms(actor, listingId, expectedRevision, unitPrice, 1, true);
    }

    public CompletableFuture<MarketResult<ListingRecord>> changeTerms(UUID actor, UUID listingId, long expectedRevision,
            long price, long bundleSize) {
        return changeTerms(actor, listingId, expectedRevision, price, bundleSize, false);
    }

    private CompletableFuture<MarketResult<ListingRecord>> changeTerms(UUID actor, UUID listingId, long expectedRevision,
            long price, long bundleSize, boolean singleItemOnly) {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(listingId, "listingId");
        MarketSettings settings = settings();
        MarketStatus invalid = firstProblem(priceProblem(price, settings), quantityProblem(bundleSize, settings));
        if (invalid != null) {
            return completed(invalid);
        }
        return write("market.listing.terms", tx -> {
            Connection c = tx.connection();
            Optional<ListingRecord> found = MarketRows.listing(c, listingId);
            if (found.isEmpty()) {
                return fail(MarketStatus.NOT_FOUND);
            }
            ListingRecord listing = found.get();
            Optional<ShopRecord> shop = MarketRows.shop(c, listing.shopId());
            if (!ownsPlayerShop(shop, actor)) {
                return fail(MarketStatus.NOT_OWNER);
            }
            if (listing.state() != ListingState.ACTIVE || listing.revision() != expectedRevision
                    || singleItemOnly && listing.bundleSize() != 1) {
                return fail(MarketStatus.STALE_TERMS, listing);
            }
            if (listing.price() == price && listing.bundleSize() == bundleSize) {
                return ok(listing);
            }
            if (bundleSize != 1 && isOneOff(listing, shop)) {
                return fail(MarketStatus.INVALID, listing);
            }
            MarketRows.updateOne(c, "UPDATE listings SET unit_price = ?, bundle_size = ?, revision = revision + 1, "
                    + "updated_at = ? WHERE listing_id = ? AND revision = ? AND state = 'ACTIVE'", price, bundleSize, tx.now(),
                    listingId.toString(), expectedRevision);
            closeIfExhaustedOneOff(c, listingId, shop);
            return okListing(tx, listingId);
        });
    }

    public CompletableFuture<MarketResult<ListingRecord>> withdrawStock(UUID actor, UUID listingId, long quantity) {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(listingId, "listingId");
        if (quantity <= 0) {
            return completed(MarketStatus.INVALID);
        }
        return write("market.listing.withdraw", tx -> {
            Connection c = tx.connection();
            Optional<ListingRecord> found = MarketRows.listing(c, listingId);
            if (found.isEmpty()) {
                return fail(MarketStatus.NOT_FOUND);
            }
            ListingRecord listing = found.get();
            Optional<ShopRecord> shop = MarketRows.shop(c, listing.shopId());
            if (!ownsPlayerShop(shop, actor)) {
                return fail(MarketStatus.NOT_OWNER);
            }
            if (listing.state() != ListingState.ACTIVE || listing.stock().isEmpty()) {
                return fail(MarketStatus.STALE_TERMS, listing);
            }
            if (listing.stock().getAsLong() < quantity) {
                return fail(MarketStatus.OUT_OF_STOCK, listing);
            }
            MarketRows.updateOne(c, "UPDATE listings SET stock = stock - ?, updated_at = ? WHERE listing_id = ? "
                    + "AND state = 'ACTIVE' AND stock >= ?", quantity, tx.now(), listingId.toString(), quantity);
            handoffs.addToInbox(tx, actor, new ItemLine(listing.item(), quantity), InboxSource.LISTING_WITHDRAW,
                    listingId.toString());
            closeIfExhaustedOneOff(c, listingId, shop);
            return okListing(tx, listingId);
        });
    }

    /** Player shops require the owner; for admin shops the caller has checked the admin permission. */
    public CompletableFuture<MarketResult<ListingRecord>> removeListing(UUID actor, UUID listingId, long expectedRevision) {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(listingId, "listingId");
        return write("market.listing.remove", tx -> {
            Connection c = tx.connection();
            Optional<ListingRecord> found = MarketRows.listing(c, listingId);
            if (found.isEmpty()) {
                return fail(MarketStatus.NOT_FOUND);
            }
            ListingRecord listing = found.get();
            ShopRecord shop = requireShop(c, listing.shopId());
            if (shop.kind() == ShopKind.PLAYER && !shop.owner().equals(Optional.of(actor))) {
                return fail(MarketStatus.NOT_OWNER);
            }
            if (listing.state() != ListingState.ACTIVE || listing.revision() != expectedRevision) {
                return fail(MarketStatus.STALE_TERMS, listing);
            }
            MarketRows.updateOne(c, "UPDATE listings SET stock = CASE WHEN stock IS NULL THEN NULL ELSE 0 END, "
                    + "state = 'REMOVED', revision = revision + 1, featured_until = NULL, updated_at = ? "
                    + "WHERE listing_id = ? AND revision = ? AND state = 'ACTIVE'", tx.now(), listingId.toString(),
                    expectedRevision);
            long stock = listing.stock().orElse(0);
            if (stock > 0 && shop.owner().isPresent()) {
                handoffs.addToInbox(tx, shop.owner().get(), new ItemLine(listing.item(), stock),
                        InboxSource.LISTING_REMOVED, listingId.toString());
            }
            return okListing(tx, listingId);
        });
    }

    public CompletableFuture<MarketResult<ListingRecord>> feature(UUID owner, UUID listingId, UUID requestId) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(listingId, "listingId");
        Objects.requireNonNull(requestId, "requestId");
        MarketSettings settings = settings();
        long price = settings.featuredPrice();
        String key = "shop:feature:" + requestId;
        return write("market.listing.feature", tx -> {
            Connection c = tx.connection();
            Optional<ListingRecord> found = MarketRows.listing(c, listingId);
            if (found.isEmpty()) {
                return fail(MarketStatus.NOT_FOUND);
            }
            ListingRecord listing = found.get();
            if (!ownsPlayerShop(MarketRows.shop(c, listing.shopId()), owner)) {
                return fail(MarketStatus.NOT_OWNER);
            }
            LedgerRequest request = new LedgerRequest(TransactionType.SHOP_FEATURE_PURCHASE, key,
                    reason("Featured " + listing.displayName()), Optional.of(owner),
                    postings(new Posting(owner, -price), new Posting(SystemAccounts.SINK, price)));
            if (price > 0 && MarketRows.ledgerKeyUsed(c, key)) {
                return replayed(tx, request, listing);
            }
            long now = tx.now();
            if (listing.state() != ListingState.ACTIVE) {
                return fail(MarketStatus.STALE_TERMS, listing);
            }
            if (listing.featuredUntil().isPresent() && listing.featuredUntil().getAsLong() > now) {
                return fail(MarketStatus.INVALID, listing);
            }
            if (MarketRows.featuredCount(c, now) >= settings.maxFeaturedListings()) {
                return fail(MarketStatus.FEATURE_LIMIT, listing);
            }
            long until;
            try {
                until = Money.add(now, Money.multiply(settings.featuredDurationSeconds(), 1000L));
            } catch (ArithmeticException overflow) {
                return fail(MarketStatus.INVALID);
            }
            if (price > 0) {
                PostResult posted = economy.ledger().post(tx, request);
                if (posted instanceof PostResult.Rejected rejected) {
                    return fail(ledgerStatus(rejected.status()));
                }
            }
            MarketRows.updateOne(c, "UPDATE listings SET featured_until = ?, updated_at = ? WHERE listing_id = ? "
                    + "AND state = 'ACTIVE'", until, now, listingId.toString());
            return okListing(tx, listingId);
        });
    }

    /** Single-item listings only; a bundle answers STALE_TERMS. */
    public CompletableFuture<MarketResult<Purchase>> purchase(UUID buyer, UUID listingId, long expectedRevision,
            long expectedUnitPrice, long quantity, UUID requestId) {
        return purchase(buyer, listingId, expectedRevision, expectedUnitPrice, 1, quantity, requestId);
    }

    /** Buys {@code purchases} times the whole bundle; the result, stock and events count items. */
    public CompletableFuture<MarketResult<Purchase>> purchase(UUID buyer, UUID listingId, long expectedRevision,
            long expectedPrice, long expectedBundleSize, long purchases, UUID requestId) {
        Objects.requireNonNull(buyer, "buyer");
        Objects.requireNonNull(listingId, "listingId");
        Objects.requireNonNull(requestId, "requestId");
        MarketSettings settings = settings();
        if (expectedPrice <= 0 || expectedBundleSize <= 0 || purchases <= 0) {
            return completed(MarketStatus.INVALID);
        }
        if (expectedBundleSize > settings.maxListingStock() / purchases) {
            return completed(MarketStatus.LIMIT_EXCEEDED);
        }
        long items = Math.multiplyExact(expectedBundleSize, purchases);
        String key = "market:purchase:" + requestId;
        return write("market.purchase", tx -> {
            Connection c = tx.connection();
            Optional<ListingRecord> found = MarketRows.listing(c, listingId);
            if (found.isEmpty()) {
                return fail(MarketStatus.NOT_FOUND);
            }
            ListingRecord listing = found.get();
            ShopRecord shop = requireShop(c, listing.shopId());
            if (shop.owner().equals(Optional.of(buyer))) {
                return fail(MarketStatus.INVALID);
            }
            long total;
            long tax;
            try {
                total = Money.multiply(expectedPrice, purchases);
                tax = shop.kind() == ShopKind.PLAYER
                        ? Money.basisPoints(total, settings.salesTaxBps(), RoundingMode.FLOOR) : 0;
            } catch (ArithmeticException overflow) {
                return fail(MarketStatus.LIMIT_EXCEEDED);
            }
            List<Posting> postings = shop.kind() == ShopKind.PLAYER
                    ? postings(new Posting(buyer, -total), new Posting(shop.owner().orElseThrow(), total - tax),
                            new Posting(SystemAccounts.SINK, tax))
                    : postings(new Posting(buyer, -total), new Posting(SystemAccounts.SINK, total));
            LedgerRequest request = new LedgerRequest(TransactionType.MARKET_PURCHASE, key,
                    reason("Bought " + items + "x " + listing.displayName()), Optional.of(buyer), postings);
            if (MarketRows.ledgerKeyUsed(c, key)) {
                PostResult posted = economy.ledger().post(tx, request);
                if (posted instanceof PostResult.Rejected rejected) {
                    return fail(ledgerStatus(rejected.status()));
                }
                return ok(new Purchase(listingId, items, total, tax, List.of(),
                        economy.ledger().toResult(posted, TransactionType.MARKET_PURCHASE, total)));
            }
            if (listing.state() != ListingState.ACTIVE || listing.revision() != expectedRevision
                    || listing.price() != expectedPrice || listing.bundleSize() != expectedBundleSize) {
                return fail(MarketStatus.STALE_TERMS);
            }
            if (listing.stock().isPresent() && listing.stock().getAsLong() < items) {
                return fail(MarketStatus.OUT_OF_STOCK);
            }
            PostResult posted = economy.ledger().post(tx, request);
            if (posted instanceof PostResult.Rejected rejected) {
                return fail(ledgerStatus(rejected.status()));
            }
            MarketRows.updateOne(c, "UPDATE listings SET stock = stock - ?, total_sold = total_sold + ?, revision = revision + ?, "
                    + "updated_at = ? WHERE listing_id = ? AND revision = ? AND unit_price = ? AND bundle_size = ? "
                    + "AND state = 'ACTIVE' AND (stock IS NULL OR stock >= ?)", items, items,
                    shop.kind() == ShopKind.ADMIN && listing.stock().isPresent() ? 1 : 0, tx.now(), listingId.toString(),
                    expectedRevision, expectedPrice, expectedBundleSize, items);
            UUID inboxId = handoffs.addToInbox(tx, buyer, new ItemLine(listing.item(), items),
                    InboxSource.MARKET_PURCHASE, listingId.toString());
            if (shop.owner().isPresent()) {
                MarketRows.addSaleNotice(c, shop.owner().get(), listingId, buyer, 1, items, total - tax, tx.now());
            }
            closeIfExhaustedOneOff(c, listingId, Optional.of(shop));
            publishListing(tx, listingId);
            Purchase purchase = new Purchase(listingId, items, total, tax, List.of(inboxId),
                    economy.ledger().toResult(posted, TransactionType.MARKET_PURCHASE, total));
            return shop.owner()
                    .map(seller -> ok(purchase, new MarketEvent.Sale(seller, buyer, listingId, listing.displayName(),
                            items, total - tax)))
                    .orElseGet(() -> ok(purchase));
        });
    }

    /** Hands out and deletes the seller's unseen sales in one transaction; any status but SUCCESS leaves them stored. */
    public CompletableFuture<MarketResult<List<SaleNotice>>> claimSaleNotices(UUID seller) {
        Objects.requireNonNull(seller, "seller");
        return write("market.notices.claim", tx -> ok(MarketRows.takeSaleNotices(tx.connection(), seller)));
    }

    /** Puts back a claimed list that could not be shown; call at most once per claim, because it adds to newer sales. */
    public CompletableFuture<MarketResult<Boolean>> restoreSaleNotices(UUID seller, List<SaleNotice> notices) {
        Objects.requireNonNull(seller, "seller");
        List<SaleNotice> restored = List.copyOf(notices);
        return write("market.notices.restore", tx -> {
            for (SaleNotice notice : restored) {
                MarketRows.addSaleNotice(tx.connection(), seller, notice.listingId(), notice.buyerId(), notice.sales(),
                        notice.items(), notice.income(), notice.lastAt());
            }
            return ok(true);
        });
    }

    public CompletableFuture<MarketResult<Boolean>> setFavorite(UUID player, UUID shopId, boolean favorite) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(shopId, "shopId");
        return write("market.favorite", tx -> {
            Connection c = tx.connection();
            if (MarketRows.shop(c, shopId).isEmpty()) {
                return fail(MarketStatus.NOT_FOUND);
            }
            if (favorite) {
                economy.ledger().ensureAccount(tx, player, Optional.empty());
                MarketRows.update(c, "INSERT OR IGNORE INTO favorite_shops (account_id, shop_id, created_at) "
                        + "VALUES (?, ?, ?)", player.toString(), shopId.toString(), tx.now());
            } else {
                MarketRows.update(c, "DELETE FROM favorite_shops WHERE account_id = ? AND shop_id = ?", player.toString(),
                        shopId.toString());
            }
            publish(tx, new MarketChanges().favorite(player, shopId, favorite));
            return ok(favorite);
        });
    }

    public CompletableFuture<MarketResult<BuyOrderRecord>> placeBuyOrder(UUID buyer, ItemKey item, String displayName,
            MarketCategory category, long quantity, long unitPrice) {
        Objects.requireNonNull(buyer, "buyer");
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(category, "category");
        MarketSettings settings = settings();
        if (!settings.buyOrdersEnabled()) {
            return completed(MarketStatus.DISABLED);
        }
        Optional<String> name = displayName(displayName);
        MarketStatus invalid = firstProblem(name.isEmpty() ? MarketStatus.INVALID : null,
                quantityProblem(quantity, settings), priceProblem(unitPrice, settings));
        if (invalid != null) {
            return completed(invalid);
        }
        long escrow;
        try {
            escrow = Money.multiply(unitPrice, quantity);
        } catch (ArithmeticException overflow) {
            return completed(MarketStatus.LIMIT_EXCEEDED);
        }
        UUID orderId = UUID.randomUUID();
        return write("market.order.place", tx -> {
            Connection c = tx.connection();
            if (MarketRows.openOrderCount(c, buyer) >= settings.maxOpenBuyOrders()) {
                return fail(MarketStatus.LIMIT_EXCEEDED);
            }
            PostResult posted = economy.ledger().post(tx, new LedgerRequest(TransactionType.BUY_ORDER_ESCROW,
                    "order:" + orderId + ":escrow", reason("Buy order " + quantity + "x " + name.get()),
                    Optional.of(buyer), postings(new Posting(buyer, -escrow), new Posting(SystemAccounts.ESCROW, escrow))));
            if (posted instanceof PostResult.Rejected rejected) {
                return fail(ledgerStatus(rejected.status()));
            }
            BuyOrderRecord order = new BuyOrderRecord(orderId, buyer, item, name.get(), category, unitPrice, quantity, 0,
                    escrow, BuyOrderState.OPEN, 1, tx.now(), tx.now());
            MarketRows.insertOrder(c, order);
            publish(tx, new MarketChanges().order(order));
            return ok(order);
        });
    }

    public CompletableFuture<MarketResult<BuyOrderRecord>> fillBuyOrder(PlayerInventoryPort seller, UUID orderId,
            long expectedRevision, long expectedUnitPrice, long quantity) {
        Objects.requireNonNull(seller, "seller");
        Objects.requireNonNull(orderId, "orderId");
        MarketSettings settings = settings();
        UUID sellerId = seller.playerId();
        MarketStatus invalid = quantityProblem(quantity, settings);
        if (invalid != null) {
            return completed(invalid);
        }
        Optional<BuyOrderRecord> cached = snapshot.order(orderId);
        if (cached.isEmpty()) {
            return completed(MarketStatus.NOT_FOUND);
        }
        BuyOrderRecord current = cached.get();
        if (current.buyer().equals(sellerId)) {
            return completed(MarketStatus.INVALID);
        }
        if (current.revision() != expectedRevision || current.unitPrice() != expectedUnitPrice) {
            return completed(MarketStatus.STALE_TERMS, current);
        }
        if (current.quantityTotal() - current.quantityFilled() < quantity) {
            return completed(MarketStatus.OUT_OF_STOCK, current);
        }
        return deposit(seller, "market.order.fill", current.item(), quantity, (tx, handoffId) -> {
            Connection c = tx.connection();
            Optional<BuyOrderRecord> found = MarketRows.order(c, orderId);
            if (found.isEmpty()) {
                return fail(MarketStatus.NOT_FOUND);
            }
            BuyOrderRecord order = found.get();
            if (order.buyer().equals(sellerId)) {
                return fail(MarketStatus.INVALID);
            }
            if (order.state() != BuyOrderState.OPEN || order.revision() != expectedRevision
                    || order.unitPrice() != expectedUnitPrice || !order.item().equals(current.item())) {
                return fail(MarketStatus.STALE_TERMS, order);
            }
            if (order.quantityTotal() - order.quantityFilled() < quantity) {
                return fail(MarketStatus.OUT_OF_STOCK, order);
            }
            long gross = Money.multiply(order.unitPrice(), quantity);
            long tax = Money.basisPoints(gross, settings().salesTaxBps(), RoundingMode.FLOOR);
            PostResult posted = economy.ledger().post(tx, new LedgerRequest(TransactionType.BUY_ORDER_FILL,
                    "order:" + orderId + ":fill:" + handoffId, reason("Filled buy order " + quantity + "x "
                    + order.displayName()), Optional.of(sellerId), postings(new Posting(SystemAccounts.ESCROW, -gross),
                    new Posting(sellerId, gross - tax), new Posting(SystemAccounts.SINK, tax))));
            if (posted instanceof PostResult.Rejected rejected) {
                return fail(ledgerStatus(rejected.status()));
            }
            MarketRows.updateOne(c, "UPDATE buy_orders SET quantity_filled = quantity_filled + ?, "
                    + "escrow_remaining = escrow_remaining - ?, "
                    + "state = CASE WHEN quantity_filled + ? = quantity_total THEN 'FILLED' ELSE 'OPEN' END, "
                    + "revision = CASE WHEN quantity_filled + ? = quantity_total THEN revision + 1 ELSE revision END, "
                    + "updated_at = ? WHERE order_id = ? AND revision = ? AND unit_price = ? AND state = 'OPEN' "
                    + "AND quantity_total - quantity_filled >= ?", quantity, gross, quantity, quantity, tx.now(),
                    orderId.toString(), expectedRevision, expectedUnitPrice, quantity);
            handoffs.addToInbox(tx, order.buyer(), new ItemLine(order.item(), quantity), InboxSource.BUY_ORDER_FILL,
                    orderId.toString());
            BuyOrderRecord updated = publishOrder(tx, orderId);
            return ok(updated, new MarketEvent.BuyOrderFilled(order.buyer(), orderId, order.item(),
                    order.displayName(), quantity, updated.quantityFilled(), updated.quantityTotal()));
        });
    }

    public CompletableFuture<MarketResult<BuyOrderRecord>> cancelBuyOrder(UUID buyer, UUID orderId) {
        Objects.requireNonNull(buyer, "buyer");
        Objects.requireNonNull(orderId, "orderId");
        return write("market.order.cancel", tx -> {
            Connection c = tx.connection();
            Optional<BuyOrderRecord> found = MarketRows.order(c, orderId);
            if (found.isEmpty()) {
                return fail(MarketStatus.NOT_FOUND);
            }
            BuyOrderRecord order = found.get();
            if (!order.buyer().equals(buyer)) {
                return fail(MarketStatus.NOT_OWNER);
            }
            if (order.state() != BuyOrderState.OPEN) {
                return fail(MarketStatus.STALE_TERMS, order);
            }
            long refund = order.escrowRemaining();
            if (refund > 0) {
                PostResult posted = economy.ledger().post(tx, new LedgerRequest(TransactionType.BUY_ORDER_REFUND,
                        "order:" + orderId + ":refund", reason("Cancelled buy order " + order.displayName()),
                        Optional.of(buyer), postings(new Posting(SystemAccounts.ESCROW, -refund), new Posting(buyer, refund))));
                if (posted instanceof PostResult.Rejected rejected) {
                    return fail(ledgerStatus(rejected.status()));
                }
            }
            MarketRows.updateOne(c, "UPDATE buy_orders SET state = 'CANCELLED', escrow_remaining = 0, "
                    + "revision = revision + 1, updated_at = ? WHERE order_id = ? AND revision = ? AND state = 'OPEN'",
                    tx.now(), orderId.toString(), order.revision());
            return ok(publishOrder(tx, orderId));
        });
    }

    public CompletableFuture<MarketResult<ShopRecord>> createAdminShop(UUID admin, String name) {
        Objects.requireNonNull(admin, "admin");
        Optional<String> clean = shopName(name);
        if (clean.isEmpty()) {
            return completed(MarketStatus.INVALID);
        }
        return write("market.admin.shop", tx -> {
            ShopRecord shop = new ShopRecord(UUID.randomUUID(), ShopKind.ADMIN, Optional.empty(), clean.get(), "", 0,
                    tx.now(), tx.now());
            MarketRows.insertShop(tx.connection(), shop);
            publish(tx, new MarketChanges().shop(shop));
            return ok(shop);
        });
    }

    /** Single-item listings only; editing a bundle answers STALE_TERMS. */
    public CompletableFuture<MarketResult<ListingRecord>> upsertAdminListing(UUID admin, UUID shopId,
            Optional<UUID> listingId, long expectedRevision, ItemKey item, String displayName, MarketCategory category,
            OptionalLong stock, long unitPrice, OptionalLong buybackUnitPrice, OptionalLong buybackBudget) {
        return upsertAdminListing(admin, shopId, listingId, expectedRevision, item, displayName, category, stock, unitPrice,
                1, buybackUnitPrice, buybackBudget, true);
    }

    /** Admin listing revisions advance on every change, including sales and buybacks that move stock or budget. */
    public CompletableFuture<MarketResult<ListingRecord>> upsertAdminListing(UUID admin, UUID shopId,
            Optional<UUID> listingId, long expectedRevision, ItemKey item, String displayName, MarketCategory category,
            OptionalLong stock, long price, long bundleSize, OptionalLong buybackUnitPrice, OptionalLong buybackBudget) {
        return upsertAdminListing(admin, shopId, listingId, expectedRevision, item, displayName, category, stock, price,
                bundleSize, buybackUnitPrice, buybackBudget, false);
    }

    private CompletableFuture<MarketResult<ListingRecord>> upsertAdminListing(UUID admin, UUID shopId,
            Optional<UUID> listingId, long expectedRevision, ItemKey item, String displayName, MarketCategory category,
            OptionalLong stock, long price, long bundleSize, OptionalLong buybackUnitPrice, OptionalLong buybackBudget,
            boolean singleItemOnly) {
        Objects.requireNonNull(admin, "admin");
        Objects.requireNonNull(shopId, "shopId");
        Objects.requireNonNull(listingId, "listingId");
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(stock, "stock");
        Objects.requireNonNull(buybackUnitPrice, "buybackUnitPrice");
        Objects.requireNonNull(buybackBudget, "buybackBudget");
        MarketSettings settings = settings();
        Optional<String> name = displayName(displayName);
        MarketStatus invalid = firstProblem(name.isEmpty() ? MarketStatus.INVALID : null,
                priceProblem(price, settings), quantityProblem(bundleSize, settings),
                stock.isPresent() && stock.getAsLong() < 0 ? MarketStatus.INVALID : null,
                stock.isPresent() && stock.getAsLong() > settings.maxListingStock() ? MarketStatus.LIMIT_EXCEEDED : null,
                buybackUnitPrice.isPresent() ? priceProblem(buybackUnitPrice.getAsLong(), settings) : null,
                buybackUnitPrice.isPresent() && buybackBeatsPrice(buybackUnitPrice.getAsLong(), price, bundleSize)
                        ? MarketStatus.INVALID : null,
                buybackBudget.isPresent() && (buybackBudget.getAsLong() < 0 || buybackUnitPrice.isEmpty())
                        ? MarketStatus.INVALID : null);
        if (invalid != null) {
            return completed(invalid);
        }
        return write("market.admin.listing", tx -> {
            Connection c = tx.connection();
            Optional<ShopRecord> shop = MarketRows.shop(c, shopId);
            if (shop.isEmpty()) {
                return fail(MarketStatus.NOT_FOUND);
            }
            if (shop.get().kind() != ShopKind.ADMIN) {
                return fail(MarketStatus.INVALID);
            }
            if (listingId.isEmpty()) {
                ListingRecord listing = new ListingRecord(UUID.randomUUID(), shopId, item, name.get(), category, price,
                        bundleSize, stock, buybackUnitPrice, buybackBudget, ListingState.ACTIVE, 1, OptionalLong.empty(), 0,
                        tx.now(), tx.now());
                MarketRows.insertListing(c, listing);
                publish(tx, new MarketChanges().listing(listing));
                return ok(listing);
            }
            Optional<ListingRecord> found = MarketRows.listing(c, listingId.get());
            if (found.isEmpty() || !found.get().shopId().equals(shopId)) {
                return fail(MarketStatus.NOT_FOUND);
            }
            ListingRecord listing = found.get();
            if (listing.state() != ListingState.ACTIVE || listing.revision() != expectedRevision
                    || singleItemOnly && listing.bundleSize() != 1) {
                return fail(MarketStatus.STALE_TERMS, listing);
            }
            boolean changed = listing.price() != price || listing.bundleSize() != bundleSize || !listing.item().equals(item)
                    || !listing.displayName().equals(name.get()) || listing.category() != category
                    || !listing.stock().equals(stock) || !listing.buybackUnitPrice().equals(buybackUnitPrice)
                    || !listing.buybackBudget().equals(buybackBudget);
            if (!changed) {
                return ok(listing);
            }
            MarketRows.updateOne(c, "UPDATE listings SET item_id = ?, item_snbt = ?, item_data_version = ?, "
                    + "display_name = ?, category = ?, unit_price = ?, bundle_size = ?, stock = ?, buyback_unit_price = ?, "
                    + "buyback_budget = ?, revision = revision + 1, updated_at = ? "
                    + "WHERE listing_id = ? AND revision = ? AND state = 'ACTIVE'", item.itemId(), item.snbt(),
                    item.dataVersion(), name.get(), category.name(), price, bundleSize, stock, buybackUnitPrice,
                    buybackBudget, tx.now(), listing.listingId().toString(), expectedRevision);
            return okListing(tx, listing.listingId());
        });
    }

    public CompletableFuture<MarketResult<Buyback>> sellToBuyback(PlayerInventoryPort seller, UUID listingId,
            long expectedRevision, long expectedBuybackUnitPrice, long quantity) {
        Objects.requireNonNull(seller, "seller");
        Objects.requireNonNull(listingId, "listingId");
        MarketSettings settings = settings();
        UUID sellerId = seller.playerId();
        MarketStatus invalid = quantityProblem(quantity, settings);
        if (invalid != null) {
            return completed(invalid);
        }
        Optional<ListingRecord> cached = snapshot.listing(listingId);
        if (cached.isEmpty()) {
            return completed(MarketStatus.NOT_FOUND);
        }
        ListingRecord current = cached.get();
        if (snapshot.shop(current.shopId()).map(ShopRecord::kind).orElse(ShopKind.PLAYER) != ShopKind.ADMIN) {
            return completed(MarketStatus.INVALID);
        }
        MarketStatus terms = buybackProblem(current, expectedRevision, expectedBuybackUnitPrice, quantity, settings);
        if (terms != null) {
            return completed(terms);
        }
        return deposit(seller, "market.buyback", current.item(), quantity, (tx, handoffId) -> {
            Connection c = tx.connection();
            Optional<ListingRecord> found = MarketRows.listing(c, listingId);
            if (found.isEmpty()) {
                return fail(MarketStatus.NOT_FOUND);
            }
            ListingRecord listing = found.get();
            if (requireShop(c, listing.shopId()).kind() != ShopKind.ADMIN || !listing.item().equals(current.item())) {
                return fail(MarketStatus.INVALID);
            }
            MarketStatus problem = buybackProblem(listing, expectedRevision, expectedBuybackUnitPrice, quantity, settings());
            if (problem != null) {
                return fail(problem);
            }
            long paid = Money.multiply(expectedBuybackUnitPrice, quantity);
            PostResult posted = economy.ledger().post(tx, new LedgerRequest(TransactionType.MARKET_BUYBACK,
                    "market:buyback:" + handoffId, reason("Sold " + quantity + "x " + listing.displayName()),
                    Optional.of(sellerId), postings(new Posting(SystemAccounts.MINT, -paid), new Posting(sellerId, paid))));
            if (posted instanceof PostResult.Rejected rejected) {
                return fail(ledgerStatus(rejected.status()));
            }
            MarketRows.updateOne(c, "UPDATE listings SET buyback_budget = buyback_budget - ?, stock = stock + ?, "
                    + "revision = revision + ?, updated_at = ? WHERE listing_id = ? AND revision = ? "
                    + "AND buyback_unit_price = ? AND state = 'ACTIVE' AND (buyback_budget IS NULL OR buyback_budget >= ?)",
                    paid, quantity, listing.stock().isPresent() || listing.buybackBudget().isPresent() ? 1 : 0, tx.now(),
                    listingId.toString(), expectedRevision, expectedBuybackUnitPrice, paid);
            publishListing(tx, listingId);
            return ok(new Buyback(listingId, quantity, paid,
                    economy.ledger().toResult(posted, TransactionType.MARKET_BUYBACK, paid)));
        });
    }

    private record Done<T>(MarketResult<T> result, List<MarketEvent> events) {}

    @FunctionalInterface
    private interface MarketWork<T> {
        Done<T> run(Tx tx) throws SQLException;
    }

    @FunctionalInterface
    private interface DepositWork<T> {
        Done<T> run(Tx tx, UUID handoffId) throws SQLException;
    }

    private <T> CompletableFuture<MarketResult<T>> write(String operation, MarketWork<T> work) {
        return db.write(operation, tx -> {
            Done<T> done = work.run(tx);
            if (done.result().status() != MarketStatus.SUCCESS) {
                tx.setRollbackOnly();
            }
            return done;
        }).handle((done, error) -> error == null ? fire(done) : failure(error));
    }

    /** Takes exactly {@code quantity} of {@code item}; work must decide rejection before writing anything. */
    private <T> CompletableFuture<MarketResult<T>> deposit(PlayerInventoryPort seller, String purpose, ItemKey item,
            long quantity, DepositWork<T> work) {
        DepositEffect<Done<T>> effect = (tx, handoffId, taken) -> {
            Done<T> done = takenExactly(taken, item, quantity) ? work.run(tx, handoffId) : fail(MarketStatus.ITEMS_MISSING);
            return new DepositDecision<>(done.result().status() == MarketStatus.SUCCESS, Optional.of(done));
        };
        return handoffs.depositFromPlayer(seller, purpose, List.of(new TakeRequest(item, quantity, OptionalInt.empty())),
                effect).handle((result, error) -> error == null ? fromDeposit(result) : failure(error));
    }

    private <T> MarketResult<T> fromDeposit(DepositResult<Done<T>> result) {
        return switch (result.status()) {
            case ACCEPTED -> fire(result.value().orElseThrow());
            case RETURNED_TO_INBOX -> result.value().map(Done::result)
                    .filter(rejected -> rejected.status() != MarketStatus.SUCCESS)
                    .orElse(MarketResult.of(MarketStatus.FAILED));
            case ITEMS_MISSING -> MarketResult.of(MarketStatus.ITEMS_MISSING);
            case TOO_MUCH_DATA -> MarketResult.of(MarketStatus.TOO_MUCH_DATA);
            case PLAYER_OFFLINE -> MarketResult.of(MarketStatus.INVALID);
            case IN_PROGRESS -> MarketResult.of(MarketStatus.IN_PROGRESS);
            case BUSY -> MarketResult.of(MarketStatus.BUSY);
            case UNAVAILABLE -> MarketResult.of(MarketStatus.UNAVAILABLE);
            case PERSIST_FAILED, FAILED -> MarketResult.of(MarketStatus.FAILED);
        };
    }

    private static boolean takenExactly(List<ItemLine> taken, ItemKey item, long quantity) {
        long total = 0;
        for (ItemLine line : taken) {
            if (!line.item().equals(item)) {
                return false;
            }
            total += line.quantity();
        }
        return total == quantity;
    }

    private <T> MarketResult<T> fire(Done<T> done) {
        for (MarketEvent event : done.events()) {
            try {
                events.accept(event);
            } catch (RuntimeException listenerError) {
                LOG.error("Market event listener failed for {}", event, listenerError);
            }
        }
        return done.result();
    }

    private static <T> MarketResult<T> failure(Throwable error) {
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof StorageRejectedException rejected) {
            return MarketResult.of(rejected.reason() == StorageRejectedException.Reason.BUSY
                    ? MarketStatus.BUSY : MarketStatus.UNAVAILABLE);
        }
        if (cause instanceof StorageException) {
            return MarketResult.of(MarketStatus.FAILED);
        }
        if (cause instanceof RuntimeException runtime) {
            throw runtime;
        }
        throw new CompletionException(cause);
    }

    private void publish(Tx tx, MarketChanges changes) {
        tx.afterCommit(() -> snapshot = snapshot.apply(changes));
    }

    private ListingRecord publishListing(Tx tx, UUID listingId) throws SQLException {
        ListingRecord listing = MarketRows.listing(tx.connection(), listingId).orElseThrow();
        publish(tx, new MarketChanges().listing(listing));
        return listing;
    }

    private BuyOrderRecord publishOrder(Tx tx, UUID orderId) throws SQLException {
        BuyOrderRecord order = MarketRows.order(tx.connection(), orderId).orElseThrow();
        publish(tx, new MarketChanges().order(order));
        return order;
    }

    private Done<ListingRecord> okListing(Tx tx, UUID listingId) throws SQLException {
        return ok(publishListing(tx, listingId));
    }

    private Done<ShopRecord> okShop(Tx tx, UUID shopId) throws SQLException {
        ShopRecord shop = MarketRows.shop(tx.connection(), shopId).orElseThrow();
        publish(tx, new MarketChanges().shop(shop));
        return ok(shop);
    }

    private <T> Done<T> replayed(Tx tx, LedgerRequest request, T current) throws SQLException {
        PostResult posted = economy.ledger().post(tx, request);
        if (posted instanceof PostResult.Rejected rejected) {
            return fail(ledgerStatus(rejected.status()));
        }
        return ok(current);
    }

    private static <T> Done<T> ok(T value, MarketEvent... events) {
        return new Done<>(MarketResult.success(value), List.of(events));
    }

    private static <T> Done<T> fail(MarketStatus status) {
        return new Done<>(MarketResult.of(status), List.of());
    }

    private static <T> Done<T> fail(MarketStatus status, T current) {
        return new Done<>(MarketResult.of(status, Optional.ofNullable(current)), List.of());
    }

    private static <T> CompletableFuture<MarketResult<T>> completed(MarketStatus status) {
        return CompletableFuture.completedFuture(MarketResult.of(status));
    }

    private static <T> CompletableFuture<MarketResult<T>> completed(MarketStatus status, T current) {
        return CompletableFuture.completedFuture(MarketResult.of(status, Optional.of(current)));
    }

    private MarketSettings settings() {
        return config.get().market();
    }

    private boolean isOneOff(ListingRecord listing, Optional<ShopRecord> shop) {
        return shop.isPresent() && shop.get().kind() == ShopKind.PLAYER
                && listing.bundleSize() == 1 && listing.buybackUnitPrice().isEmpty() && listing.stock().isPresent()
                && listing.stock().getAsLong() <= 1 && listing.totalSold() <= 1 - listing.stock().getAsLong()
                && singleStack.test(listing.item());
    }

    private long closeExhaustedOneOffs(Connection c, List<ShopRecord> shops) throws SQLException {
        Map<UUID, ShopRecord> byId = new HashMap<>();
        shops.forEach(shop -> byId.put(shop.shopId(), shop));
        long closed = 0;
        for (ListingRecord listing : MarketRows.activeListings(c)) {
            if (closeIfExhaustedOneOff(c, listing, Optional.ofNullable(byId.get(listing.shopId())))) {
                closed++;
            }
        }
        return closed;
    }

    private void closeIfExhaustedOneOff(Connection c, UUID listingId, Optional<ShopRecord> shop) throws SQLException {
        closeIfExhaustedOneOff(c, MarketRows.listing(c, listingId).orElseThrow(), shop);
    }

    private boolean closeIfExhaustedOneOff(Connection c, ListingRecord listing, Optional<ShopRecord> shop)
            throws SQLException {
        if (listing.stock().orElse(1) != 0 || !isOneOff(listing, shop)) {
            return false;
        }
        MarketRows.updateOne(c, "UPDATE listings SET state = 'REMOVED', revision = revision + 1 "
                + "WHERE listing_id = ? AND revision = ? AND state = 'ACTIVE' AND stock = 0", listing.listingId().toString(),
                listing.revision());
        return true;
    }

    private static ShopRecord requireShop(Connection c, UUID shopId) throws SQLException {
        return MarketRows.shop(c, shopId).orElseThrow(() -> new IllegalStateException("listing without shop " + shopId));
    }

    private static boolean ownsPlayerShop(Optional<ShopRecord> shop, UUID actor) {
        return shop.filter(s -> s.kind() == ShopKind.PLAYER && s.owner().equals(Optional.of(actor))).isPresent();
    }

    private static long slotLimit(ShopRecord shop, MarketSettings settings) {
        return (long) settings.baseSlots() + shop.extraSlots();
    }

    private static MarketStatus buybackProblem(ListingRecord listing, long expectedRevision, long expectedUnitPrice,
            long quantity, MarketSettings settings) {
        if (listing.state() != ListingState.ACTIVE || listing.revision() != expectedRevision
                || listing.buybackUnitPrice().isEmpty() || listing.buybackUnitPrice().getAsLong() != expectedUnitPrice) {
            return MarketStatus.STALE_TERMS;
        }
        if (buybackBeatsPrice(expectedUnitPrice, listing.price(), listing.bundleSize())) {
            return MarketStatus.INVALID;
        }
        long paid;
        try {
            paid = Money.multiply(expectedUnitPrice, quantity);
        } catch (ArithmeticException overflow) {
            return MarketStatus.LIMIT_EXCEEDED;
        }
        if (listing.buybackBudget().isPresent() && listing.buybackBudget().getAsLong() < paid) {
            return MarketStatus.BUDGET_EXHAUSTED;
        }
        if (listing.stock().isPresent() && listing.stock().getAsLong() > settings.maxListingStock() - quantity) {
            return MarketStatus.LIMIT_EXCEEDED;
        }
        return null;
    }

    /** True when selling a bought bundle back item by item would pay more than it cost; dividing cannot overflow. */
    private static boolean buybackBeatsPrice(long buybackUnitPrice, long price, long bundleSize) {
        return buybackUnitPrice > price / bundleSize;
    }

    private static MarketStatus quantityProblem(long quantity, MarketSettings settings) {
        if (quantity <= 0) {
            return MarketStatus.INVALID;
        }
        return quantity > settings.maxListingStock() ? MarketStatus.LIMIT_EXCEEDED : null;
    }

    private static MarketStatus priceProblem(long price, MarketSettings settings) {
        if (price <= 0) {
            return MarketStatus.INVALID;
        }
        return price > settings.maxUnitPrice() ? MarketStatus.LIMIT_EXCEEDED : null;
    }

    private static MarketStatus firstProblem(MarketStatus... problems) {
        for (MarketStatus problem : problems) {
            if (problem != null) {
                return problem;
            }
        }
        return null;
    }

    private Optional<String> shopName(String raw) {
        return cleanText(raw, Math.min(settings().maxShopNameLength(), SCHEMA_MAX_SHOP_NAME_LENGTH));
    }

    private static Optional<String> displayName(String raw) {
        return cleanText(raw, MAX_DISPLAY_NAME_LENGTH);
    }

    private static Optional<String> cleanText(String raw, int maxLength) {
        if (raw == null) {
            return Optional.empty();
        }
        String text = raw.strip();
        if (text.isEmpty() || text.length() > maxLength || text.indexOf('§') >= 0
                || text.chars().anyMatch(Character::isISOControl)) {
            return Optional.empty();
        }
        return Optional.of(text);
    }

    private static String reason(String text) {
        return text.length() <= MAX_REASON_LENGTH ? text : text.substring(0, MAX_REASON_LENGTH);
    }

    private static List<Posting> postings(Posting... postings) {
        List<Posting> nonZero = new ArrayList<>(postings.length);
        for (Posting posting : postings) {
            if (posting.delta() != 0) {
                nonZero.add(posting);
            }
        }
        return List.copyOf(nonZero);
    }

    private static MarketStatus ledgerStatus(TransactionResult.Status status) {
        return switch (status) {
            case INSUFFICIENT_FUNDS, ACCOUNT_NOT_FOUND -> MarketStatus.INSUFFICIENT_FUNDS;
            case LIMIT_EXCEEDED -> MarketStatus.LIMIT_EXCEEDED;
            case INVALID_AMOUNT, INVALID_REQUEST, IDEMPOTENCY_CONFLICT -> MarketStatus.INVALID;
            case BUSY -> MarketStatus.BUSY;
            case UNAVAILABLE -> MarketStatus.UNAVAILABLE;
            case SUCCESS, FAILED -> MarketStatus.FAILED;
        };
    }
}

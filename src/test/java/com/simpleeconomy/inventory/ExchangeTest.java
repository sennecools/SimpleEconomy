package com.simpleeconomy.inventory;

import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.api.TransactionType;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.economy.LedgerRequest;
import com.simpleeconomy.economy.LedgerVerifier;
import com.simpleeconomy.economy.PostResult;
import com.simpleeconomy.economy.Posting;
import com.simpleeconomy.economy.SystemAccounts;
import com.simpleeconomy.inventory.ExchangeResult.Cause;
import com.simpleeconomy.inventory.ExchangeResult.Outcome;
import com.simpleeconomy.inventory.FakeInventoryPort.Crash;
import com.simpleeconomy.inventory.FakeInventoryPort.TakeFailure;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.ReadWork;
import com.simpleeconomy.storage.StorageException;
import com.simpleeconomy.storage.StorageRejectedException;
import com.simpleeconomy.storage.Tx;
import com.simpleeconomy.storage.TxWork;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.RoundingMode;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExchangeTest {
    private static final ItemKey DIAMOND = new ItemKey("minecraft:diamond", "{count:1,id:\"minecraft:diamond\"}", 3955);
    private static final ItemKey SWORD = new ItemKey("minecraft:diamond_sword",
            "{components:{\"minecraft:custom_name\":'\"Ünïcode\"'},count:1,id:\"minecraft:diamond_sword\"}", 3955);
    private static final ItemKey GADGET = new ItemKey("othermod:gadget", "{count:1,id:\"othermod:gadget\",tag:{charge:42}}", 3955);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-28T12:00:00Z"), ZoneOffset.UTC);

    private static final String PREPARE = "handoff.exchange.prepare";
    private static final String ABORT = "handoff.exchange.abort";
    private static final String SETTLE = "handoff.exchange.settle";
    private static final String RESOLVE = "handoff.exchange.resolve";
    private static final String RETURN = "handoff.exchange.return";
    private static final String RECOVER = "handoff.recover";

    private static final long START_COINS = 1_000;
    private static final long FIRST_PAYS = 300;
    private static final long SECOND_PAYS = 100;
    private static final int ALWAYS = Integer.MAX_VALUE;

    @TempDir
    Path dir;
    private int worlds;

    private enum Fault { BUSY, UNAVAILABLE, THROW, REPORT_ERROR, CRASH_BEFORE, CRASH_AFTER, HOLD }

    private enum Offer {
        BOTH(true, true), FIRST_ONLY(true, false), SECOND_ONLY(false, true), COINS_ONLY(false, false);

        final boolean first;
        final boolean second;

        Offer(boolean first, boolean second) {
            this.first = first;
            this.second = second;
        }

        boolean gives(boolean firstSide) {
            return firstSide ? first : second;
        }
    }

    private enum Returning { FIRST_THEN_SECOND, SECOND_THEN_FIRST, FIRST_ONLY, SECOND_ONLY }

    /** Where the server dies, with the marker each file then holds if that side gives items. */
    private enum Point {
        BEFORE_PREPARE(false, false, false),
        AFTER_PREPARE(false, false, false),
        FIRST_TAKE_BEFORE_PERSIST(false, false, false),
        FIRST_TAKE_AFTER_PERSIST(true, false, false),
        SECOND_TAKE_BEFORE_PERSIST(true, false, false),
        SECOND_TAKE_AFTER_PERSIST(true, true, false),
        BEFORE_SETTLE(true, true, false),
        AFTER_SETTLE(true, true, true),
        SETTLE_REPORTED_ERROR(true, true, true),
        FIRST_CLEAR_MARKER(true, true, true),
        SECOND_CLEAR_MARKER(true, true, true),
        AFTER_CLEAN(true, true, true),
        FIRST_GIVE_BEFORE_PERSIST(true, true, true),
        FIRST_GIVE_AFTER_PERSIST(true, true, true),
        SECOND_GIVE_BEFORE_PERSIST(true, true, true),
        SECOND_GIVE_AFTER_PERSIST(true, true, true),
        AFTER_DELIVERY(true, true, true);

        final boolean firstOnDisk;
        final boolean secondOnDisk;
        final boolean traded;

        Point(boolean firstOnDisk, boolean secondOnDisk, boolean traded) {
            this.firstOnDisk = firstOnDisk;
            this.secondOnDisk = secondOnDisk;
            this.traded = traded;
        }

        boolean happensWith(Offer offer) {
            return switch (this) {
                case FIRST_TAKE_BEFORE_PERSIST, FIRST_TAKE_AFTER_PERSIST, FIRST_CLEAR_MARKER,
                        SECOND_GIVE_BEFORE_PERSIST, SECOND_GIVE_AFTER_PERSIST -> offer.first;
                case SECOND_TAKE_BEFORE_PERSIST, SECOND_TAKE_AFTER_PERSIST, SECOND_CLEAR_MARKER,
                        FIRST_GIVE_BEFORE_PERSIST, FIRST_GIVE_AFTER_PERSIST -> offer.second;
                default -> true;
            };
        }

        String journal(Offer offer, boolean firstSide) {
            if (traded) {
                return "COMMITTED";
            }
            return offer.gives(firstSide) && (firstSide ? firstOnDisk : secondOnDisk) ? "RETURNED_TO_INBOX" : "ABORTED";
        }
    }

    /** Runs the real storage and fails around it, so a commit can happen and still be reported as an error. */
    private static final class FaultyStorage implements HandoffService.Storage {
        private record Plan(Fault fault, AtomicInteger left) {}

        private final DbExecutor db;
        private final Map<String, Plan> plans = new ConcurrentHashMap<>();
        private final BlockingQueue<Runnable> held = new LinkedBlockingQueue<>();
        final CountDownLatch crashed = new CountDownLatch(1);

        FaultyStorage(DbExecutor db) {
            this.db = db;
        }

        void plan(String operation, Fault fault, int times) {
            plans.put(operation, new Plan(fault, new AtomicInteger(times)));
        }

        Runnable held() throws InterruptedException {
            Runnable release = held.poll(10, TimeUnit.SECONDS);
            assertNotNull(release, "nothing was held");
            return release;
        }

        @Override
        public <T> CompletableFuture<T> write(String operation, TxWork<T> work) {
            return run(operation, () -> db.write(operation, work));
        }

        @Override
        public <T> CompletableFuture<T> read(String operation, ReadWork<T> work) {
            return run(operation, () -> db.read(operation, work));
        }

        private <T> CompletableFuture<T> run(String operation, Supplier<CompletableFuture<T>> real) {
            Plan plan = plans.get(operation);
            if (plan == null || plan.left().getAndDecrement() <= 0) {
                return real.get();
            }
            return switch (plan.fault()) {
                case BUSY -> CompletableFuture.failedFuture(
                        new StorageRejectedException(StorageRejectedException.Reason.BUSY, "test queue full"));
                case UNAVAILABLE -> CompletableFuture.failedFuture(
                        new StorageRejectedException(StorageRejectedException.Reason.UNAVAILABLE, "test storage closed"));
                case THROW -> throw new IllegalStateException("test storage threw");
                case REPORT_ERROR -> real.get().thenCompose(v -> CompletableFuture.failedFuture(new StorageException("test disk I/O error")));
                case CRASH_BEFORE -> {
                    crashed.countDown();
                    yield new CompletableFuture<>();
                }
                case CRASH_AFTER -> real.get().thenCompose(v -> {
                    crashed.countDown();
                    return new CompletableFuture<>();
                });
                case HOLD -> {
                    CompletableFuture<T> out = new CompletableFuture<>();
                    held.add(() -> real.get().whenComplete((value, error) -> {
                        if (error == null) {
                            out.complete(value);
                        } else {
                            out.completeExceptionally(error);
                        }
                    }));
                    yield out;
                }
            };
        }
    }

    /** Coins as SPEC 4.3 describes them: full amounts tested twice, one netted posting. */
    private static class Coins implements ExchangeWork<String> {
        private final World world;
        private final long firstPays;
        private final long secondPays;
        private final long taxBps;
        final AtomicInteger checks = new AtomicInteger();
        final AtomicInteger settles = new AtomicInteger();

        Coins(World world, long firstPays, long secondPays, long taxBps) {
            this.world = world;
            this.firstPays = firstPays;
            this.secondPays = secondPays;
            this.taxBps = taxBps;
        }

        @Override
        public Optional<String> check(Tx tx) throws SQLException {
            checks.incrementAndGet();
            return refusal(tx);
        }

        @Override
        public Optional<String> settle(Tx tx) throws SQLException {
            settles.incrementAndGet();
            Optional<String> refusal = refusal(tx);
            long tax = tax(firstPays) + tax(secondPays);
            if (refusal.isPresent() || firstDelta() == 0 && secondDelta() == 0 && tax == 0) {
                return refusal;
            }
            PostResult result = world.economy.ledger().post(tx, new LedgerRequest(TransactionType.TRADE, "trade:" + world.exchangeId, "trade",
                    Optional.empty(), List.of(new Posting(world.first, firstDelta()), new Posting(world.second, secondDelta()),
                    new Posting(SystemAccounts.SINK, tax))));
            return result instanceof PostResult.Rejected rejected ? Optional.of(rejected.status().name()) : Optional.empty();
        }

        private Optional<String> refusal(Tx tx) throws SQLException {
            long first = world.economy.ledger().balance(tx, world.first);
            long second = world.economy.ledger().balance(tx, world.second);
            if (first < firstPays || second < secondPays) {
                return Optional.of("FUNDS");
            }
            long limit = EconomyConfig.defaults().accounts().maxBalance();
            boolean over = firstDelta() > 0 && first + firstDelta() > limit || secondDelta() > 0 && second + secondDelta() > limit;
            return over ? Optional.of("LIMIT") : Optional.empty();
        }

        private long firstDelta() {
            return secondPays - tax(secondPays) - firstPays;
        }

        private long secondDelta() {
            return firstPays - tax(firstPays) - secondPays;
        }

        private long tax(long amount) {
            return Money.basisPoints(amount, taxBps, RoundingMode.FLOOR);
        }
    }

    /** Two players, their files and one database. Closing it recovers everything and checks that nothing was lost or doubled. */
    private final class World implements AutoCloseable {
        final Path file = dir.resolve("world-" + worlds++).resolve("economy.sqlite");
        final UUID first = UUID.randomUUID();
        final UUID second = UUID.randomUUID();
        final UUID exchangeId = UUID.randomUUID();
        final AtomicInteger gates = new AtomicInteger();
        final Offer offer;
        FakeInventoryPort firstPort = new FakeInventoryPort(first);
        FakeInventoryPort secondPort = new FakeInventoryPort(second);
        Supplier<Boolean> gate = () -> true;
        DbExecutor db;
        FaultyStorage storage;
        EconomyService economy;
        HandoffService handoffs;
        Coins coins = new Coins(this, FIRST_PAYS, SECOND_PAYS, 0);
        final List<InboxEvent> inboxEvents = new ArrayList<>();
        private long totalCoins;

        World(Offer offer) throws Exception {
            this.offer = offer;
            firstPort.put(DIAMOND, 8);
            firstPort.put(SWORD, 1);
            secondPort.put(GADGET, 9);
            start();
            account(first, START_COINS);
            account(second, START_COINS);
        }

        private void start() throws StorageException {
            db = DbExecutor.open(file, EconomyConfig.defaults().storage(), Runnable::run, CLOCK);
            storage = new FaultyStorage(db);
            economy = new EconomyService(db, EconomyConfig::defaults, CLOCK);
            economy.start();
            handoffs = new HandoffService(storage, Runnable::run, CLOCK, inboxEvents::add);
        }

        void account(UUID id, long amount) throws Exception {
            db.writeBlocking("test.account", tx -> {
                economy.ledger().ensureAccount(tx, id, Optional.empty());
                return null;
            });
            fund(id, amount);
        }

        void fund(UUID id, long amount) throws Exception {
            assertEquals(TransactionResult.Status.SUCCESS, await(economy.adminAdd(Optional.empty(), id, amount, UUID.randomUUID())).status());
            totalCoins += id.equals(first) || id.equals(second) ? amount : 0;
        }

        void restart() throws StorageException {
            db.close();
            firstPort = firstPort.restartFromDisk();
            secondPort = secondPort.restartFromDisk();
            start();
        }

        List<TakeRequest> firstTakes() {
            return offer.first ? List.of(take(DIAMOND, 3), take(DIAMOND, 2), take(SWORD, 1)) : List.of();
        }

        List<TakeRequest> secondTakes() {
            return offer.second ? List.of(take(GADGET, 7)) : List.of();
        }

        CompletableFuture<ExchangeResult<String>> exchange(ExchangeWork<String> work) {
            return handoffs.exchange(exchangeId, new ExchangeSide(firstPort, firstTakes()), new ExchangeSide(secondPort, secondTakes()), () -> {
                gates.incrementAndGet();
                return gate.get();
            }, work);
        }

        ExchangeResult<String> run(ExchangeWork<String> work) throws Exception {
            return await(exchange(work));
        }

        ExchangeResult<String> run() throws Exception {
            return run(coins);
        }

        RecoveryReport recover(boolean firstSide) throws Exception {
            return await(handoffs.recover(firstSide ? firstPort : secondPort));
        }

        List<String> rows(String sql, Object... args) throws StorageException {
            return db.readBlocking("test.rows", c -> {
                List<String> rows = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    for (int i = 0; i < args.length; i++) {
                        ps.setObject(i + 1, args[i] instanceof UUID id ? id.toString() : args[i]);
                    }
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            rows.add(rs.getString(1));
                        }
                    }
                }
                return rows;
            });
        }

        long number(String sql, Object... args) throws StorageException {
            return Long.parseLong(rows(sql, args).get(0));
        }

        List<String> journals() throws StorageException {
            List<String> states = new ArrayList<>();
            for (UUID id : List.of(first, second)) {
                states.addAll(rows("SELECT state FROM handoff_journal WHERE account_id = ? AND purpose = ?", id, "trade:" + exchangeId));
            }
            return states;
        }

        long balance(UUID id) throws StorageException {
            return number("SELECT balance FROM accounts WHERE account_id = ?", id);
        }

        long inbox(UUID id, ItemKey item) throws StorageException {
            return number("SELECT COALESCE(SUM(quantity), 0) FROM inbox_items WHERE account_id = ? AND item_snbt = ? AND state = 'AVAILABLE'",
                    id, item.snbt());
        }

        /** Items that are neither in a file nor free in the inbox, but that an open journal will still hand to their owner. */
        long inTransit(FakeInventoryPort port, ItemKey item) throws StorageException {
            Set<UUID> markers = new TreeSet<>();
            port.markers().forEach(m -> markers.add(m.handoffId()));
            long units = 0;
            for (String row : rows("SELECT handoff_id || '|' || direction || '|' || payload FROM handoff_journal "
                    + "WHERE account_id = ? AND state = 'PREPARED'", port.playerId())) {
                String[] parts = row.split("\\|", 3);
                boolean marked = markers.contains(UUID.fromString(parts[0]));
                if (marked == parts[1].equals("FROM_PLAYER")) {
                    units += JournalCodec.readPayload(parts[2]).stream().filter(l -> l.line().item().equals(item))
                            .mapToLong(l -> l.line().quantity()).sum();
                }
            }
            return units;
        }

        long owned(boolean firstSide, ItemKey item) throws StorageException {
            FakeInventoryPort port = firstSide ? firstPort : secondPort;
            return port.count(item) + inbox(port.playerId(), item) + inTransit(port, item);
        }

        void assertConserved() throws StorageException {
            assertEquals(8, owned(true, DIAMOND) + owned(false, DIAMOND), "diamonds");
            assertEquals(1, owned(true, SWORD) + owned(false, SWORD), "swords");
            assertEquals(9, owned(true, GADGET) + owned(false, GADGET), "gadgets");
            assertEquals(totalCoins, balance(first) + balance(second) + balance(SystemAccounts.SINK), "coins");
            assertEquals(List.of(), db.readBlocking("test.verify", LedgerVerifier::verify));
        }

        void assertOwners(boolean traded) throws StorageException {
            long diamonds = traded && offer.first ? 5 : 0;
            long swords = traded && offer.first ? 1 : 0;
            long gadgets = traded && offer.second ? 7 : 0;
            assertEquals(List.of(8 - diamonds, 1 - swords, gadgets),
                    List.of(owned(true, DIAMOND), owned(true, SWORD), owned(true, GADGET)), "items of the first player");
            assertEquals(List.of(diamonds, swords, 9 - gadgets),
                    List.of(owned(false, DIAMOND), owned(false, SWORD), owned(false, GADGET)), "items of the second player");
            assertEquals(traded ? START_COINS - FIRST_PAYS + SECOND_PAYS : START_COINS, balance(first), "coins of the first player");
            assertEquals(traded ? START_COINS + FIRST_PAYS - SECOND_PAYS : START_COINS, balance(second), "coins of the second player");
            assertEquals(traded ? 1 : 0, number("SELECT COUNT(*) FROM ledger_tx WHERE type = 'TRADE'"));
        }

        /** An older jar reads these columns with valueOf. The exchange itself needs no schema of its own; version 4 is for the games. */
        void assertOldJarCanRead() throws StorageException {
            assertTrue(Set.of("TO_PLAYER", "FROM_PLAYER").containsAll(rows("SELECT DISTINCT direction FROM handoff_journal")));
            assertTrue(Set.of("PREPARED", "COMMITTED", "ABORTED", "RETURNED_TO_INBOX").containsAll(rows("SELECT DISTINCT state FROM handoff_journal")));
            assertTrue(Set.of("MARKET_PURCHASE", "BUY_ORDER_FILL", "LISTING_REMOVED", "LISTING_WITHDRAW", "HANDOFF_RETURN", "LEGACY_IMPORT", "ADMIN")
                    .containsAll(rows("SELECT DISTINCT source FROM inbox_items")));
            assertTrue(Set.of("AVAILABLE", "RESERVED", "CLAIMED").containsAll(rows("SELECT DISTINCT state FROM inbox_items")));
            assertEquals(4, number("SELECT MAX(version) FROM schema_migrations"));
        }

        void recoverEverything() throws Exception {
            storage.plans.clear();
            firstPort.heal();
            secondPort.heal();
            recover(true);
            recover(false);
            assertEquals(List.of(), firstPort.markers());
            assertEquals(List.of(), secondPort.markers());
            assertEquals(0, number("SELECT COUNT(*) FROM handoff_journal WHERE state = 'PREPARED'"));
            assertEquals(new RecoveryReport(0, 0, 0, 0), recover(true));
            assertEquals(new RecoveryReport(0, 0, 0, 0), recover(false));
        }

        @Override
        public void close() throws Exception {
            try {
                assertConserved();
                assertOldJarCanRead();
                recoverEverything();
                assertConserved();
            } finally {
                db.close();
            }
        }
    }

    private static TakeRequest take(ItemKey item, long quantity) {
        return new TakeRequest(item, quantity, OptionalInt.empty());
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    private static void awaitCrash(CountDownLatch crashed) throws InterruptedException {
        assertTrue(crashed.await(10, TimeUnit.SECONDS), "the crash point was not reached");
    }

    private static ExchangeWork<String> settling(World world, ExchangeSettle settle) {
        return new ExchangeWork<>() {
            @Override
            public Optional<String> check(Tx tx) throws SQLException {
                return world.coins.check(tx);
            }

            @Override
            public Optional<String> settle(Tx tx) throws SQLException {
                return settle.run(tx);
            }
        };
    }

    @FunctionalInterface
    private interface ExchangeSettle {
        Optional<String> run(Tx tx) throws SQLException;
    }

    private static void assertResult(ExchangeResult<String> result, Outcome outcome, Cause cause, boolean deliverNow, int firstRows, int secondRows) {
        assertEquals(outcome, result.outcome());
        assertEquals(cause, result.cause());
        assertEquals(deliverNow, result.deliverNow());
        assertEquals(firstRows, result.firstInbox().size(), "inbox rows of the first player");
        assertEquals(secondRows, result.secondInbox().size(), "inbox rows of the second player");
    }

    private static void assertRowsBelongTo(World world, ExchangeResult<String> result) throws StorageException {
        for (boolean firstSide : List.of(true, false)) {
            List<String> stored = world.rows("SELECT inbox_id FROM inbox_items WHERE account_id = ? ORDER BY rowid", firstSide ? world.first : world.second);
            assertEquals(stored, (firstSide ? result.firstInbox() : result.secondInbox()).stream().map(UUID::toString).toList());
        }
    }

    private static int returnedRows(Offer offer, boolean firstSide) {
        return !offer.gives(firstSide) ? 0 : firstSide ? 3 : 1;
    }

    private static String returnedState(Offer offer, boolean firstSide) {
        return offer.gives(firstSide) ? "RETURNED_TO_INBOX" : "ABORTED";
    }

    private static void assertReturned(World world, ExchangeResult<String> result, Cause cause, boolean deliverNow) throws StorageException {
        Offer offer = world.offer;
        assertResult(result, Outcome.RETURNED, cause, deliverNow, returnedRows(offer, true), returnedRows(offer, false));
        assertRowsBelongTo(world, result);
        assertEquals(List.of(returnedState(offer, true), returnedState(offer, false)), world.journals());
        world.assertOwners(false);
    }

    private static void assertNothingMoved(World world, ExchangeResult<String> result, Cause cause, List<String> journals) throws StorageException {
        assertResult(result, Outcome.NOTHING_MOVED, cause, false, 0, 0);
        assertEquals(journals, world.journals());
        assertEquals(0, world.number("SELECT COUNT(*) FROM inbox_items"));
        assertEquals(List.of(), world.firstPort.markers());
        assertEquals(List.of(), world.secondPort.markers());
        assertEquals(8, world.firstPort.count(DIAMOND));
        world.assertOwners(false);
    }

    @ParameterizedTest
    @EnumSource(Offer.class)
    void acceptedExchangeSwapsItemsAndCoinsOnce(Offer offer) throws Exception {
        try (World world = new World(offer)) {
            ExchangeResult<String> result = world.run();
            assertResult(result, Outcome.DONE, Cause.NONE, true, offer.second ? 1 : 0, offer.first ? 2 : 0);
            assertEquals(Optional.empty(), result.rejection());
            assertRowsBelongTo(world, result);
            assertEquals(List.of("COMMITTED", "COMMITTED"), world.journals());
            assertEquals(1, world.gates.get());
            assertEquals(1, world.coins.settles.get());
            assertEquals(List.of(), world.firstPort.markers());
            assertEquals(List.of(), world.secondPort.markers());
            world.assertOwners(true);
            for (String ref : world.rows("SELECT source || ' ' || source_ref FROM inbox_items")) {
                assertEquals("HANDOFF_RETURN trade:" + world.exchangeId, ref);
            }
            for (boolean firstSide : List.of(true, false)) {
                List<JournalCodec.Line> payload = JournalCodec.readPayload(world.rows(
                        "SELECT payload FROM handoff_journal WHERE account_id = ?", firstSide ? world.first : world.second).get(0));
                assertEquals(returnedRows(offer, firstSide), payload.size());
            }
        }
    }

    @Test
    void anEmptySideHasAnEmptyJournal() throws Exception {
        try (World world = new World(Offer.COINS_ONLY)) {
            world.run();
            assertEquals(List.of("[]", "[]"), world.rows("SELECT payload FROM handoff_journal"));
        }
    }

    @Test
    void equalItemsArriveAsOneRowAndCanBeClaimed() throws Exception {
        try (World world = new World(Offer.BOTH)) {
            ExchangeResult<String> result = world.run();
            assertEquals(List.of("5", "1"), world.rows("SELECT quantity FROM inbox_items WHERE account_id = ? ORDER BY rowid", world.second));
            assertEquals(List.of(new InboxEvent.ItemsAdded(world.first, 1, InboxSource.HANDOFF_RETURN),
                    new InboxEvent.ItemsAdded(world.second, 2, InboxSource.HANDOFF_RETURN)), world.inboxEvents);
            assertEquals(ClaimResult.Status.CLAIMED, await(world.handoffs.claim(world.secondPort, result.secondInbox())).status());
            assertEquals(5, world.secondPort.count(DIAMOND));
            assertEquals(1, world.secondPort.count(SWORD));
        }
    }

    @ParameterizedTest
    @EnumSource(Point.class)
    void crashIsRecoveredForEachPlayerAlone(Point point) throws Exception {
        for (Offer offer : Offer.values()) {
            if (!point.happensWith(offer)) {
                continue;
            }
            for (Returning returning : Returning.values()) {
                try (World world = new World(offer)) {
                    crashAt(world, point);
                    world.restart();
                    recoverAndCheck(world, point, returning);
                } catch (AssertionError e) {
                    throw new AssertionError(point + ", " + offer + ", " + returning + ": " + e.getMessage(), e);
                }
            }
        }
    }

    private static void crashAt(World world, Point point) throws Exception {
        FakeInventoryPort first = world.firstPort;
        FakeInventoryPort second = world.secondPort;
        switch (point) {
            case BEFORE_PREPARE -> crashInStorage(world, PREPARE, Fault.CRASH_BEFORE);
            case AFTER_PREPARE -> crashInStorage(world, PREPARE, Fault.CRASH_AFTER);
            case BEFORE_SETTLE -> crashInStorage(world, SETTLE, Fault.CRASH_BEFORE);
            case AFTER_SETTLE -> crashInStorage(world, SETTLE, Fault.CRASH_AFTER);
            case FIRST_TAKE_BEFORE_PERSIST -> crashInExchange(world, first, Crash.TAKE_BEFORE_PERSIST);
            case FIRST_TAKE_AFTER_PERSIST -> crashInExchange(world, first, Crash.TAKE_AFTER_PERSIST);
            case SECOND_TAKE_BEFORE_PERSIST -> crashInExchange(world, second, Crash.TAKE_BEFORE_PERSIST);
            case SECOND_TAKE_AFTER_PERSIST -> crashInExchange(world, second, Crash.TAKE_AFTER_PERSIST);
            case FIRST_CLEAR_MARKER -> crashInExchange(world, first, Crash.CLEAR_MARKER);
            case SECOND_CLEAR_MARKER -> crashInExchange(world, second, Crash.CLEAR_MARKER);
            case SETTLE_REPORTED_ERROR -> {
                world.storage.plan(SETTLE, Fault.REPORT_ERROR, 1);
                assertEquals(Outcome.DONE, world.run().outcome());
            }
            case AFTER_CLEAN -> assertEquals(Outcome.DONE, world.run().outcome());
            case FIRST_GIVE_BEFORE_PERSIST -> crashInDelivery(world, first, Crash.GIVE_BEFORE_PERSIST);
            case FIRST_GIVE_AFTER_PERSIST -> crashInDelivery(world, first, Crash.GIVE_AFTER_PERSIST);
            case SECOND_GIVE_BEFORE_PERSIST -> crashInDelivery(world, second, Crash.GIVE_BEFORE_PERSIST);
            case SECOND_GIVE_AFTER_PERSIST -> crashInDelivery(world, second, Crash.GIVE_AFTER_PERSIST);
            case AFTER_DELIVERY -> {
                ExchangeResult<String> result = world.run();
                await(world.handoffs.claim(first, result.firstInbox()));
                await(world.handoffs.claim(second, result.secondInbox()));
            }
        }
    }

    private static void crashInStorage(World world, String operation, Fault fault) throws Exception {
        world.storage.plan(operation, fault, ALWAYS);
        CompletableFuture<ExchangeResult<String>> result = world.exchange(world.coins);
        awaitCrash(world.storage.crashed);
        assertFalse(result.isDone());
    }

    private static void crashInExchange(World world, FakeInventoryPort port, Crash crash) throws Exception {
        port.crash = crash;
        CompletableFuture<ExchangeResult<String>> result = world.exchange(world.coins);
        awaitCrash(port.crashed);
        assertFalse(result.isDone());
    }

    private static void crashInDelivery(World world, FakeInventoryPort port, Crash crash) throws Exception {
        ExchangeResult<String> result = world.run();
        assertTrue(result.deliverNow());
        port.crash = crash;
        world.handoffs.claim(port, port == world.firstPort ? result.firstInbox() : result.secondInbox());
        awaitCrash(port.crashed);
    }

    private static void recoverAndCheck(World world, Point point, Returning returning) throws Exception {
        world.assertConserved();
        List<Boolean> order = switch (returning) {
            case FIRST_THEN_SECOND -> List.of(true, false);
            case SECOND_THEN_FIRST -> List.of(false, true);
            case FIRST_ONLY -> List.of(true);
            case SECOND_ONLY -> List.of(false);
        };
        for (boolean firstSide : order) {
            world.recover(firstSide);
            world.assertConserved();
            assertEquals(new RecoveryReport(0, 0, 0, 0), world.recover(firstSide));
        }
        world.assertOwners(point.traded);
        if (point == Point.BEFORE_PREPARE) {
            assertEquals(List.of(), world.journals());
            return;
        }
        List<String> states = world.journals();
        assertEquals(2, states.size());
        for (boolean firstSide : order) {
            assertEquals(point.journal(world.offer, firstSide), states.get(firstSide ? 0 : 1));
        }
        // Recovery clears markers only in memory, so another crash loads them again.
        world.restart();
        for (boolean firstSide : order) {
            RecoveryReport again = world.recover(firstSide);
            assertEquals(new RecoveryReport(0, 0, 0, again.markersCleared()), again);
        }
        world.assertOwners(point.traded);
    }

    @Test
    void rejectedOrFailingCheckWritesNothing() throws Exception {
        try (World world = new World(Offer.BOTH)) {
            world.coins = new Coins(world, START_COINS + 1, 0, 0);
            ExchangeResult<String> result = world.run();
            assertNothingMoved(world, result, Cause.REJECTED, List.of());
            assertEquals(Optional.of("FUNDS"), result.rejection());
            assertEquals(0, world.gates.get());
        }
        for (boolean rollbackOnly : List.of(true, false)) {
            try (World world = new World(Offer.BOTH)) {
                ExchangeResult<String> result = world.run(new ExchangeWork<>() {
                    @Override
                    public Optional<String> check(Tx tx) throws SQLException {
                        if (!rollbackOnly) {
                            throw new SQLException("boom");
                        }
                        tx.setRollbackOnly();
                        return Optional.empty();
                    }

                    @Override
                    public Optional<String> settle(Tx tx) {
                        throw new AssertionError("settle without a check");
                    }
                });
                assertNothingMoved(world, result, Cause.FAILED, List.of());
                assertEquals(0, world.gates.get());
            }
        }
    }

    @Test
    void prepareWithoutASureCommitNeverTakes() throws Exception {
        for (Map.Entry<Fault, Cause> failure : Map.of(Fault.BUSY, Cause.BUSY, Fault.UNAVAILABLE, Cause.UNAVAILABLE, Fault.THROW, Cause.FAILED).entrySet()) {
            try (World world = new World(Offer.BOTH)) {
                world.storage.plan(PREPARE, failure.getKey(), ALWAYS);
                assertNothingMoved(world, world.run(), failure.getValue(), List.of());
                assertEquals(0, world.gates.get());
            }
        }
        try (World world = new World(Offer.BOTH)) {
            world.storage.plan(PREPARE, Fault.REPORT_ERROR, 1);
            assertNothingMoved(world, world.run(), Cause.FAILED, List.of("ABORTED", "ABORTED"));
            assertEquals(0, world.gates.get());
        }
        try (World world = new World(Offer.BOTH)) {
            world.storage.plan(PREPARE, Fault.REPORT_ERROR, 1);
            world.storage.plan(ABORT, Fault.UNAVAILABLE, ALWAYS);
            assertNothingMoved(world, world.run(), Cause.FAILED, List.of("PREPARED", "PREPARED"));
            world.recoverEverything();
            assertEquals(List.of("ABORTED", "ABORTED"), world.journals());
        }
    }

    @Test
    void closedStorageMovesNothing() throws Exception {
        World world = new World(Offer.BOTH);
        world.db.close();
        assertResult(world.run(), Outcome.NOTHING_MOVED, Cause.UNAVAILABLE, false, 0, 0);
        assertEquals(8, world.firstPort.count(DIAMOND));
        world.restart();
        world.close();
    }

    @Test
    void aClosedGateMovesNothing() throws Exception {
        try (World world = new World(Offer.BOTH)) {
            world.gate = () -> false;
            assertNothingMoved(world, world.run(), Cause.GATE, List.of("ABORTED", "ABORTED"));
            assertEquals(1, world.gates.get());
        }
        try (World world = new World(Offer.BOTH)) {
            world.gate = () -> {
                throw new IllegalStateException("gate failed");
            };
            assertNothingMoved(world, world.run(), Cause.FAILED, List.of("ABORTED", "ABORTED"));
        }
        for (boolean firstSide : List.of(true, false)) {
            try (World world = new World(Offer.BOTH)) {
                (firstSide ? world.firstPort : world.secondPort).online = false;
                assertNothingMoved(world, world.run(), Cause.GATE, List.of("ABORTED", "ABORTED"));
                assertEquals(0, world.gates.get());
            }
        }
    }

    @Test
    void oversizedOffersAreRefusedBeforeAnythingIsWritten() throws Exception {
        ItemKey largest = new ItemKey("minecraft:paper", "x".repeat(ItemDataLimits.MAX_ITEM_BYTES), 3955);
        ItemKey tooLarge = new ItemKey("minecraft:paper", "x".repeat(ItemDataLimits.MAX_ITEM_BYTES + 1), 3955);
        List<TakeRequest> fullSide = List.of(take(largest, 1), take(largest, 1), take(largest, 1), take(largest, 1));
        List<TakeRequest> overfullSide = List.of(take(largest, 1), take(largest, 1), take(largest, 1), take(largest, 1), take(largest, 1));
        try (World world = new World(Offer.BOTH)) {
            world.firstPort.put(largest, 5);
            world.firstPort.put(tooLarge, 1);
            world.secondPort.put(largest, 5);
            world.secondPort.put(tooLarge, 1);
            for (List<TakeRequest> oversized : List.of(List.of(take(tooLarge, 1)), overfullSide)) {
                for (boolean firstSide : List.of(true, false)) {
                    List<TakeRequest> small = firstSide ? world.secondTakes() : world.firstTakes();
                    ExchangeResult<String> result = await(world.handoffs.exchange(UUID.randomUUID(),
                            new ExchangeSide(world.firstPort, firstSide ? oversized : small),
                            new ExchangeSide(world.secondPort, firstSide ? small : oversized), () -> {
                                throw new AssertionError("the gate must not be reached");
                            }, world.coins));
                    assertNothingMoved(world, result, Cause.GATE, List.of());
                    assertEquals(0, world.number("SELECT COUNT(*) FROM handoff_journal"));
                    assertEquals(5, world.firstPort.count(largest));
                    assertEquals(5, world.secondPort.count(largest));
                    assertEquals(1, world.firstPort.count(tooLarge));
                    assertEquals(1, world.secondPort.count(tooLarge));
                }
            }
            assertEquals(0, world.coins.checks.get());
            ExchangeResult<String> fits = await(world.handoffs.exchange(world.exchangeId, new ExchangeSide(world.firstPort, fullSide),
                    new ExchangeSide(world.secondPort, List.of()), () -> true, world.coins));
            assertResult(fits, Outcome.DONE, Cause.NONE, true, 0, 1);
            assertEquals(4, world.inbox(world.second, largest));
        }
    }

    @Test
    void aBusyPlayerBlocksTheExchangeAndTheOtherLockIsReleased() throws Exception {
        try (World world = new World(Offer.BOTH)) {
            UUID third = UUID.randomUUID();
            world.account(third, 1);
            FakeInventoryPort thirdPort = new FakeInventoryPort(third);
            world.storage.plan(SETTLE, Fault.HOLD, 1);
            CompletableFuture<ExchangeResult<String>> running = world.exchange(world.coins);
            Runnable release = world.storage.held();
            ExchangeResult<String> refused = await(world.handoffs.exchange(UUID.randomUUID(), new ExchangeSide(thirdPort, List.of()),
                    new ExchangeSide(world.secondPort, List.of()), () -> true, world.coins));
            assertResult(refused, Outcome.NOTHING_MOVED, Cause.IN_PROGRESS, false, 0, 0);
            assertEquals(ClaimResult.Status.NOTHING_TO_CLAIM, await(world.handoffs.claim(thirdPort, List.of())).status());
            release.run();
            assertEquals(Outcome.DONE, await(running).outcome());
            assertEquals(ClaimResult.Status.CLAIMED, await(world.handoffs.claim(world.secondPort, List.of())).status());
        }
    }

    @Test
    void nobodyExchangesWithThemselves() throws Exception {
        try (World world = new World(Offer.BOTH)) {
            ExchangeSide side = new ExchangeSide(world.firstPort, world.firstTakes());
            assertThrows(IllegalArgumentException.class, () -> world.handoffs.exchange(world.exchangeId, side, side, () -> true, world.coins));
        }
    }

    @Test
    void betweenTakeAndSettleNothingElseTouchesTheItems() throws Exception {
        try (World world = new World(Offer.BOTH)) {
            world.storage.plan(SETTLE, Fault.HOLD, 1);
            CompletableFuture<ExchangeResult<String>> running = world.exchange(world.coins);
            Runnable release = world.storage.held();
            for (boolean firstSide : List.of(true, false)) {
                FakeInventoryPort port = firstSide ? world.firstPort : world.secondPort;
                assertEquals(new RecoveryReport(0, 0, 0, 0), world.recover(firstSide));
                assertEquals(ClaimResult.Status.IN_PROGRESS, await(world.handoffs.claim(port, List.of())).status());
                assertEquals(1, port.markers().size());
                port.online = false;
            }
            assertEquals(List.of("PREPARED", "PREPARED"), world.journals());
            assertFalse(running.isDone());
            release.run();
            assertResult(await(running), Outcome.DONE, Cause.NONE, true, 1, 2);
            world.assertOwners(true);
        }
    }

    @Test
    void aFirstTakeThatFailsMovesNothing() throws Exception {
        for (Offer offer : List.of(Offer.BOTH, Offer.SECOND_ONLY)) {
            try (World world = new World(offer)) {
                (offer.first ? world.firstPort : world.secondPort).failPersist = true;
                assertNothingMoved(world, world.run(), Cause.PERSIST_FAILED, List.of("ABORTED", "ABORTED"));
                assertEquals(0, world.coins.settles.get());
            }
            try (World world = new World(offer)) {
                (offer.first ? world.firstPort : world.secondPort).takeFailure = TakeFailure.THROW_UNTAKEN;
                assertNothingMoved(world, world.run(), Cause.FAILED, List.of("ABORTED", "ABORTED"));
            }
        }
        try (World world = new World(Offer.BOTH)) {
            ExchangeResult<String> result = await(world.handoffs.exchange(world.exchangeId, new ExchangeSide(world.firstPort, List.of(take(DIAMOND, 9))),
                    new ExchangeSide(world.secondPort, world.secondTakes()), () -> true, world.coins));
            assertNothingMoved(world, result, Cause.ITEMS_MISSING, List.of("ABORTED", "ABORTED"));
        }
    }

    @Test
    void aSecondTakeThatFailsReturnsTheFirstOffer() throws Exception {
        for (Cause cause : List.of(Cause.PERSIST_FAILED, Cause.ITEMS_MISSING, Cause.FAILED)) {
            try (World world = new World(Offer.BOTH)) {
                List<TakeRequest> takes = cause == Cause.ITEMS_MISSING ? List.of(take(GADGET, 10)) : world.secondTakes();
                world.secondPort.failPersist = cause == Cause.PERSIST_FAILED;
                world.secondPort.takeFailure = cause == Cause.FAILED ? TakeFailure.THROW_UNTAKEN : TakeFailure.NONE;
                ExchangeResult<String> result = await(world.handoffs.exchange(world.exchangeId,
                        new ExchangeSide(world.firstPort, world.firstTakes()), new ExchangeSide(world.secondPort, takes), () -> true, world.coins));
                assertResult(result, Outcome.RETURNED, cause, true, 3, 0);
                assertRowsBelongTo(world, result);
                assertEquals(List.of("RETURNED_TO_INBOX", "ABORTED"), world.journals());
                assertEquals(9, world.secondPort.count(GADGET));
                assertEquals(0, world.coins.settles.get());
                assertEquals(List.of(), world.firstPort.markers());
                world.assertOwners(false);
            }
        }
    }

    @Test
    void aTakeThatThrowsAfterTakingIsReturnedFromTheLiveMarker() throws Exception {
        for (boolean firstSide : List.of(true, false)) {
            try (World world = new World(Offer.BOTH)) {
                (firstSide ? world.firstPort : world.secondPort).takeFailure = TakeFailure.THROW_TAKEN;
                ExchangeResult<String> result = world.run();
                assertResult(result, Outcome.RETURNED, Cause.FAILED, true, 3, firstSide ? 0 : 1);
                assertRowsBelongTo(world, result);
                assertEquals(List.of("RETURNED_TO_INBOX", firstSide ? "ABORTED" : "RETURNED_TO_INBOX"), world.journals());
                assertEquals(0, world.coins.settles.get());
                world.assertOwners(false);
            }
        }
    }

    @Test
    void unreadableMarkersAfterAFailedTakeLeaveEverythingToRecovery() throws Exception {
        for (boolean firstSide : List.of(true, false)) {
            try (World world = new World(Offer.BOTH)) {
                FakeInventoryPort port = firstSide ? world.firstPort : world.secondPort;
                port.takeFailure = TakeFailure.THROW_TAKEN;
                port.markersUnreadable = true;
                assertResult(world.run(), Outcome.UNRESOLVED, Cause.FAILED, false, 0, 0);
                assertEquals(List.of("PREPARED", "PREPARED"), world.journals());
                world.recoverEverything();
                assertEquals(List.of("RETURNED_TO_INBOX", firstSide ? "ABORTED" : "RETURNED_TO_INBOX"), world.journals());
                world.assertOwners(false);
            }
        }
    }

    @Test
    void anErrorFromAModAfterTakingReleasesBothPlayers() throws Exception {
        for (Error error : List.of(new NoClassDefFoundError("test/Missing"), new AssertionError("test"))) {
            for (boolean firstSide : List.of(true, false)) {
                try (World world = new World(Offer.BOTH)) {
                    (firstSide ? world.firstPort : world.secondPort).errorAfterTake = error;
                    assertResult(world.run(), Outcome.UNRESOLVED, Cause.FAILED, false, 0, 0);
                    assertEquals(0, world.coins.settles.get());
                    assertEquals(ClaimResult.Status.NOTHING_TO_CLAIM, await(world.handoffs.claim(world.firstPort, List.of())).status());
                    assertEquals(ClaimResult.Status.NOTHING_TO_CLAIM, await(world.handoffs.claim(world.secondPort, List.of())).status());
                    world.recoverEverything();
                    assertEquals(List.of("RETURNED_TO_INBOX", firstSide ? "ABORTED" : "RETURNED_TO_INBOX"), world.journals());
                    world.assertOwners(false);
                }
            }
        }
    }

    @Test
    void aMarkerThatThePortLeavesOutStillReturnsTheItems() throws Exception {
        try (World world = new World(Offer.BOTH)) {
            world.firstPort.hideMarkers = true;
            world.secondPort.hideMarkers = true;
            assertReturned(world, world.run(settling(world, tx -> {
                throw new SQLException("boom");
            })), Cause.FAILED, true);
            world.firstPort.hideMarkers = false;
            world.secondPort.hideMarkers = false;
        }
        try (World world = new World(Offer.BOTH)) {
            world.firstPort.hideMarkers = true;
            world.secondPort.failPersist = true;
            assertResult(world.run(), Outcome.RETURNED, Cause.PERSIST_FAILED, true, 3, 0);
            world.firstPort.hideMarkers = false;
            world.assertOwners(false);
        }
    }

    @ParameterizedTest
    @EnumSource(Offer.class)
    void aRejectedOrFailedSettleReturnsEverything(Offer offer) throws Exception {
        try (World world = new World(offer)) {
            ExchangeResult<String> result = world.run(settling(world, tx -> Optional.of("STALE")));
            assertReturned(world, result, Cause.REJECTED, true);
            assertEquals(Optional.of("STALE"), result.rejection());
            assertEquals(List.of(), world.firstPort.markers());
        }
        try (World world = new World(offer)) {
            assertReturned(world, world.run(settling(world, tx -> {
                world.coins.settle(tx);
                throw new SQLException("boom");
            })), Cause.FAILED, true);
        }
        try (World world = new World(offer)) {
            assertReturned(world, world.run(settling(world, tx -> {
                Optional<String> accepted = world.coins.settle(tx);
                tx.setRollbackOnly();
                return accepted;
            })), Cause.FAILED, true);
        }
        try (World world = new World(offer)) {
            assertReturned(world, world.run(settling(world, tx -> null)), Cause.FAILED, true);
        }
    }

    @ParameterizedTest
    @EnumSource(Offer.class)
    void aSettleThatNeverRanReturnsOrStaysUnresolved(Offer offer) throws Exception {
        for (Map.Entry<Fault, Cause> failure : Map.of(Fault.BUSY, Cause.BUSY, Fault.UNAVAILABLE, Cause.UNAVAILABLE, Fault.THROW, Cause.FAILED).entrySet()) {
            try (World world = new World(offer)) {
                world.storage.plan(SETTLE, failure.getKey(), ALWAYS);
                assertReturned(world, world.run(), failure.getValue(), true);
            }
            try (World world = new World(offer)) {
                world.storage.plan(SETTLE, failure.getKey(), ALWAYS);
                world.storage.plan(RETURN, failure.getKey(), ALWAYS);
                assertResult(world.run(), Outcome.UNRESOLVED, failure.getValue(), false, 0, 0);
                assertEquals(List.of("PREPARED", "PREPARED"), world.journals());
                assertEquals(offer.first ? 1 : 0, world.firstPort.markers().size());
                assertEquals(offer.second ? 1 : 0, world.secondPort.markers().size());
                world.recoverEverything();
                assertEquals(List.of(returnedState(offer, true), returnedState(offer, false)), world.journals());
                world.assertOwners(false);
            }
        }
    }

    @Test
    void aFullQueueIsRetriedFiveTimes() throws Exception {
        try (World world = new World(Offer.BOTH)) {
            world.storage.plan(PREPARE, Fault.BUSY, 5);
            world.storage.plan(SETTLE, Fault.BUSY, 5);
            assertResult(world.run(), Outcome.DONE, Cause.NONE, true, 1, 2);
            assertEquals(1, world.coins.settles.get());
            world.assertOwners(true);
        }
        try (World world = new World(Offer.BOTH)) {
            world.storage.plan(SETTLE, Fault.BUSY, 6);
            assertReturned(world, world.run(), Cause.BUSY, true);
        }
    }

    @ParameterizedTest
    @EnumSource(Offer.class)
    void aSettleThatCommitsAndReportsAnErrorIsDone(Offer offer) throws Exception {
        try (World world = new World(offer)) {
            world.storage.plan(SETTLE, Fault.REPORT_ERROR, 1);
            ExchangeResult<String> result = world.run();
            assertResult(result, Outcome.DONE, Cause.NONE, false, offer.second ? 1 : 0, offer.first ? 2 : 0);
            assertRowsBelongTo(world, result);
            assertEquals(List.of("COMMITTED", "COMMITTED"), world.journals());
            world.assertOwners(true);
            for (boolean firstSide : List.of(true, false)) {
                int kept = offer.gives(firstSide) ? 1 : 0;
                assertEquals(kept, (firstSide ? world.firstPort : world.secondPort).markers().size());
                assertEquals(new RecoveryReport(0, 0, 0, kept), world.recover(firstSide));
            }
            world.assertOwners(true);
        }
    }

    @ParameterizedTest
    @EnumSource(Offer.class)
    void aReturnThatCommitsAndReportsAnErrorIsReturned(Offer offer) throws Exception {
        try (World world = new World(offer)) {
            world.storage.plan(RETURN, Fault.REPORT_ERROR, 1);
            assertReturned(world, world.run(settling(world, tx -> {
                throw new SQLException("boom");
            })), Cause.FAILED, false);
            assertEquals(offer.first ? 1 : 0, world.firstPort.markers().size());
            assertEquals(offer.second ? 1 : 0, world.secondPort.markers().size());
            assertEquals(new RecoveryReport(0, 0, 0, offer.first ? 1 : 0), world.recover(true));
            world.assertOwners(false);
        }
        try (World world = new World(offer)) {
            world.storage.plan(SETTLE, Fault.REPORT_ERROR, 1);
            assertReturned(world, world.run(settling(world, tx -> Optional.of("STALE"))), Cause.FAILED, false);
        }
    }

    @ParameterizedTest
    @EnumSource(Offer.class)
    void unreadableJournalsAfterAnUnsureSettleAreLeftToRecovery(Offer offer) throws Exception {
        for (Fault read : List.of(Fault.REPORT_ERROR, Fault.UNAVAILABLE, Fault.THROW)) {
            for (boolean committed : List.of(true, false)) {
                try (World world = new World(offer)) {
                    world.storage.plan(SETTLE, committed ? Fault.REPORT_ERROR : Fault.UNAVAILABLE, 1);
                    world.storage.plan(RESOLVE, read, ALWAYS);
                    ExchangeResult<String> result = world.run();
                    assertEquals(Outcome.UNRESOLVED, result.outcome());
                    assertFalse(result.deliverNow());
                    assertEquals(offer.first ? 1 : 0, world.firstPort.markers().size());
                    world.assertConserved();
                    world.recoverEverything();
                    assertEquals(committed ? List.of("COMMITTED", "COMMITTED")
                            : List.of(returnedState(offer, true), returnedState(offer, false)), world.journals());
                    world.assertOwners(committed);
                }
            }
        }
    }

    @Test
    void aRecoveryThatReadItsMarkersEarlierDoesNotAbortAnUnresolvedExchange() throws Exception {
        try (World world = new World(Offer.BOTH)) {
            world.storage.plan(RECOVER, Fault.HOLD, 2);
            CompletableFuture<RecoveryReport> first = world.handoffs.recover(world.firstPort);
            CompletableFuture<RecoveryReport> second = world.handoffs.recover(world.secondPort);
            Runnable releaseFirst = world.storage.held();
            Runnable releaseSecond = world.storage.held();
            world.storage.plan(SETTLE, Fault.UNAVAILABLE, ALWAYS);
            world.storage.plan(RETURN, Fault.UNAVAILABLE, ALWAYS);
            assertEquals(Outcome.UNRESOLVED, world.run().outcome());
            releaseFirst.run();
            releaseSecond.run();
            assertEquals(new RecoveryReport(0, 0, 0, 0), await(first));
            assertEquals(new RecoveryReport(0, 0, 0, 0), await(second));
            assertEquals(List.of("PREPARED", "PREPARED"), world.journals());
            assertEquals(new RecoveryReport(0, 0, 1, 1), world.recover(true));
            assertEquals(new RecoveryReport(0, 0, 1, 1), world.recover(false));
            world.assertOwners(false);
        }
    }

    @Test
    void aMarkerThatCannotBeClearedDoesNotChangeTheOutcome() throws Exception {
        try (World world = new World(Offer.BOTH)) {
            world.firstPort.failClear = true;
            assertResult(world.run(), Outcome.DONE, Cause.NONE, true, 1, 2);
            assertEquals(1, world.firstPort.markers().size());
            assertEquals(List.of(), world.secondPort.markers());
            world.firstPort.failClear = false;
            assertEquals(new RecoveryReport(0, 0, 0, 1), world.recover(true));
            world.assertOwners(true);
        }
    }

    @Test
    void equalAmountsWithoutTaxPostNothing() throws Exception {
        try (World world = new World(Offer.FIRST_ONLY)) {
            world.coins = new Coins(world, 250, 250, 0);
            assertEquals(Outcome.DONE, world.run().outcome());
            assertEquals(START_COINS, world.balance(world.first));
            assertEquals(START_COINS, world.balance(world.second));
            assertEquals(0, world.number("SELECT COUNT(*) FROM ledger_tx WHERE type = 'TRADE'"));
        }
    }

    @Test
    void taxIsRoundedDownForEachAmount() throws Exception {
        try (World world = new World(Offer.COINS_ONLY)) {
            world.coins = new Coins(world, 199, 99, 100);
            assertEquals(Outcome.DONE, world.run().outcome());
            assertEquals(START_COINS - 199 + 99, world.balance(world.first));
            assertEquals(START_COINS - 99 + 198, world.balance(world.second));
            assertEquals(1, world.balance(SystemAccounts.SINK));
            assertEquals(1, world.number("SELECT COUNT(*) FROM ledger_tx WHERE type = 'TRADE'"));
        }
    }

    @Test
    void incomingCoinsCannotPayForTheTrade() throws Exception {
        try (World world = new World(Offer.BOTH)) {
            world.coins = new Coins(world, START_COINS + 1, START_COINS, 0);
            ExchangeResult<String> result = world.run();
            assertNothingMoved(world, result, Cause.REJECTED, List.of());
            assertEquals(Optional.of("FUNDS"), result.rejection());
        }
    }

    @Test
    void coinsThatAreGoneAtTheLastMomentReturnTheItems() throws Exception {
        try (World world = new World(Offer.BOTH)) {
            world.coins = new Coins(world, START_COINS, 0, 0);
            world.storage.plan(SETTLE, Fault.HOLD, 1);
            CompletableFuture<ExchangeResult<String>> running = world.exchange(world.coins);
            Runnable release = world.storage.held();
            assertEquals(TransactionResult.Status.SUCCESS, await(world.economy.withdraw(world.first, 1, "test", "test")).status());
            release.run();
            ExchangeResult<String> result = await(running);
            assertResult(result, Outcome.RETURNED, Cause.REJECTED, true, 3, 1);
            assertEquals(Optional.of("FUNDS"), result.rejection());
            assertEquals(START_COINS - 1, world.balance(world.first));
            assertEquals(START_COINS, world.balance(world.second));
        }
    }

    @Test
    void theBalanceLimitIsExact() throws Exception {
        long limit = EconomyConfig.defaults().accounts().maxBalance();
        for (long over : List.of(0L, 1L)) {
            try (World world = new World(Offer.BOTH)) {
                world.fund(world.second, limit - START_COINS - FIRST_PAYS + over);
                world.coins = new Coins(world, FIRST_PAYS, 0, 0);
                ExchangeResult<String> result = world.run();
                if (over == 0) {
                    assertEquals(Outcome.DONE, result.outcome());
                    assertEquals(limit, world.balance(world.second));
                } else {
                    assertResult(result, Outcome.NOTHING_MOVED, Cause.REJECTED, false, 0, 0);
                    assertEquals(Optional.of("LIMIT"), result.rejection());
                    assertEquals(List.of(), world.journals());
                }
            }
        }
    }
}

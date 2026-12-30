package com.simpleeconomy.inventory;

import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.config.StorageSettings;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.economy.LedgerVerifier;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HandoffServiceTest {
    private static final ItemKey DIAMOND = new ItemKey("minecraft:diamond", "{count:1,id:\"minecraft:diamond\"}", 3955);
    private static final ItemKey SWORD = new ItemKey("minecraft:diamond_sword",
            "{components:{\"minecraft:custom_name\":'{\"text\":\"Ünïcode \\\\\"Blade\\\\\"\"}',\"minecraft:enchantments\":{levels:{\"minecraft:sharpness\":5}}},count:1,id:\"minecraft:diamond_sword\"}",
            3955);
    private static final ItemKey MISSING_MOD = new ItemKey("othermod:gadget", "{count:1,id:\"othermod:gadget\",tag:{charge:42}}", 3700);

    @TempDir
    Path dir;

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-15T12:00:00Z"), ZoneOffset.UTC);
    private final List<InboxEvent> events = new CopyOnWriteArrayList<>();
    private final UUID player = UUID.randomUUID();
    private StorageSettings storage = EconomyConfig.defaults().storage();
    private Executor mainThread = Runnable::run;
    private DbExecutor db;
    private HandoffService handoffs;

    @BeforeEach
    void open() throws StorageException {
        start();
        EconomyService economy = new EconomyService(db, EconomyConfig::defaults, clock);
        economy.start();
        economy.ensureAccount(player, "Steve").join();
    }

    @AfterEach
    void close() throws StorageException {
        assertEquals(List.of(), db.readBlocking("test.verify", LedgerVerifier::verify));
        db.close();
    }

    private void start() throws StorageException {
        db = DbExecutor.open(dir.resolve("economy.sqlite"), storage, Runnable::run, clock);
        handoffs = new HandoffService(db, mainThread, clock, events::add);
    }

    private void restart() throws StorageException {
        db.close();
        start();
    }

    private UUID addInbox(ItemKey item, long quantity) throws StorageException {
        return db.writeBlocking("test.inbox", tx -> handoffs.addToInbox(tx, player, new ItemLine(item, quantity), InboxSource.ADMIN, "test"));
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    private long inboxUnits(ItemKey item) throws StorageException {
        return count("SELECT COALESCE(SUM(quantity), 0) FROM inbox_items WHERE account_id = ? AND item_snbt = ? AND state IN ('AVAILABLE','RESERVED')",
                player.toString(), item.snbt());
    }

    private long count(String sql, Object... args) throws StorageException {
        return db.readBlocking("test.count", c -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (int i = 0; i < args.length; i++) {
                    ps.setObject(i + 1, args[i]);
                }
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getLong(1);
                }
            }
        });
    }

    private List<String> journalStates() throws StorageException {
        return db.readBlocking("test.journal", c -> {
            List<String> states = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT state FROM handoff_journal ORDER BY created_at, rowid");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    states.add(rs.getString(1));
                }
            }
            return states;
        });
    }

    private static DepositEffect<String> accepting(AtomicInteger runs) {
        return (tx, id, taken) -> {
            runs.incrementAndGet();
            return new DepositDecision<>(true, Optional.of("ok"));
        };
    }

    @Test
    void addToInboxKeepsItemDataVerbatimAndIndefinitely() throws Exception {
        UUID sword = addInbox(SWORD, 1);
        UUID gadget = addInbox(MISSING_MOD, 3);
        List<InboxEntry> inbox = await(handoffs.inbox(player));
        assertEquals(List.of(sword, gadget), inbox.stream().map(InboxEntry::inboxId).toList());
        assertEquals(SWORD, inbox.get(0).item());
        assertEquals(MISSING_MOD, inbox.get(1).item());
        assertEquals(InboxState.AVAILABLE, inbox.get(1).state());
        assertEquals(List.of(new InboxEvent.ItemsAdded(player, 1, InboxSource.ADMIN),
                new InboxEvent.ItemsAdded(player, 1, InboxSource.ADMIN)), events);
    }

    @Test
    void claimAllDeliversEverythingAndPreservesComponents() throws Exception {
        addInbox(DIAMOND, 64);
        addInbox(SWORD, 1);
        FakeInventoryPort port = new FakeInventoryPort(player);
        ClaimResult result = await(handoffs.claim(port, List.of()));
        assertEquals(ClaimResult.Status.CLAIMED, result.status());
        assertEquals(List.of(new ItemLine(DIAMOND, 64), new ItemLine(SWORD, 1)), result.delivered());
        assertEquals(List.of(), result.remaining());
        assertEquals(64L, port.count(DIAMOND));
        assertEquals(1L, port.count(SWORD));
        assertEquals(List.of(), port.markers());
        assertEquals(0, await(handoffs.inbox(player)).size());
        assertEquals(2, count("SELECT COUNT(*) FROM inbox_items WHERE state = 'CLAIMED'"));
        assertEquals(List.of("COMMITTED"), journalStates());
    }

    @Test
    void claimSingleTakesOnlyTheRequestedRow() throws Exception {
        addInbox(DIAMOND, 5);
        UUID sword = addInbox(SWORD, 1);
        FakeInventoryPort port = new FakeInventoryPort(player);
        ClaimResult result = await(handoffs.claim(port, List.of(sword)));
        assertEquals(ClaimResult.Status.CLAIMED, result.status());
        assertEquals(0L, port.count(DIAMOND));
        assertEquals(1L, port.count(SWORD));
        assertEquals(5L, inboxUnits(DIAMOND));
    }

    @Test
    void partialClaimKeepsTheRestAvailable() throws Exception {
        addInbox(DIAMOND, 16);
        addInbox(SWORD, 5);
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.freeSpace = 10;
        ClaimResult result = await(handoffs.claim(port, List.of()));
        assertEquals(ClaimResult.Status.PARTIAL, result.status());
        assertEquals(List.of(new ItemLine(DIAMOND, 10)), result.delivered());
        assertEquals(List.of(new ItemLine(DIAMOND, 6), new ItemLine(SWORD, 5)), result.remaining());
        assertEquals(10L, port.count(DIAMOND));
        assertEquals(6L, inboxUnits(DIAMOND));
        assertEquals(5L, inboxUnits(SWORD));
        assertEquals(0, count("SELECT COUNT(*) FROM inbox_items WHERE state = 'RESERVED'"));
    }

    @Test
    void fullInventoryReportsNoSpace() throws Exception {
        addInbox(DIAMOND, 3);
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.freeSpace = 0;
        assertEquals(ClaimResult.Status.NO_SPACE, await(handoffs.claim(port, List.of())).status());
        assertEquals(3L, inboxUnits(DIAMOND));
        assertEquals(1, await(handoffs.inbox(player)).size());
    }

    @Test
    void emptyInboxAndOfflinePlayerWriteNothing() throws Exception {
        FakeInventoryPort port = new FakeInventoryPort(player);
        assertEquals(ClaimResult.Status.NOTHING_TO_CLAIM, await(handoffs.claim(port, List.of())).status());
        addInbox(DIAMOND, 3);
        port.online = false;
        assertEquals(ClaimResult.Status.PLAYER_OFFLINE, await(handoffs.claim(port, List.of())).status());
        assertEquals(List.of(), journalStates());
        assertEquals(3L, inboxUnits(DIAMOND));
    }

    @Test
    void persistFailureOnClaimAbortsAndKeepsRows() throws Exception {
        addInbox(DIAMOND, 3);
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.failPersist = true;
        assertEquals(ClaimResult.Status.PERSIST_FAILED, await(handoffs.claim(port, List.of())).status());
        assertEquals(0L, port.count(DIAMOND));
        assertEquals(3L, inboxUnits(DIAMOND));
        assertEquals(List.of("ABORTED"), journalStates());
        assertEquals(0, count("SELECT COUNT(*) FROM inbox_items WHERE state = 'RESERVED'"));
    }

    @Test
    void acceptedDepositConsumesItemsOnce() throws Exception {
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.put(SWORD, 2);
        AtomicInteger runs = new AtomicInteger();
        DepositResult<String> result = await(handoffs.depositFromPlayer(port, "listing",
                List.of(new TakeRequest(SWORD, 2, OptionalInt.of(3))), accepting(runs)));
        assertEquals(DepositResult.Status.ACCEPTED, result.status());
        assertEquals(Optional.of("ok"), result.value());
        assertEquals(1, runs.get());
        assertEquals(0L, port.count(SWORD));
        assertEquals(List.of(), port.markers());
        assertEquals(List.of("COMMITTED"), journalStates());
    }

    @Test
    void rejectedDepositReturnsItemsToInbox() throws Exception {
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.put(SWORD, 2);
        DepositResult<String> result = await(handoffs.depositFromPlayer(port, "restock",
                List.of(new TakeRequest(SWORD, 2, OptionalInt.empty())), (tx, id, taken) -> new DepositDecision<>(false, Optional.of("stale"))));
        assertEquals(DepositResult.Status.RETURNED_TO_INBOX, result.status());
        assertEquals(Optional.of("stale"), result.value());
        assertEquals(List.of(new ItemLine(SWORD, 2)), result.returnedToInbox());
        assertEquals(0L, port.count(SWORD));
        assertEquals(2L, inboxUnits(SWORD));
        assertEquals(InboxSource.HANDOFF_RETURN, await(handoffs.inbox(player)).get(0).source());
        assertEquals(List.of("RETURNED_TO_INBOX"), journalStates());
        assertEquals(List.of(new InboxEvent.ItemsAdded(player, 1, InboxSource.HANDOFF_RETURN)), events);
    }

    @Test
    void missingItemsAndPersistFailureLeavePlayerUntouched() throws Exception {
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.put(DIAMOND, 1);
        AtomicInteger runs = new AtomicInteger();
        assertEquals(DepositResult.Status.ITEMS_MISSING, await(handoffs.depositFromPlayer(port, "listing",
                List.of(new TakeRequest(DIAMOND, 2, OptionalInt.empty())), accepting(runs))).status());
        port.failPersist = true;
        assertEquals(DepositResult.Status.PERSIST_FAILED, await(handoffs.depositFromPlayer(port, "listing",
                List.of(new TakeRequest(DIAMOND, 1, OptionalInt.empty())), accepting(runs))).status());
        assertEquals(0, runs.get());
        assertEquals(1L, port.count(DIAMOND));
        assertEquals(List.of("ABORTED"), journalStates());
    }

    private static ItemKey itemOfBytes(int bytes, String filler) {
        int fillerBytes = (int) ItemDataLimits.modifiedUtf8Bytes(filler);
        return new ItemKey("minecraft:paper", filler.repeat(bytes / fillerBytes) + "x".repeat(bytes % fillerBytes), 3955);
    }

    private DepositResult<String> depositOneOfEach(FakeInventoryPort port, List<ItemKey> items, AtomicInteger runs) throws Exception {
        return await(handoffs.depositFromPlayer(port, "listing",
                items.stream().map(item -> new TakeRequest(item, 1, OptionalInt.empty())).toList(), accepting(runs)));
    }

    @Test
    void itemTextIsLimitedInModifiedUtf8Bytes() throws Exception {
        for (String filler : List.of("x", "\0", "é", "€", "😀")) {
            FakeInventoryPort port = new FakeInventoryPort(player);
            ItemKey largest = itemOfBytes(60_000, filler);
            ItemKey tooLarge = itemOfBytes(60_001, filler);
            port.put(largest, 1);
            port.put(tooLarge, 1);
            AtomicInteger runs = new AtomicInteger();
            long journals = count("SELECT COUNT(*) FROM handoff_journal");
            assertEquals(DepositResult.of(DepositResult.Status.TOO_MUCH_DATA), depositOneOfEach(port, List.of(tooLarge), runs));
            assertEquals(0, runs.get());
            assertEquals(1L, port.count(tooLarge));
            assertEquals(List.of(), port.markers());
            assertEquals(journals, count("SELECT COUNT(*) FROM handoff_journal"));
            assertEquals(DepositResult.Status.ACCEPTED, depositOneOfEach(port, List.of(largest), runs).status());
            assertEquals(0L, port.count(largest));
        }
        assertEquals(0L, count("SELECT COUNT(*) FROM inbox_items"));
    }

    @Test
    void itemTextBytesMatchWhatWriteUtfWrites() throws Exception {
        String text = "a\0\u007F\u0080\u07FF\u0800\uFFFF😀\uD800";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new DataOutputStream(out).writeUTF(text);
        assertEquals(out.size() - Short.BYTES, ItemDataLimits.modifiedUtf8Bytes(text));
    }

    @Test
    void oneDepositIsLimitedInTotal() throws Exception {
        ItemKey large = itemOfBytes(60_000, "x");
        int rest = 256 * 1024 - 4 * 60_000;
        ItemKey fits = itemOfBytes(rest, "x");
        ItemKey oneTooMany = itemOfBytes(rest + 1, "x");
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.put(large, 4);
        port.put(fits, 1);
        port.put(oneTooMany, 1);
        AtomicInteger runs = new AtomicInteger();
        assertEquals(DepositResult.Status.TOO_MUCH_DATA,
                depositOneOfEach(port, List.of(large, large, large, large, oneTooMany), runs).status());
        assertEquals(0, runs.get());
        assertEquals(4L, port.count(large));
        assertEquals(List.of(), journalStates());
        assertEquals(DepositResult.Status.ACCEPTED,
                depositOneOfEach(port, List.of(large, large, large, large, fits), runs).status());
        assertEquals(1, runs.get());
        assertEquals(0L, port.count(large));
        assertEquals(1L, port.count(oneTooMany));
    }

    @Test
    void failingEffectNeverLosesItems() throws Exception {
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.put(DIAMOND, 4);
        DepositResult<String> thrown = await(handoffs.depositFromPlayer(port, "fill",
                List.of(new TakeRequest(DIAMOND, 2, OptionalInt.empty())), (tx, id, taken) -> {
                    throw new SQLException("boom");
                }));
        assertEquals(DepositResult.Status.RETURNED_TO_INBOX, thrown.status());
        DepositResult<String> rolledBack = await(handoffs.depositFromPlayer(port, "fill",
                List.of(new TakeRequest(DIAMOND, 2, OptionalInt.empty())), (tx, id, taken) -> {
                    tx.setRollbackOnly();
                    return new DepositDecision<>(true, Optional.of("lie"));
                }));
        assertEquals(DepositResult.Status.RETURNED_TO_INBOX, rolledBack.status());
        assertEquals(0L, port.count(DIAMOND));
        assertEquals(4L, inboxUnits(DIAMOND));
        assertEquals(List.of(), port.markers());
        assertEquals(List.of("RETURNED_TO_INBOX", "RETURNED_TO_INBOX"), journalStates());
    }

    @Test
    void secondHandoffWhileOneIsInFlightIsRejected() throws Exception {
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.put(DIAMOND, 2);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<DepositResult<String>> first = handoffs.depositFromPlayer(port, "listing",
                List.of(new TakeRequest(DIAMOND, 1, OptionalInt.empty())), (tx, id, taken) -> {
                    entered.countDown();
                    try {
                        release.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return new DepositDecision<>(true, Optional.empty());
                });
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        assertEquals(ClaimResult.Status.IN_PROGRESS, await(handoffs.claim(port, List.of())).status());
        release.countDown();
        assertEquals(DepositResult.Status.ACCEPTED, await(first).status());
        assertEquals(List.of("COMMITTED"), journalStates());
        assertEquals(1L, port.count(DIAMOND));
    }

    @Test
    void crashAfterGivePersistedCommitsOnRecovery() throws Exception {
        addInbox(DIAMOND, 10);
        addInbox(SWORD, 1);
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.freeSpace = 4;
        port.crash = FakeInventoryPort.Crash.GIVE_AFTER_PERSIST;
        handoffs.claim(port, List.of());
        assertTrue(port.crashed.await(10, TimeUnit.SECONDS));
        restart();
        FakeInventoryPort reloaded = port.restartFromDisk();
        RecoveryReport report = await(handoffs.recover(reloaded));
        assertEquals(new RecoveryReport(1, 0, 0, 1), report);
        assertEquals(4L, reloaded.count(DIAMOND));
        assertEquals(6L, inboxUnits(DIAMOND));
        assertEquals(1L, inboxUnits(SWORD));
        assertEquals(List.of(), reloaded.markers());
        assertEquals(List.of("COMMITTED"), journalStates());
        assertEquals(new RecoveryReport(0, 0, 0, 0), await(handoffs.recover(reloaded)));
    }

    @Test
    void crashBeforeGivePersistedAbortsOnRecovery() throws Exception {
        addInbox(DIAMOND, 10);
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.crash = FakeInventoryPort.Crash.GIVE_BEFORE_PERSIST;
        handoffs.claim(port, List.of());
        assertTrue(port.crashed.await(10, TimeUnit.SECONDS));
        restart();
        FakeInventoryPort reloaded = port.restartFromDisk();
        assertEquals(new RecoveryReport(0, 1, 0, 0), await(handoffs.recover(reloaded)));
        assertEquals(0L, reloaded.count(DIAMOND));
        assertEquals(10L, inboxUnits(DIAMOND));
        assertEquals(List.of("ABORTED"), journalStates());
        assertEquals(ClaimResult.Status.CLAIMED, await(handoffs.claim(reloaded, List.of())).status());
        assertEquals(10L, reloaded.count(DIAMOND));
    }

    @Test
    void crashAfterTakePersistedReturnsItemsWithoutReplayingEffect() throws Exception {
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.put(MISSING_MOD, 3);
        port.crash = FakeInventoryPort.Crash.TAKE_AFTER_PERSIST;
        AtomicInteger runs = new AtomicInteger();
        handoffs.depositFromPlayer(port, "listing", List.of(new TakeRequest(MISSING_MOD, 3, OptionalInt.empty())), accepting(runs));
        assertTrue(port.crashed.await(10, TimeUnit.SECONDS));
        restart();
        FakeInventoryPort reloaded = port.restartFromDisk();
        assertEquals(new RecoveryReport(0, 0, 1, 1), await(handoffs.recover(reloaded)));
        assertEquals(0, runs.get());
        assertEquals(0L, reloaded.count(MISSING_MOD));
        assertEquals(List.of(new ItemLine(MISSING_MOD, 3)),
                await(handoffs.inbox(player)).stream().map(e -> new ItemLine(e.item(), e.quantity())).toList());
        assertEquals(List.of("RETURNED_TO_INBOX"), journalStates());
        assertEquals(new RecoveryReport(0, 0, 0, 0), await(handoffs.recover(reloaded)));
    }

    @Test
    void crashBeforeTakePersistedAbortsAndPlayerKeepsItems() throws Exception {
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.put(DIAMOND, 3);
        port.crash = FakeInventoryPort.Crash.TAKE_BEFORE_PERSIST;
        handoffs.depositFromPlayer(port, "listing", List.of(new TakeRequest(DIAMOND, 3, OptionalInt.empty())), accepting(new AtomicInteger()));
        assertTrue(port.crashed.await(10, TimeUnit.SECONDS));
        restart();
        FakeInventoryPort reloaded = port.restartFromDisk();
        assertEquals(new RecoveryReport(0, 1, 0, 0), await(handoffs.recover(reloaded)));
        assertEquals(3L, reloaded.count(DIAMOND));
        assertEquals(0L, inboxUnits(DIAMOND));
    }

    @Test
    void crashBeforeClearingMarkerOnlyClearsItLater() throws Exception {
        addInbox(DIAMOND, 2);
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.crash = FakeInventoryPort.Crash.CLEAR_MARKER;
        handoffs.claim(port, List.of());
        assertTrue(port.crashed.await(10, TimeUnit.SECONDS));
        restart();
        FakeInventoryPort reloaded = port.restartFromDisk();
        assertEquals(1, reloaded.markers().size());
        assertEquals(new RecoveryReport(0, 0, 0, 1), await(handoffs.recover(reloaded)));
        assertEquals(2L, reloaded.count(DIAMOND));
        assertEquals(0L, inboxUnits(DIAMOND));
        assertEquals(List.of(), reloaded.markers());
    }

    @Test
    void orphanTakeMarkerIsReturnedExactlyOnce() throws Exception {
        UUID handoffId = UUID.randomUUID();
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.addPersistedMarker(new HandoffMarker(handoffId, HandoffDirection.FROM_PLAYER, List.of(new ItemLine(SWORD, 1), new ItemLine(DIAMOND, 7))));
        FakeInventoryPort copy = port.restartFromDisk();
        assertEquals(new RecoveryReport(0, 0, 1, 1), await(handoffs.recover(port)));
        assertEquals(new RecoveryReport(0, 0, 0, 1), await(handoffs.recover(copy)));
        assertEquals(1L, inboxUnits(SWORD));
        assertEquals(7L, inboxUnits(DIAMOND));
        assertEquals(List.of("RETURNED_TO_INBOX"), journalStates());
    }

    @Test
    void offlinePortIsNeverRecovered() throws Exception {
        FakeInventoryPort port = new FakeInventoryPort(player);
        port.addPersistedMarker(new HandoffMarker(UUID.randomUUID(), HandoffDirection.FROM_PLAYER, List.of(new ItemLine(SWORD, 1))));
        port.online = false;
        assertEquals(new RecoveryReport(0, 0, 0, 0), await(handoffs.recover(port)));
        assertEquals(1, port.markers().size());
        assertEquals(List.of(), journalStates());
    }

    @Test
    void recoveryNeverAbortsAHandoffThatWasBusyWhenMarkersWereCaptured() throws Exception {
        LinkedBlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
        storage = new StorageSettings(16, 256, 5000, 250, 15, 5);
        mainThread = tasks::add;
        restart();
        addInbox(DIAMOND, 8);
        FakeInventoryPort port = new FakeInventoryPort(player);
        CompletableFuture<ClaimResult> claim = handoffs.claim(port, List.of());
        Runnable giveStep = tasks.poll(10, TimeUnit.SECONDS);
        CountDownLatch gateEntered = new CountDownLatch(1);
        CountDownLatch gateRelease = new CountDownLatch(1);
        CompletableFuture<Object> gate = db.write("test.gate", tx -> {
            gateEntered.countDown();
            try {
                gateRelease.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return null;
        });
        assertTrue(gateEntered.await(10, TimeUnit.SECONDS));
        CompletableFuture<RecoveryReport> recovery = handoffs.recover(port);
        List<CompletableFuture<Object>> fillers = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            fillers.add(db.write("test.fill", tx -> null));
        }
        giveStep.run();
        while (!claim.isDone()) {
            tasks.poll(10, TimeUnit.SECONDS).run();
        }
        assertEquals(ClaimResult.Status.BUSY, claim.get().status());
        assertEquals(8L, port.count(DIAMOND));
        gateRelease.countDown();
        gate.get(10, TimeUnit.SECONDS);
        for (CompletableFuture<Object> filler : fillers) {
            filler.get(10, TimeUnit.SECONDS);
        }
        while (!recovery.isDone()) {
            tasks.poll(10, TimeUnit.SECONDS).run();
        }
        assertEquals(new RecoveryReport(0, 0, 0, 0), recovery.get());
        assertEquals(List.of("PREPARED"), journalStates());
        CompletableFuture<RecoveryReport> second = handoffs.recover(port);
        while (!second.isDone()) {
            tasks.poll(10, TimeUnit.SECONDS).run();
        }
        assertEquals(new RecoveryReport(1, 0, 0, 1), second.get());
        assertEquals(8L, port.count(DIAMOND));
        assertEquals(0L, inboxUnits(DIAMOND));
        assertEquals(List.of(), port.markers());
    }

    @Test
    void distributeSplitsMarkerTotalsOverPayloadInOrder() {
        List<JournalCodec.Line> payload = List.of(
                new JournalCodec.Line(Optional.of(UUID.randomUUID()), new ItemLine(DIAMOND, 5)),
                new JournalCodec.Line(Optional.of(UUID.randomUUID()), new ItemLine(SWORD, 1)),
                new JournalCodec.Line(Optional.of(UUID.randomUUID()), new ItemLine(DIAMOND, 5)));
        assertEquals(Optional.of(List.of(5L, 0L, 2L)), HandoffService.distribute(payload, List.of(new ItemLine(DIAMOND, 7))));
        assertEquals(Optional.empty(), HandoffService.distribute(payload, List.of(new ItemLine(DIAMOND, 11))));
        assertEquals(Optional.empty(), HandoffService.distribute(payload, List.of(new ItemLine(MISSING_MOD, 1))));
    }

    @Test
    void payloadRoundTripsExactly() {
        List<JournalCodec.Line> lines = List.of(new JournalCodec.Line(Optional.empty(), new ItemLine(SWORD, 1)),
                new JournalCodec.Line(Optional.of(UUID.randomUUID()), new ItemLine(MISSING_MOD, Long.MAX_VALUE)));
        assertEquals(lines, JournalCodec.readPayload(JournalCodec.writePayload(lines)));
    }
}

package com.simpleeconomy.ui;

import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.inventory.HandoffMarker;
import com.simpleeconomy.inventory.HandoffService;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.inventory.ItemLine;
import com.simpleeconomy.inventory.PersistException;
import com.simpleeconomy.inventory.PlayerInventoryPort;
import com.simpleeconomy.inventory.TakeRequest;
import com.simpleeconomy.market.ListingRecord;
import com.simpleeconomy.market.MarketCategory;
import com.simpleeconomy.market.MarketResult;
import com.simpleeconomy.market.MarketService;
import com.simpleeconomy.market.MarketStatus;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;
import com.simpleeconomy.ui.MenuTestKit.TestPlayer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.AbstractList;
import java.util.Iterator;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Failures at each step of a take or give: the items are in the slots or in a marker, never in both and never in neither. */
class InventoryPortTest {
    private static final int DIAMONDS = 9;
    private static final int GOLD = 3;

    @TempDir
    Path dir;

    private TestPlayer player;
    private TestFile file;
    private InventoryPort port;
    private ItemKey diamond;
    private ItemKey gold;
    private List<ItemStack> before;

    @BeforeAll
    static void bootstrapMinecraft() {
        MenuTestKit.bootstrap();
    }

    @BeforeEach
    void fillInventory() throws ReflectiveOperationException {
        player = TestPlayer.create();
        diamond = InventoryItemCodec.encode(new ItemStack(Items.DIAMOND), player.registryAccess());
        gold = InventoryItemCodec.encode(new ItemStack(Items.GOLD_INGOT), player.registryAccess());
        reset();
    }

    private void reset() {
        player.onRegistryAccess = () -> { };
        player.containerMenu = player.inventoryMenu;
        for (int slot = 0; slot < 36; slot++) {
            player.inventory.setItem(slot, ItemStack.EMPTY);
        }
        player.inventory.setItem(0, new ItemStack(Items.DIAMOND, 5));
        player.inventory.setItem(3, new ItemStack(Items.DIAMOND, 4));
        player.inventory.setItem(7, new ItemStack(Items.GOLD_INGOT, GOLD));
        file = new TestFile();
        port = new InventoryPort(player, file);
        port.markers().forEach(marker -> port.clearMarker(marker.handoffId()));
        file.save();
        before = player.contents();
    }

    /** Stands in for the player file; what it holds is what a crash would load. */
    private final class TestFile implements InventoryPort.PlayerFile {
        Runnable onEncode = () -> { };
        Runnable beforeReplace = () -> { };
        Runnable afterReplace = () -> { };
        boolean diskFull;
        private int diamonds;
        private int gold;
        private List<HandoffMarker> markers;

        @Override
        public CompoundTag encode() {
            onEncode.run();
            return new CompoundTag();
        }

        @Override
        public void replace(CompoundTag data) throws IOException {
            beforeReplace.run();
            if (diskFull) {
                throw new IOException("disk full");
            }
            save();
            afterReplace.run();
        }

        private void save() {
            diamonds = inSlots(Items.DIAMOND);
            gold = inSlots(Items.GOLD_INGOT);
            markers = port.markers();
        }
    }

    private int inSlots(Item item) {
        return player.contents().stream().filter(stack -> stack.is(item)).mapToInt(ItemStack::getCount).sum();
    }

    private static long marked(List<HandoffMarker> markers, ItemKey item) {
        return markers.stream().flatMap(marker -> marker.lines().stream()).filter(line -> line.item().equals(item))
                .mapToLong(ItemLine::quantity).sum();
    }

    private void assertTotals() {
        assertEquals(DIAMONDS, inSlots(Items.DIAMOND) + marked(port.markers(), diamond), "diamonds of the player");
        assertEquals(GOLD, inSlots(Items.GOLD_INGOT) + marked(port.markers(), gold), "gold of the player");
        assertEquals(DIAMONDS, file.diamonds + marked(file.markers, diamond), "diamonds in the file");
        assertEquals(GOLD, file.gold + marked(file.markers, gold), "gold in the file");
    }

    private void assertUntouched(String step) {
        player.assertContents(before, step);
        assertEquals(List.of(), port.markers(), step);
        assertEquals(List.of(), file.markers, step);
        assertTotals();
    }

    private void assertTaken() {
        assertEquals(0, inSlots(Items.DIAMOND));
        assertEquals(0, inSlots(Items.GOLD_INGOT));
        assertEquals(1, port.markers().size());
        assertEquals(1, file.markers.size());
        assertTotals();
    }

    private List<TakeRequest> takeAll() {
        return List.of(new TakeRequest(diamond, DIAMONDS, OptionalInt.empty()), new TakeRequest(gold, GOLD, OptionalInt.empty()));
    }

    private boolean take(List<TakeRequest> requests) throws PersistException {
        return port.takeAndPersist(UUID.randomUUID(), requests);
    }

    private static List<Throwable> failures() {
        return List.of(new NoClassDefFoundError("test/Missing"), new AssertionError("test"), new InternalError("test"),
                new IllegalStateException("test"));
    }

    private static void raise(Throwable failure) {
        if (failure instanceof Error error) {
            throw error;
        }
        throw (RuntimeException) failure;
    }

    // Item codecs of other mods run behind the registries, so that is where they fail.
    private void failInCodec(Throwable failure, BooleanSupplier when) {
        player.onRegistryAccess = () -> {
            if (when.getAsBoolean()) {
                raise(failure);
            }
        };
    }

    private List<TakeRequest> failingAtTheEnd(List<TakeRequest> requests, Throwable failure) {
        return new AbstractList<>() {
            @Override
            public TakeRequest get(int index) {
                return requests.get(index);
            }

            @Override
            public int size() {
                return requests.size();
            }

            @Override
            public Iterator<TakeRequest> iterator() {
                Iterator<TakeRequest> all = requests.iterator();
                return new Iterator<>() {
                    @Override
                    public boolean hasNext() {
                        if (!all.hasNext()) {
                            assertEquals(0, inSlots(Items.DIAMOND) + inSlots(Items.GOLD_INGOT), "everything was removed");
                            raise(failure);
                        }
                        return true;
                    }

                    @Override
                    public TakeRequest next() {
                        return all.next();
                    }
                };
            }
        };
    }

    @Test
    void aFailureBeforeTheMarkerPutsEveryStackBack() {
        for (Throwable failure : failures()) {
            failInCodec(failure, () -> true);
            assertSame(failure, assertThrows(Throwable.class, () -> take(takeAll())));
            assertUntouched("a failure before the first removal: " + failure);

            failInCodec(failure, () -> inSlots(Items.DIAMOND) == 4);
            assertSame(failure, assertThrows(Throwable.class, () -> take(takeAll())));
            assertUntouched("a failure between two stacks: " + failure);

            player.onRegistryAccess = () -> { };
            assertSame(failure, assertThrows(Throwable.class, () -> take(failingAtTheEnd(takeAll(), failure))));
            assertUntouched("a failure between the removal and the marker: " + failure);
        }
    }

    @Test
    void aFailureAfterTheMarkerButBeforeTheFileAlsoPutsEverythingBack() {
        for (Throwable failure : failures()) {
            file.onEncode = () -> {
                assertEquals(1, port.markers().size());
                raise(failure);
            };
            Throwable thrown = assertThrows(Throwable.class, () -> take(takeAll()));
            assertSame(failure, failure instanceof Error ? thrown : assertThrowsPersist(thrown).getCause());
            assertUntouched("a failure while encoding the player: " + failure);
        }
    }

    private static PersistException assertThrowsPersist(Throwable thrown) {
        assertTrue(thrown instanceof PersistException, "expected a failed save, got " + thrown);
        return (PersistException) thrown;
    }

    @Test
    void anOrdinaryFailedSaveIsStillReportedAndPutBack() {
        file.diskFull = true;
        assertEquals("disk full", assertThrows(PersistException.class, () -> take(takeAll())).getCause().getMessage());
        assertUntouched("a full disk");
        file.beforeReplace = () -> {
            throw new IllegalStateException("test");
        };
        assertThrows(PersistException.class, () -> take(takeAll()));
        assertUntouched("a failed write");
    }

    @Test
    void anErrorOnceTheFileMayBeSavedNeverPutsItemsBack() {
        for (Throwable failure : failures()) {
            if (!(failure instanceof Error)) {
                continue;
            }
            reset();
            file.afterReplace = () -> raise(failure);
            assertSame(failure, assertThrows(Throwable.class, () -> take(takeAll())));
            assertTaken();
        }
    }

    @Test
    void aFailingScreenUpdateChangesNothingAboutTheTake() throws Exception {
        for (Throwable failure : failures()) {
            reset();
            player.containerMenu = new FailingMenu(failure);
            if (failure instanceof VirtualMachineError) {
                assertSame(failure, assertThrows(Throwable.class, () -> take(takeAll())));
            } else {
                assertTrue(take(takeAll()));
            }
            assertTaken();
        }
    }

    @Test
    void aFailingScreenUpdateDoesNotHideTheFirstFailure() {
        InternalError second = new InternalError("screen");
        player.containerMenu = new FailingMenu(second);
        AssertionError first = new AssertionError("test");
        failInCodec(first, () -> inSlots(Items.DIAMOND) == 4);
        assertSame(first, assertThrows(Throwable.class, () -> take(takeAll())));
        assertEquals(List.of(second), List.of(first.getSuppressed()));
        assertUntouched("two failures");
    }

    @Test
    void aFailedGiveAddsNothing() {
        List<ItemLine> lines = List.of(new ItemLine(diamond, 70), new ItemLine(gold, 1));
        for (Throwable failure : failures()) {
            failInCodec(failure, () -> inSlots(Items.DIAMOND) == DIAMONDS + 70);
            assertSame(failure, assertThrows(Throwable.class, () -> port.giveAndPersist(UUID.randomUUID(), lines)));
            assertUntouched("a give that fails between two items: " + failure);
        }
    }

    @Test
    void aMarketDepositKeepsItsTotalsWhenAnItemFails() throws Exception {
        for (boolean saved : List.of(false, true)) {
            reset();
            try (Market market = new Market(dir.resolve("market-" + saved))) {
                NoClassDefFoundError failure = new NoClassDefFoundError("test/Missing");
                boolean[] failed = {false};
                Runnable fail = () -> {
                    failed[0] = true;
                    throw failure;
                };
                if (saved) {
                    file.afterReplace = fail;
                } else {
                    player.onRegistryAccess = () -> {
                        if (inSlots(Items.DIAMOND) == 4) {
                            fail.run();
                        }
                    };
                }
                CompletableFuture<MarketResult<ListingRecord>> listing = market.list();
                market.runUntil(() -> failed[0]);
                assertFalse(listing.isDone() && listing.join().status() == MarketStatus.SUCCESS);
                assertTotals();
                assertEquals(0, market.stored());
                player.onRegistryAccess = () -> { };
                file.afterReplace = () -> { };

                market.restart();
                market.finish(market.handoffs.recover(market.seller));
                assertEquals(saved ? DIAMONDS : 0, market.stored());
                assertEquals(DIAMONDS, inSlots(Items.DIAMOND) + market.stored());
                assertEquals(List.of(), port.markers());

                if (saved) {
                    market.finish(market.handoffs.claim(market.seller, List.of()));
                    assertEquals(DIAMONDS, inSlots(Items.DIAMOND));
                    assertEquals(0, market.stored());
                }
                assertEquals(MarketStatus.SUCCESS, market.finish(market.list()).status());
                assertEquals(0, inSlots(Items.DIAMOND));
                assertEquals(DIAMONDS, market.stored());
                assertEquals(GOLD, inSlots(Items.GOLD_INGOT));
            }
        }
    }

    /** The real market and handoff code; this thread is the server thread and runs its tasks. */
    private final class Market implements AutoCloseable {
        final Path folder;
        final UUID id = UUID.randomUUID();
        final PlayerInventoryPort seller = new Seller(id, port);
        final BlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
        DbExecutor db;
        HandoffService handoffs;
        MarketService market;

        Market(Path folder) throws Exception {
            this.folder = folder;
            start();
            assertEquals(MarketStatus.SUCCESS, finish(market.openShop(id, "Gems")).status());
        }

        private void start() throws StorageException {
            Clock clock = Clock.fixed(Instant.parse("2026-12-28T12:00:00Z"), ZoneOffset.UTC);
            db = DbExecutor.open(folder.resolve("economy.sqlite"), EconomyConfig.defaults().storage(), Runnable::run, clock);
            EconomyService economy = new EconomyService(db, EconomyConfig::defaults, clock);
            economy.start();
            handoffs = new HandoffService(db, tasks::add, clock, event -> { });
            market = new MarketService(db, economy, handoffs, EconomyConfig::defaults, clock, event -> { });
            market.start();
        }

        void restart() throws StorageException {
            db.close();
            tasks.clear();
            start();
        }

        CompletableFuture<MarketResult<ListingRecord>> list() {
            return market.createListing(seller, diamond, "Diamond", MarketCategory.MISC, DIAMONDS, 100);
        }

        void runUntil(BooleanSupplier done) throws InterruptedException {
            while (!done.getAsBoolean()) {
                Runnable task = tasks.poll(10, TimeUnit.SECONDS);
                assertNotNull(task, "the server thread has nothing to do");
                task.run();
            }
        }

        <T> T finish(CompletableFuture<T> future) throws Exception {
            future.whenComplete((value, error) -> tasks.add(() -> { }));
            runUntil(future::isDone);
            return future.get();
        }

        long stored() throws StorageException {
            return db.readBlocking("test.stored", c -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT (SELECT COALESCE(SUM(stock), 0) FROM listings) "
                        + "+ (SELECT COALESCE(SUM(quantity), 0) FROM inbox_items WHERE state <> 'CLAIMED')");
                     ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getLong(1);
                }
            });
        }

        @Override
        public void close() {
            db.close();
        }
    }

    /** The real port with an id, which the test player does not have. */
    private record Seller(UUID playerId, InventoryPort port) implements PlayerInventoryPort {
        @Override
        public boolean isOnline() {
            return true;
        }

        @Override
        public long count(ItemKey item) {
            return port.count(item);
        }

        @Override
        public boolean takeAndPersist(UUID handoffId, List<TakeRequest> requests) throws PersistException {
            return port.takeAndPersist(handoffId, requests);
        }

        @Override
        public List<Long> giveAndPersist(UUID handoffId, List<ItemLine> lines) throws PersistException {
            return port.giveAndPersist(handoffId, lines);
        }

        @Override
        public List<HandoffMarker> markers() {
            return port.markers();
        }

        @Override
        public void clearMarker(UUID handoffId) {
            port.clearMarker(handoffId);
        }
    }

    private static final class FailingMenu extends AbstractContainerMenu {
        private final Throwable failure;

        private FailingMenu(Throwable failure) {
            super(null, 1);
            this.failure = failure;
        }

        @Override
        public void broadcastChanges() {
            raise(failure);
        }

        @Override
        public ItemStack quickMoveStack(Player viewer, int index) {
            return ItemStack.EMPTY;
        }

        @Override
        public boolean stillValid(Player viewer) {
            return true;
        }
    }
}

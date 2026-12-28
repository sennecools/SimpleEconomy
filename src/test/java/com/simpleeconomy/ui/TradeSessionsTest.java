package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.config.TradeSettings;
import com.simpleeconomy.inventory.ExchangeResult;
import com.simpleeconomy.inventory.ExchangeResult.Cause;
import com.simpleeconomy.inventory.ExchangeResult.Outcome;
import com.simpleeconomy.inventory.ExchangeSide;
import com.simpleeconomy.trade.TradeMoney;
import com.simpleeconomy.trade.TradeOffer;
import com.simpleeconomy.trade.TradeSession;
import com.simpleeconomy.ui.MenuTestKit.TestPlayer;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How a trade ends for both players, with an exchange that the test completes, breaks or throws from. */
class TradeSessionsTest {

    private static final UUID ALEX = new UUID(42, 1);
    private static final UUID JADE = new UUID(42, 2);
    private static final String CANCELLED = "Trade cancelled. Nothing was moved.";
    private static final String UNRESOLVED = "The trade could not be finished yet. Your items are safe, see /inbox. "
            + "If something is missing there, join again after the next restart.";

    private TestPlayer alex;
    private TestPlayer jade;
    private FakeServices services;
    private TradeSessions sessions;

    @BeforeAll
    static void bootstrapMinecraft() {
        MenuTestKit.bootstrap();
    }

    @BeforeEach
    void start() throws ReflectiveOperationException {
        MenuTestKit.startEconomy();
        alex = player(ALEX);
        jade = player(JADE);
        services = new FakeServices();
        services.online.put(ALEX, alex);
        services.online.put(JADE, jade);
        sessions = new TradeSessions(services);
    }

    @AfterEach
    void stop() throws ReflectiveOperationException {
        MenuTestKit.stopEconomy();
    }

    @Test
    void aFailureAfterTheTakeUnlocksBothAndSaysTheItemsAreSafe() {
        confirmCoinTrade();
        assertTrue(services.gate.getAsBoolean());
        assertEquals(TradeSession.State.SETTLING, services.link(ALEX).session().state());
        clearMessages();

        services.exchange.completeExceptionally(new IllegalStateException("injected"));

        assertEquals(List.of(UNRESOLVED), text(alex));
        assertEquals(List.of(UNRESOLVED), text(jade));
        assertUnlocked();
        assertEquals(0, services.deliveries);
    }

    @Test
    void anExchangeThatThrowsAfterTheTakeIsUnresolvedToo() {
        services.throwAfterGate = true;
        confirmCoinTrade();

        assertEquals(UNRESOLVED, text(alex).getLast());
        assertEquals(UNRESOLVED, text(jade).getLast());
        assertUnlocked();
    }

    @Test
    void aFailureBeforeTheTakeMovedNothingAndClosesTheGate() {
        confirmCoinTrade();
        clearMessages();

        services.exchange.completeExceptionally(new IllegalStateException("injected"));

        assertEquals(List.of(CANCELLED), text(alex));
        assertEquals(List.of(CANCELLED), text(jade));
        assertFalse(services.gate.getAsBoolean());
        assertUnlocked();
    }

    @Test
    void aMenuThatFailsToCloseDoesNotKeepThePlayersLocked() {
        confirmCoinTrade();
        assertTrue(services.gate.getAsBoolean());
        clearMessages();
        services.failOnClose = true;

        services.exchange.complete(new ExchangeResult<>(Outcome.UNRESOLVED, Cause.BUSY, Optional.empty(), false,
                List.of(), List.of()));

        assertEquals(List.of(UNRESOLVED), text(alex));
        assertEquals(List.of(UNRESOLVED), text(jade));
        assertFalse(sessions.trading(ALEX));
        assertFalse(sessions.trading(JADE));
    }

    @Test
    void nothingCancelsWhileSettling() {
        confirmCoinTrade();
        assertTrue(services.gate.getAsBoolean());
        clearMessages();

        sessions.cancel(alex);
        jade.closeContainer();
        sessions.disconnected(jade);
        sessions.stop();
        sessions.tick();

        assertEquals(List.of("Too late to cancel. The trade is being finished."), text(alex));
        assertEquals(List.of(), text(jade));
        assertTrue(sessions.trading(ALEX));
        assertTrue(sessions.trading(JADE));

        services.exchange.complete(done());
        assertEquals("Trade done with Jade.", text(alex).get(1));
        assertEquals("Trade done with Alex.", text(jade).getFirst());
        assertFalse(sessions.trading(ALEX));
        assertFalse(sessions.trading(JADE));
    }

    @Test
    void cancellingBeforeTheTakeKeepsBothLockedUntilTheResult() {
        confirmCoinTrade();
        clearMessages();

        sessions.cancel(alex);

        assertEquals(List.of(CANCELLED), text(alex));
        assertEquals(List.of(CANCELLED), text(jade));
        assertFalse(services.gate.getAsBoolean());
        assertTrue(sessions.trading(ALEX));

        services.exchange.complete(new ExchangeResult<>(Outcome.NOTHING_MOVED, Cause.GATE, Optional.empty(), false,
                List.of(), List.of()));
        assertEquals(1, text(alex).size());
        assertUnlocked();
    }

    @Test
    void anEarlyGateRefusalThatNeverAskedToSettleEndsTheTrade() {
        services.exchange.complete(new ExchangeResult<>(Outcome.NOTHING_MOVED, Cause.GATE, Optional.empty(), false,
                List.of(), List.of()));
        TradeSession session = confirmCoinTrade();

        assertEquals(TradeSession.State.CLOSED, session.state());
        assertEquals(List.of(CANCELLED), text(alex));
        assertEquals(List.of(CANCELLED), text(jade));
        assertFalse(services.gate.getAsBoolean());
        assertUnlocked();
    }

    @Test
    void aPlayerWhoRejoinedIsRecoveredAlsoWithoutItemsToReceive() throws ReflectiveOperationException {
        confirmCoinTrade();
        assertTrue(services.gate.getAsBoolean());
        TestPlayer rejoined = player(ALEX);
        services.online.put(ALEX, rejoined);

        services.exchange.complete(done());

        assertEquals(1, services.deliveries);
        assertSame(rejoined, services.deliveredTo);
        assertTrue(services.recoveredFirst);
        assertEquals(List.of(), services.deliveredIds);
    }

    @Test
    void aFinishedTradeDeliversToWhoeverIsOnlineNow() throws ReflectiveOperationException {
        confirmCoinTrade();
        assertTrue(services.gate.getAsBoolean());
        TestPlayer rejoined = player(JADE);
        services.online.put(JADE, rejoined);

        services.exchange.complete(new ExchangeResult<>(Outcome.DONE, Cause.NONE, Optional.empty(), true,
                List.of(), List.of(new UUID(1, 1))));

        assertEquals("Trade done with Alex.", text(rejoined).getFirst());
        assertEquals(1, services.deliveries);
        assertSame(rejoined, services.deliveredTo);
        assertTrue(services.recoveredFirst);
    }

    @Test
    void aRefusedEditKeepsTheCopiesOfTheOfferedSlots() {
        for (int slot = 0; slot <= 9; slot++) {
            alex.inventory.setItem(slot, new ItemStack(Items.DIAMOND, 10 + slot));
        }
        sessions.start(alex, jade);
        TradeSessions.Link link = services.link(ALEX);
        for (int slot = 0; slot < 9; slot++) {
            link.offer(slot, true);
        }
        TradeOffer full = link.session().offer(ALEX);
        assertEquals(9, full.lines().size());

        link.offer(9, true);
        assertEquals(List.of("Your side of the trade is full."), text(alex));
        assertEquals(full, link.session().offer(ALEX));
        assertEquals(0, link.items(ALEX).available(9));

        ItemStack offered = alex.inventory.getItem(0);
        alex.inventory.setItem(0, new ItemStack(Items.PAPER, 64));
        link.offer(0, true);
        assertEquals(full, link.session().offer(ALEX));
        MenuTestKit.assertStack(Items.DIAMOND, 10, link.items(ALEX).icon(full.lines().getFirst()));

        alex.inventory.setItem(0, offered);
        ticks(TradeSession.CHECK_TICKS);
        assertEquals(full, link.session().offer(ALEX));
    }

    private TradeSession confirmCoinTrade() {
        sessions.start(alex, jade);
        services.link(ALEX).promptCoins();
        AnvilMenu prompt = (AnvilMenu) alex.containerMenu;
        prompt.setItemName("5");
        prompt.clicked(AnvilMenu.RESULT_SLOT, 0, ClickType.PICKUP, alex);
        ticks(TradeSession.CHANGE_BLOCK_TICKS);
        services.link(ALEX).ready();
        services.link(JADE).ready();
        assertEquals(TradeSession.State.CONFIRMING, services.link(ALEX).session().state());
        ticks(TradeSession.CONFIRM_BLOCK_TICKS);
        services.link(ALEX).confirm();
        TradeSession session = services.link(JADE).session();
        services.link(JADE).confirm();
        assertNotNull(services.gate);
        assertEquals(5, services.money.firstCoins());
        return session;
    }

    private void assertUnlocked() {
        assertFalse(sessions.trading(ALEX));
        assertFalse(sessions.trading(JADE));
        assertSame(alex.inventoryMenu, alex.containerMenu);
        assertSame(jade.inventoryMenu, jade.containerMenu);

        sessions.start(jade, alex);
        assertTrue(sessions.trading(ALEX));
        assertTrue(sessions.trading(JADE));
        assertEquals(TradeSession.State.EDITING, services.link(ALEX).session().state());
    }

    private void ticks(int count) {
        for (int tick = 0; tick < count; tick++) {
            sessions.tick();
        }
    }

    private void clearMessages() {
        alex.messages.clear();
        jade.messages.clear();
    }

    private static List<String> text(TestPlayer player) {
        return player.messages.stream().map(Component::getString).toList();
    }

    private static ExchangeResult<TradeMoney.Refusal> done() {
        return new ExchangeResult<>(Outcome.DONE, Cause.NONE, Optional.empty(), true, List.of(), List.of());
    }

    private static TestPlayer player(UUID id) throws ReflectiveOperationException {
        TestPlayer player = TestPlayer.create();
        player.setUUID(id);
        // The kit lists the player before it has an id.
        Field online = PlayerList.class.getDeclaredField("playersByUUID");
        online.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<UUID, ServerPlayer> players = (Map<UUID, ServerPlayer>) online.get(player.level().getServer().getPlayerList());
        players.put(id, player);
        Field registries = Level.class.getDeclaredField("registryAccess");
        registries.setAccessible(true);
        registries.set(player.level(), RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
        return player;
    }

    private final class FakeServices implements TradeSessions.Services {
        final Map<UUID, ServerPlayer> online = new HashMap<>();
        final Map<UUID, TradeSessions.Link> links = new HashMap<>();
        final CompletableFuture<ExchangeResult<TradeMoney.Refusal>> exchange = new CompletableFuture<>();
        BooleanSupplier gate;
        TradeMoney money;
        boolean throwAfterGate;
        boolean failOnClose;
        int deliveries;
        ServerPlayer deliveredTo;
        List<UUID> deliveredIds;
        boolean recoveredFirst;

        TradeSessions.Link link(UUID player) {
            return links.get(player);
        }

        @Override
        public TradeSettings settings() {
            return TradeSettings.defaults();
        }

        @Override
        public ServerPlayer online(UUID player) {
            return online.get(player);
        }

        @Override
        public String name(ServerPlayer player) {
            return player.getUUID().equals(ALEX) ? "Alex" : "Jade";
        }

        @Override
        public boolean permitted(ServerPlayer player) {
            return true;
        }

        @Override
        public boolean creativeOrSpectator(ServerPlayer player) {
            return false;
        }

        @Override
        public long balance(UUID player) {
            return 100;
        }

        @Override
        public String format(long amount) {
            return amount + " coins";
        }

        @Override
        public String formatPlain(long amount) {
            return Long.toString(amount);
        }

        @Override
        public OptionalLong parse(String text) {
            return text.matches("\\d{1,9}") ? OptionalLong.of(Long.parseLong(text)) : OptionalLong.empty();
        }

        @Override
        public void send(ServerPlayer sender, ServerPlayer target) {
        }

        @Override
        public boolean withdraw(UUID sender) {
            return false;
        }

        @Override
        public ShopView screen(ServerPlayer player, TradeSessions.Link link, boolean confirm) {
            links.put(player.getUUID(), link);
            return new StubScreen(player, link, confirm);
        }

        @Override
        public CompletableFuture<ExchangeResult<TradeMoney.Refusal>> exchange(UUID exchangeId, ExchangeSide first,
                ExchangeSide second, BooleanSupplier enterSettling, TradeMoney money) {
            this.gate = enterSettling;
            this.money = money;
            if (throwAfterGate) {
                assertTrue(enterSettling.getAsBoolean());
                throw new IllegalStateException("injected");
            }
            return exchange;
        }

        @Override
        public void deliver(ServerPlayer player, List<UUID> inboxIds, boolean recoverFirst) {
            deliveries++;
            deliveredTo = player;
            deliveredIds = inboxIds;
            recoveredFirst = recoverFirst;
        }

        @Override
        public Executor mainThread() {
            return Runnable::run;
        }
    }

    private final class StubScreen extends ShopView {
        private final TradeSessions.Link link;
        private final boolean confirm;

        StubScreen(ServerPlayer player, TradeSessions.Link link, boolean confirm) {
            super(player);
            this.link = link;
            this.confirm = confirm;
        }

        @Override
        public Component title() {
            return ShopUi.text(confirm ? "Confirm trade" : "Trade");
        }

        @Override
        public int rows() {
            return 6;
        }

        @Override
        void render(EconomyRuntime runtime) {
        }

        @Override
        public void closed(ServerPlayer viewer) {
            if (services.failOnClose) {
                throw new IllegalStateException("injected");
            }
            link.closed();
        }
    }
}

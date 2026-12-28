package com.simpleeconomy.ui;

import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.config.GamesSettings;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.economy.LedgerVerifier;
import com.simpleeconomy.games.FourSession;
import com.simpleeconomy.games.GameRoundService;
import com.simpleeconomy.games.RaceSession;
import com.simpleeconomy.games.RoundResult;
import com.simpleeconomy.games.RoundResult.Status;
import com.simpleeconomy.games.Untold;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.ui.MenuTestKit.TestPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Game sessions on a real database, with players in real chest menus and answers that arrive when the test says so. */
final class GameSessionsKit implements GameSessions.Host, GameSessions.Rounds, GameSessions.Invites, AutoCloseable {
    static final long FUNDS = 1_000_000;
    static final int JOIN_TICKS = 200;
    static final int RACE_TICKS = 200;

    /** A write whose answer the test replaces; saved tells whether the real write is done first. */
    record Fault(Predicate<Object> write, Status status, boolean saved) {
    }

    final Map<UUID, TestPlayer> online = new LinkedHashMap<>();
    final Map<UUID, String> names = new LinkedHashMap<>();
    final List<Object> writes = new ArrayList<>();
    final List<Long> writeTicks = new ArrayList<>();
    final List<Fault> faults = new ArrayList<>();
    final List<String> lobby = new ArrayList<>();
    final List<String> rematches = new ArrayList<>();
    final Set<List<UUID>> asked = new HashSet<>();
    final Set<UUID> muted = new HashSet<>();
    final EconomyConfig config = EconomyConfig.defaults();
    final Queue<Runnable> callbacks = new ArrayDeque<>();
    GamesSettings settings = settings(true);
    RuntimeException broken;
    long now;
    int winner = 1;
    final DbExecutor db;
    final EconomyService economy;
    final GameRoundService rounds;
    final GameSessions games;

    GameSessionsKit(Path dir) throws Exception {
        this(dir, 7);
    }

    GameSessionsKit(Path dir, long seed) throws Exception {
        db = DbExecutor.open(dir.resolve("economy.sqlite"), config.storage(), Runnable::run, Clock.systemUTC());
        economy = new EconomyService(db, this::current, Clock.systemUTC());
        economy.start();
        rounds = new GameRoundService(db, economy, this::current);
        games = new GameSessions(this, this, rounds.start(), new Drawn(new Random(seed)), this);
    }

    static GamesSettings settings(boolean enabled) {
        return new GamesSettings(new GamesSettings.PigRace(enabled, 1_000, 10_000_000, 0, 10, 10, 120),
                new GamesSettings.ConnectFour(enabled, 1_000, 10_000_000, 0, 30, 10, 30, 60, 30));
    }

    private EconomyConfig current() {
        EconomyConfig c = config;
        return new EconomyConfig(c.configVersion(), c.currency(), c.accounts(), c.market(), c.daily(), c.coinflip(),
                c.interest(), c.storage(), c.trade(), settings);
    }

    /** Everything is random as always, only the pig that wins is chosen by the test. */
    private final class Drawn implements RandomGenerator {
        private final Random random;

        private Drawn(Random random) {
            this.random = random;
        }

        @Override
        public long nextLong() {
            return random.nextLong();
        }

        @Override
        public int nextInt(int bound) {
            int drawn = random.nextInt(bound);
            return bound == 4 ? winner - 1 : drawn;
        }
    }

    // --- players

    TestPlayer join(String name) throws ReflectiveOperationException {
        UUID id = UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
        TestPlayer player = TestPlayer.create();
        player.setUUID(id);
        player.connection = Wire.create();
        if (names.put(id, name) == null) {
            economy.adminAdd(Optional.empty(), id, FUNDS, UUID.randomUUID()).join();
        }
        online.put(id, player);
        return player;
    }

    void quit(TestPlayer player) {
        player.gone = true;
        online.remove(player.getUUID());
        player.closeContainer();
        games.left(player.getUUID());
    }

    long balance(ServerPlayer player) {
        return economy.getBalance(player.getUUID());
    }

    static List<String> chat(TestPlayer player) {
        return player.messages.stream().map(Component::getString).toList();
    }

    static String lastLine(TestPlayer player) {
        return player.messages.getLast().getString();
    }

    static List<String> sounds(TestPlayer player) {
        return ((Wire) player.connection).sounds;
    }

    static void click(TestPlayer player, int slot) {
        ((ServerMenu) player.containerMenu).clicked(slot, 0, ClickType.PICKUP, player);
    }

    static ItemStack icon(TestPlayer player, int slot) {
        return player.containerMenu.getSlot(slot).getItem();
    }

    static String name(TestPlayer player, int slot) {
        return icon(player, slot).get(DataComponents.CUSTOM_NAME).getString();
    }

    /** What the client is told about an item, with every id of a round written the same way. */
    String shown(ItemStack stack) {
        if (stack.isEmpty()) {
            return "-";
        }
        String text = BuiltInRegistries.ITEM.getKey(stack.getItem()) + "*" + stack.getCount()
                + "|" + stack.get(DataComponents.CUSTOM_NAME).getString()
                + "|" + (stack.has(DataComponents.LORE)
                        ? stack.get(DataComponents.LORE).lines().stream().map(Component::getString).toList() : "")
                + "|" + stack.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE) + "|" + GameTags.read(stack);
        return Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}").matcher(text)
                .replaceAll(id -> names.getOrDefault(UUID.fromString(id.group()), "ROUND"));
    }

    // --- time

    /** One server tick, then every answer that is ready. */
    void tick() {
        now++;
        games.tick();
        answers();
    }

    void ticks(int count) {
        for (int i = 0; i < count; i++) {
            tick();
        }
    }

    void answers() {
        for (Runnable task; (task = callbacks.poll()) != null; ) {
            task.run();
        }
    }

    // --- faults and database

    void fail(Class<?> write, Status status, boolean saved, int times) {
        for (int i = 0; i < times; i++) {
            faults.add(new Fault(write::isInstance, status, saved));
        }
    }

    long count(Class<?> write) {
        return writes.stream().filter(write::isInstance).count();
    }

    List<Long> ticksOf(Class<?> write) {
        List<Long> ticks = new ArrayList<>();
        for (int i = 0; i < writes.size(); i++) {
            if (write.isInstance(writes.get(i))) {
                ticks.add(writeTicks.get(i));
            }
        }
        return ticks;
    }

    long rows(String sql) throws Exception {
        return db.readBlocking("test.rows", connection -> {
            try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery(sql)) {
                row.next();
                return row.getLong(1);
            }
        });
    }

    void assertWhole() throws Exception {
        assertEquals(List.of(), db.readBlocking("test.verify", LedgerVerifier::verify));
    }

    @Override
    public void close() {
        db.close();
    }

    // --- GameSessions.Rounds

    private CompletableFuture<RoundResult> write(Object write, Supplier<CompletableFuture<RoundResult>> real) {
        writes.add(write);
        writeTicks.add(now);
        Optional<Fault> fault = faults.stream().filter(planned -> planned.write().test(write)).findFirst();
        fault.ifPresent(faults::remove);
        if (fault.isEmpty() || fault.get().saved()) {
            RoundResult result = real.get().join();
            if (fault.isEmpty()) {
                return CompletableFuture.completedFuture(result);
            }
        }
        return fault.get().status() == null ? CompletableFuture.failedFuture(new IllegalStateException("test"))
                : CompletableFuture.completedFuture(new RoundResult(fault.get().status(), Optional.empty(), Optional.empty()));
    }

    @Override
    public CompletableFuture<RoundResult> race(RaceSession.Write write) {
        return write(write, () -> switch (write) {
            case RaceSession.Enter enter -> rounds.raceEnter(enter.player(), enter.target(), enter.pig(), enter.amount());
            case RaceSession.Leave leave -> rounds.raceLeave(leave.player(), leave.round(), leave.reason());
            case RaceSession.Lock lock -> rounds.raceLock(lock.round());
            case RaceSession.Settle settle -> rounds.raceSettle(settle.round(), settle.winner());
            case RaceSession.Refund refund -> rounds.raceRefund(refund.round(), refund.reason());
            case RaceSession.Read read -> rounds.read(read.round());
        });
    }

    @Override
    public CompletableFuture<RoundResult> four(FourSession.Write write) {
        return write(write, () -> switch (write) {
            case FourSession.Start start -> rounds.fourStart(start.round(), start.first(), start.second(), start.stake());
            case FourSession.Settle settle -> rounds.fourSettle(settle.round(), settle.winnerSeat(), settle.reason());
            case FourSession.Refund refund -> rounds.fourRefund(refund.round(), refund.reason());
        });
    }

    @Override
    public CompletableFuture<List<Untold>> untold(UUID player) {
        return CompletableFuture.completedFuture(rounds.untold(player).join());
    }

    @Override
    public CompletableFuture<Void> markTold(UUID round, UUID player) {
        rounds.markTold(round, player).join();
        return CompletableFuture.completedFuture(null);
    }

    // --- GameSessions.Host

    @Override
    public Collection<ServerPlayer> players() {
        return List.copyOf(online.values());
    }

    @Override
    public Optional<ServerPlayer> player(UUID id) {
        return Optional.ofNullable(online.get(id));
    }

    @Override
    public String name(UUID id) {
        return names.get(id);
    }

    @Override
    public GamesSettings settings() {
        if (broken != null) {
            throw broken;
        }
        return settings;
    }

    @Override
    public Money money() {
        return new Money(config.currency());
    }

    @Override
    public OptionalLong balance(UUID player) {
        return OptionalLong.of(economy.getBalance(player));
    }

    @Override
    public boolean asked(UUID from, UUID to) {
        return asked.contains(List.of(from, to));
    }

    @Override
    public void lobby(ServerPlayer player) {
        lobby.add(names.get(player.getUUID()));
        player.closeContainer();
    }

    @Override
    public Executor mainThread() {
        return callbacks::add;
    }

    // --- GameSessions.Invites

    @Override
    public boolean wants(UUID player) {
        return !muted.contains(player);
    }

    @Override
    public void rematch(ServerPlayer from, UUID to, long stake) {
        rematches.add(names.get(from.getUUID()) + " " + names.get(to) + " " + stake);
    }

    // Allocated without its constructor, which needs a running server.
    private static final class Wire extends ServerGamePacketListenerImpl {
        private List<String> sounds;

        private Wire(MinecraftServer server, Connection connection, ServerPlayer player, CommonListenerCookie cookie) {
            super(server, connection, player, cookie);
        }

        private static Wire create() throws ReflectiveOperationException {
            Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            Wire wire = (Wire) ((Unsafe) field.get(null)).allocateInstance(Wire.class);
            wire.sounds = new ArrayList<>();
            return wire;
        }

        @Override
        public void send(Packet<?> packet) {
            if (packet instanceof ClientboundSoundPacket sound) {
                sounds.add(sound.getSound().getRegisteredName() + " " + sound.getVolume() + " " + sound.getPitch());
            }
        }
    }
}

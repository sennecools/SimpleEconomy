package com.simpleeconomy.command;

import com.simpleeconomy.SimpleEconomy;
import com.simpleeconomy.api.internal.ApiInstaller;
import com.simpleeconomy.config.ConfigService;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.games.Game;
import com.simpleeconomy.games.GameRoundService;
import com.simpleeconomy.inventory.HandoffService;
import com.simpleeconomy.market.MarketService;
import com.simpleeconomy.migration.LegacySavedDataImporter;
import com.simpleeconomy.rewards.CoinflipService;
import com.simpleeconomy.rewards.DailyRewardService;
import com.simpleeconomy.rewards.InterestService;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;
import com.simpleeconomy.ui.GameSessions;
import com.simpleeconomy.ui.ServerMenu;
import com.simpleeconomy.ui.SingleStackItems;
import com.simpleeconomy.ui.TradeSessions;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;

/** Everything that lives from server start to server stop. */
public final class EconomyRuntime {

    private static volatile EconomyRuntime current;

    private final MinecraftServer server;
    private final MainThreadExecutor mainThread;
    private final Clock clock;
    private final ConfigService config;
    private final DbExecutor db;
    private final EconomyService economy;
    private final HandoffService handoffs;
    private final MarketService market;
    private final DailyRewardService daily;
    private final CoinflipService coinflip;
    private final InterestService interest;
    private final LegacySavedDataImporter legacyImporter;
    private final DailyReminders dailyReminders = new DailyReminders();
    private final SaleNotices saleNotices;
    private final ChatRequests requests;
    private final TradeSessions trades;
    private final GameInvites gameInvites;
    private final GameSessions games;
    private boolean stopping;

    private EconomyRuntime(MinecraftServer server, MainThreadExecutor mainThread, Clock clock, ConfigService config,
            DbExecutor db) throws StorageException {
        this.server = server;
        this.mainThread = mainThread;
        this.clock = clock;
        this.config = config;
        this.db = db;
        economy = new EconomyService(db, config::current, clock);
        economy.start();
        saleNotices = SaleNotices.forServer(server, mainThread.nextTick(), economy::format, this::market);
        Notifications notifications = new Notifications(server, mainThread, economy, saleNotices,
                account -> handoffs().inbox(account));
        handoffs = new HandoffService(db, mainThread.nextTick(), clock, notifications::inbox);
        market = new MarketService(db, economy, handoffs, config::current, clock, notifications::market,
                new SingleStackItems(server.registryAccess()));
        market.start();
        SecureRandom random = new SecureRandom();
        coinflip = new CoinflipService(db, economy, config::current, clock, random, notifications::coinflip);
        coinflip.start();
        GameRoundService rounds = new GameRoundService(db, economy, config::current);
        Set<Game> closedGames = rounds.start();
        daily = new DailyRewardService(db, economy, config::current, clock);
        interest = new InterestService(db, economy, config::current, clock);
        Path worldData = server.getWorldPath(LevelResource.ROOT).resolve("data");
        legacyImporter = new LegacySavedDataImporter(db, economy, server.registryAccess(), worldData, config::current, clock);
        // Last and in this order, because these read the services of this runtime.
        requests = new ChatRequests(this);
        trades = new TradeSessions(this);
        gameInvites = new GameInvites(this);
        games = new GameSessions(this, rounds, closedGames, random, gameInvites);
    }

    public static Optional<EconomyRuntime> current() {
        return Optional.ofNullable(current);
    }

    public static EconomyRuntime require() {
        EconomyRuntime runtime = current;
        if (runtime == null) {
            throw new IllegalStateException("SimpleEconomy is not running");
        }
        return runtime;
    }

    static EconomyRuntime start(MinecraftServer server) throws Exception {
        if (current != null) {
            throw new IllegalStateException("SimpleEconomy is already running");
        }
        MainThreadExecutor mainThread = MainThreadExecutor.forServer(server);
        Clock clock = Clock.systemUTC();
        ConfigService config = ConfigService.load(server.getServerDirectory().resolve("config/simpleeconomy/config.json"));
        Path database = server.getWorldPath(LevelResource.ROOT).resolve("data/simpleeconomy/economy.sqlite");
        DbExecutor db = DbExecutor.open(database, config.current().storage(), mainThread, clock);
        try {
            EconomyRuntime runtime = new EconomyRuntime(server, mainThread, clock, config, db);
            runtime.payInterest();
            ApiInstaller.install(runtime.economy);
            current = runtime;
            return runtime;
        } catch (Throwable failure) {
            db.close();
            mainThread.close();
            throw failure;
        }
    }

    /** Withdraws the public API and menus and runs the callbacks queued so far; later ones wait for {@link #stop()}. */
    void beginStopping() {
        if (stopping) {
            return;
        }
        stopping = true;
        saleNotices.stop();
        ApiInstaller.uninstall(economy);
        requests.stop();
        trades.stop();
        games.stop();
        for (ServerPlayer player : List.copyOf(server.getPlayerList().getPlayers())) {
            if (player.containerMenu instanceof ServerMenu) {
                player.closeContainer();
            }
        }
        mainThread.beginStopping();
    }

    void stop() {
        beginStopping();
        // Callbacks that arrived since then may still have to write.
        mainThread.beginStopping();
        Duration timeout = Duration.ofSeconds(config.current().storage().shutdownTimeoutSeconds());
        if (!db.shutdown(timeout)) {
            SimpleEconomy.LOGGER.error("Database did not drain within {}; queued operations were abandoned", timeout);
        }
        mainThread.close();
        current = null;
    }

    void tick() {
        mainThread.tick();
    }

    boolean stopping() {
        return stopping;
    }

    void payInterest() {
        interest.payCompletedWeek().whenComplete((run, failure) -> {
            if (failure != null) {
                SimpleEconomy.LOGGER.warn("Weekly interest run failed", failure);
            } else if (!run.alreadyCompleted() && run.paid() > 0) {
                SimpleEconomy.LOGGER.info("Paid interest for {} to {} accounts, total {}",
                        run.isoWeek(), run.paid(), economy.format(run.totalPaid()));
            }
        });
    }

    public MinecraftServer server() {
        return server;
    }

    public Executor mainThread() {
        return mainThread;
    }

    public Clock clock() {
        return clock;
    }

    public ConfigService config() {
        return config;
    }

    public DbExecutor db() {
        return db;
    }

    public EconomyService economy() {
        return economy;
    }

    public HandoffService handoffs() {
        return handoffs;
    }

    public MarketService market() {
        return market;
    }

    public DailyRewardService daily() {
        return daily;
    }

    DailyReminders dailyReminders() {
        return dailyReminders;
    }

    SaleNotices saleNotices() {
        return saleNotices;
    }

    public ChatRequests requests() {
        return requests;
    }

    public TradeSessions trades() {
        return trades;
    }

    public GameInvites gameInvites() {
        return gameInvites;
    }

    public GameSessions games() {
        return games;
    }

    public CoinflipService coinflip() {
        return coinflip;
    }

    public InterestService interest() {
        return interest;
    }

    public LegacySavedDataImporter legacyImporter() {
        return legacyImporter;
    }
}

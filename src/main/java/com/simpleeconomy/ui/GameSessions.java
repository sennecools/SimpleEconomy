package com.simpleeconomy.ui;

import com.simpleeconomy.SimpleEconomy;
import com.simpleeconomy.api.AccountSnapshot;
import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.config.GamesSettings;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.games.EndReason;
import com.simpleeconomy.games.FourBoard.Piece;
import com.simpleeconomy.games.FourSession;
import com.simpleeconomy.games.Game;
import com.simpleeconomy.games.GameRoundService;
import com.simpleeconomy.games.RaceSession;
import com.simpleeconomy.games.RaceTarget;
import com.simpleeconomy.games.RoundResult;
import com.simpleeconomy.games.Seat;
import com.simpleeconomy.games.SeatState;
import com.simpleeconomy.games.Untold;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;
import java.util.stream.Stream;

/** The running race and all Connect four games: ticks, writes, tries, lines and menus. Server thread only. */
public final class GameSessions {

    static final int TRIES = 10;
    static final int RETRY_TICKS = 20;
    private static final int TICKS_PER_SECOND = 20;
    private static final String CLOSED = "closed until the next restart.";
    private static final String SAFE = "Your coins are safe. You get them back when the server restarts.";
    private static final List<String> PIGS = List.of("Truffle", "Biscuit", "Hamlet", "Turbo");

    public interface Invites {
        /** Online, allowed to play and not switched off. */
        boolean wants(UUID player);

        void rematch(ServerPlayer from, UUID to, long stake);
    }

    /** The saved rounds, one call per write that a session wants. */
    interface Rounds {
        CompletableFuture<RoundResult> race(RaceSession.Write write);

        CompletableFuture<RoundResult> four(FourSession.Write write);

        CompletableFuture<List<Untold>> untold(UUID player);

        CompletableFuture<Void> markTold(UUID round, UUID player);
    }

    /** The server around the games. */
    interface Host {
        Collection<ServerPlayer> players();

        Optional<ServerPlayer> player(UUID id);

        String name(UUID id);

        GamesSettings settings();

        Money money();

        /** The cached balance; empty while the account is not loaded. */
        OptionalLong balance(UUID player);

        /** Whether this player has an open request to the other. */
        boolean asked(UUID from, UUID to);

        void lobby(ServerPlayer player);

        Executor mainThread();
    }

    private static final class Table {
        private final FourSession session;
        private final UUID accepter;
        private final Map<UUID, FourView> views = new HashMap<>();
        private boolean opened;
        private Optional<Face> shown = Optional.empty();

        private Table(FourSession session, UUID accepter) {
            this.session = session;
            this.accepter = accepter;
        }
    }

    /** What the board shows of the clocks; it is drawn again when this changes. */
    private record Face(int turn, int grace, boolean redGivesUp, boolean goldGivesUp) {
    }

    private static final class Attempt {
        private final String name;
        private final Supplier<CompletableFuture<RoundResult>> call;
        private final boolean repeats;
        private final Consumer<RoundResult> answer;
        private int tries;
        private long dueAt;

        private Attempt(String name, boolean repeats, Supplier<CompletableFuture<RoundResult>> call,
                Consumer<RoundResult> answer) {
            this.name = name;
            this.repeats = repeats;
            this.call = call;
            this.answer = answer;
        }
    }

    private final Host host;
    private final Rounds rounds;
    private final RandomGenerator random;
    private final Invites invites;
    private final RaceSession race;
    private final Map<UUID, Table> tables = new LinkedHashMap<>();
    private final List<Attempt> retries = new ArrayList<>();
    private Optional<UUID> knownRound = Optional.empty();
    private UUID emptyRace = UUID.randomUUID();
    private OptionalLong announcedAt = OptionalLong.empty();
    private boolean fourClosed;
    private boolean stopped;
    private long now;

    public GameSessions(EconomyRuntime runtime, GameRoundService rounds, Set<Game> closed, RandomGenerator random,
            Invites invites) {
        this(new LiveHost(runtime), new LiveRounds(rounds), closed, random, invites);
    }

    GameSessions(Host host, Rounds rounds, Set<Game> closed, RandomGenerator random, Invites invites) {
        this.host = Objects.requireNonNull(host, "host");
        this.rounds = Objects.requireNonNull(rounds, "rounds");
        this.random = Objects.requireNonNull(random, "random");
        this.invites = Objects.requireNonNull(invites, "invites");
        fourClosed = closed.contains(Game.CONNECT_FOUR);
        race = new RaceSession(() -> {
            GamesSettings.PigRace settings = host.settings().pigRace();
            return new RaceSession.Times(settings.joinSeconds() * TICKS_PER_SECOND,
                    settings.raceSeconds() * TICKS_PER_SECOND);
        }, random, closed.contains(Game.PIG_RACE));
    }

    // --- life cycle

    public void tick() {
        guarded(() -> {
            now++;
            retry();
            leaveOffline();
            race(race.tick());
            List.copyOf(tables.values()).forEach(this::tick);
            if (now % TICKS_PER_SECOND == 0) {
                redraw(view -> view instanceof GamesLobbyScreen || view instanceof FourInviteScreen);
            }
        });
    }

    /** Sends no write and no line from here on; what is unfinished is refunded at the next start. */
    public void stop() {
        stopped = true;
        retries.clear();
    }

    public void joined(ServerPlayer player) {
        guarded(() -> {
            UUID id = player.getUUID();
            game(id).filter(table -> table.session.state() == FourSession.State.PLAYING)
                    .ifPresent(table -> stillRunning(player, table));
            rounds.untold(id).whenCompleteAsync((untold, failure) -> guarded(() -> {
                if (failure != null) {
                    SimpleEconomy.LOGGER.warn("Could not read the finished games of {}", id, failure);
                } else {
                    untold.forEach(seat -> tell(seat.round(), id, online -> Feedback.info(online, text(away(seat)))));
                }
            }), host.mainThread());
        });
    }

    /** Only for a player who is really gone. */
    public void left(UUID player) {
        guarded(() -> race(race.left(player)));
    }

    /** True once a game can take no more stakes until a restart. */
    public boolean closed(Game game) {
        return stopped || switch (game) {
            case PIG_RACE -> race.state() == RaceSession.State.HALTED;
            case CONNECT_FOUR -> fourClosed;
        };
    }

    // An unexpected error may leave a session half changed, so no game goes on after one.
    private void guarded(Runnable work) {
        if (stopped) {
            return;
        }
        try {
            work.run();
        } catch (RuntimeException failure) {
            SimpleEconomy.LOGGER.error("Games are closed until the next restart; open stakes are refunded then", failure);
            stop();
            for (ServerPlayer player : host.players()) {
                boolean playing = playing(player.getUUID()) || race.seat(player.getUUID()).isPresent();
                if (view(player).filter(view -> view instanceof RaceView || view instanceof FourView).isPresent()) {
                    player.closeContainer();
                }
                if (playing) {
                    Feedback.error(player, text("The game stopped because of an error. " + SAFE));
                }
            }
            tables.clear();
        }
    }

    // --- writes

    private void submit(RaceSession.Write write) {
        send(new Attempt("Race " + write.getClass().getSimpleName() + " " + write.round(), write.repeats(),
                () -> rounds.race(write), result -> {
                    leaveOffline();
                    race(race.answer(write.round(), write.operation(), result));
                }));
    }

    private void submit(Table table, FourSession.Write write) {
        send(new Attempt("Connect four " + write.getClass().getSimpleName() + " " + write.round(),
                !(write instanceof FourSession.Start), () -> rounds.four(write),
                result -> four(table, table.session.answer(write.round(), write.operation(), result))));
    }

    private void send(Attempt attempt) {
        if (stopped) {
            return;
        }
        attempt.tries++;
        CompletableFuture<RoundResult> sent;
        try {
            sent = attempt.call.get();
        } catch (RuntimeException failure) {
            sent = CompletableFuture.failedFuture(failure);
        }
        // Never answered inside the call that sent it: the session is still busy with that one.
        sent.whenCompleteAsync((result, failure) -> guarded(() -> {
            if (failure != null) {
                // Only the type: a message could hold the winner of a race that is not saved yet.
                Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                SimpleEconomy.LOGGER.warn("{} failed: {}", attempt.name, cause.getClass().getName());
            }
            arrived(attempt, failure == null ? result
                    : new RoundResult(RoundResult.Status.FAILED, Optional.empty(), Optional.empty()));
        }), host.mainThread());
    }

    private void arrived(Attempt attempt, RoundResult result) {
        boolean unsure = result.status() == RoundResult.Status.BUSY || result.status() == RoundResult.Status.FAILED;
        if (attempt.repeats && unsure && attempt.tries < TRIES) {
            attempt.dueAt = now + RETRY_TICKS;
            retries.add(attempt);
        } else {
            attempt.answer.accept(result);
        }
    }

    private void retry() {
        List<Attempt> due = retries.stream().filter(attempt -> attempt.dueAt <= now).toList();
        retries.removeAll(due);
        due.forEach(this::send);
    }

    /** Tells an online player how a round ended for them and saves that; others hear it at their next login. */
    private void tell(UUID round, UUID player, Consumer<ServerPlayer> line) {
        host.player(player).ifPresent(online -> {
            line.accept(online);
            rounds.markTold(round, player).whenComplete((done, failure) -> {
                if (failure != null) {
                    SimpleEconomy.LOGGER.warn("Could not save that {} was told about round {}", player, round, failure);
                }
            });
        });
    }

    // --- race

    // The logout event waits in a queue, so the tick or answer that locks the race can come first.
    private void leaveOffline() {
        race.players().stream().filter(id -> host.player(id).isEmpty()).forEach(id -> race(race.left(id)));
    }

    public void openRace(ServerPlayer player) {
        UUID id = player.getUUID();
        ServerMenu.open(player, new RaceView(id, host.name(id), new RaceHost(id), host.money()));
    }

    /** Binds the stake to the race that is joining now, or to a new one. */
    public void enterRace(ServerPlayer player, int pig, long amount) {
        if (stopped) {
            Feedback.error(player, text("The pig race is " + CLOSED));
            return;
        }
        enter(player, race.round(), pig, amount);
    }

    public void leaveRace(ServerPlayer player) {
        Optional<UUID> round = race.round();
        if (stopped) {
            Feedback.error(player, text("The pig race is " + CLOSED));
        } else if (race.waiting(player.getUUID())) {
            Feedback.info(player, text("Your last choice is still being saved. Try again in a moment."));
        } else if (round.isEmpty() || race.seat(player.getUUID()).isEmpty()) {
            Feedback.error(player, text("You have no stake in a race."));
        } else {
            takeBack(player, round.get());
        }
    }

    /** The race as somebody without a menu of their own sees it. */
    public RaceView.Model race(Optional<UUID> dismissed) {
        return model(dismissed.or(this::passed), false);
    }

    /** The finished race that a newer one has already replaced. */
    private Optional<UUID> passed() {
        return race.round().flatMap(current -> race.finish()).map(finish -> finish.round().id());
    }

    private void enter(ServerPlayer player, Optional<UUID> shown, int pig, long amount) {
        guarded(() -> answerClick(player, race.enter(player.getUUID(), shown, pig, amount)));
    }

    private void takeBack(ServerPlayer player, UUID shown) {
        guarded(() -> answerClick(player, race.takeBack(player.getUUID(), shown)));
    }

    private void answerClick(ServerPlayer player, List<RaceSession.Event> events) {
        if (events.isEmpty()) {
            Feedback.actionBar(player, HubSupport.text("One moment...", ChatFormatting.YELLOW));
        }
        race(events);
    }

    private void race(List<RaceSession.Event> events) {
        if (events.isEmpty()) {
            return;
        }
        boolean switched = !race.round().equals(knownRound);
        if (switched) {
            knownRound = race.round();
            emptyRace = UUID.randomUUID();
        }
        for (ServerPlayer player : host.players()) {
            if (watching(player)) {
                if (switched) {
                    race.hold(player.getUUID());
                }
                ServerMenu.redraw(player);
            }
        }
        events.forEach(this::race);
    }

    private void race(RaceSession.Event event) {
        switch (event) {
            case RaceSession.Write write -> submit(write);
            case RaceSession.Redraw redraw -> {
                // Everybody who watches was just redrawn.
            }
            case RaceSession.Opened opened -> announce();
            case RaceSession.Entered entered -> online(entered.seat().account(), player -> Feedback.success(player,
                    text(entered(entered.seat(), entered.added()))));
            case RaceSession.Refused refused -> online(refused.player(), player -> Feedback.error(player,
                    text(refusal(refused.status()))));
            case RaceSession.TakenBack back -> tell(back.round(), back.seat().account(), player -> Feedback.info(player,
                    text(returned(Game.PIG_RACE, back.seat()))));
            case RaceSession.Started started -> race.seats().forEach(seat -> online(seat.account(), player -> {
                if (!watching(player)) {
                    Feedback.info(player, text("The pigs are off! ").append(Feedback.button("[Watch]", "/race",
                            "Watch the race", ChatFormatting.AQUA)));
                }
            }));
            case RaceSession.Ended ended -> ended(ended.finish());
            case RaceSession.Halted halted -> halted.holders()
                    .forEach(holder -> online(holder, player -> Feedback.info(player, text(SAFE))));
        }
    }

    private void announce() {
        long pause = (long) host.settings().pigRace().announceEverySeconds() * TICKS_PER_SECOND;
        if (announcedAt.isPresent() && now - announcedAt.getAsLong() < pause) {
            return;
        }
        announcedAt = OptionalLong.of(now);
        Component line = text("A pig race starts in " + seconds(race.ticksLeft()) + " seconds. ")
                .append(Feedback.button("[Pick a pig]", "/race", "Open the pig race", ChatFormatting.GREEN)).append(" ")
                .append(Feedback.button("[Stop these]", "/requests mute connect4", "Turn off invites for games",
                        ChatFormatting.YELLOW));
        for (ServerPlayer player : host.players()) {
            UUID id = player.getUUID();
            if (!watching(player) && race.seat(id).isEmpty() && invites.wants(id)) {
                player.sendSystemMessage(line);
            }
        }
    }

    private void ended(RaceSession.Finish finish) {
        for (Seat seat : finish.seats()) {
            tell(finish.round().id(), seat.account(), player -> {
                Component line = text(result(finish.round().result(), seat)).append(" ")
                        .append(Feedback.button("[New race]", "/race", "Open the pig race", ChatFormatting.AQUA));
                switch (seat.state()) {
                    case PAID -> Feedback.success(player, line);
                    case LOST -> Feedback.error(player, line);
                    case HELD, REFUNDED -> Feedback.info(player, line);
                }
            });
        }
        if (finish.round().result().isPresent()) {
            host.players().stream().filter(GameSessions::watching)
                    .forEach(player -> Feedback.play(player, SoundEvents.PLAYER_LEVELUP, 0.5f, 1.2f));
        }
    }

    private RaceView.Model model(Optional<UUID> dismissed, boolean pending) {
        GamesSettings.PigRace settings = host.settings().pigRace();
        Optional<RaceSession.Finish> finish = race.finish()
                .filter(ended -> !closed(Game.PIG_RACE) && !dismissed.equals(Optional.of(ended.round().id())));
        if (finish.isPresent()) {
            RaceSession.Finish ended = finish.get();
            return new RaceView.Model(RaceView.Phase.DONE, new RaceTarget.Expected(ended.round().id()), 0, 0,
                    ended.positions(), backers(ended.seats()), ended.round().feeBps(), settings.minStake(),
                    settings.maxStake(), pending, Optional.of(new RaceView.Finish(ended.round().result(),
                    ended.round().reason().orElseThrow())));
        }
        RaceView.Phase phase = stopped ? RaceView.Phase.HALTED : race.state() == RaceSession.State.DONE
                ? RaceView.Phase.IDLE : RaceView.Phase.valueOf(race.state().name());
        boolean moving = phase == RaceView.Phase.RUNNING || phase == RaceView.Phase.SETTLING;
        RaceTarget target = race.round().<RaceTarget>map(RaceTarget.Expected::new)
                .orElseGet(() -> new RaceTarget.Open(emptyRace));
        return new RaceView.Model(phase, target, race.ticksLeft(), race.ticksTotal(),
                moving ? race.positions() : List.of(), backers(race.seats()),
                race.feeBps().orElse(settings.houseFeeBps()), settings.minStake(), settings.maxStake(), pending,
                Optional.empty());
    }

    private List<RaceView.Backer> backers(List<Seat> seats) {
        return seats.stream().map(seat -> new RaceView.Backer(seat.account(), host.name(seat.account()), seat.choice(),
                seat.stake(), seat.payout())).toList();
    }

    private final class RaceHost implements RaceView.Host {
        private final UUID viewer;
        private final Optional<UUID> passed = passed();

        private RaceHost(UUID viewer) {
            this.viewer = viewer;
        }

        @Override
        public RaceView.Model race(Optional<UUID> dismissed) {
            return model(dismissed.or(() -> passed), race.waiting(viewer));
        }

        @Override
        public long tick() {
            return now;
        }

        @Override
        public void enter(ServerPlayer player, RaceTarget target, int pig, long amount) {
            switch (target) {
                case RaceTarget.Expected expected ->
                        GameSessions.this.enter(player, Optional.of(expected.round()), pig, amount);
                case RaceTarget.Open open when open.newRound().equals(emptyRace) ->
                        GameSessions.this.enter(player, Optional.empty(), pig, amount);
                case RaceTarget.Open old -> {
                    race.hold(viewer);
                    Feedback.error(player, text(refusal(RoundResult.Status.STALE_ROUND)));
                }
            }
        }

        @Override
        public void leave(ServerPlayer player, UUID round) {
            takeBack(player, round);
        }

        @Override
        public void back(ServerPlayer player) {
            host.lobby(player);
        }
    }

    // --- Connect four

    /** False when the player is in no game. */
    public boolean openFour(ServerPlayer player) {
        Optional<Table> table = game(player.getUUID());
        if (table.isEmpty()) {
            return false;
        }
        if (table.get().session.state() == FourSession.State.STARTING) {
            Feedback.actionBar(player, HubSupport.text("Your game is starting...", ChatFormatting.YELLOW));
        } else {
            open(player, table.get());
        }
        return true;
    }

    public boolean playing(UUID player) {
        return game(player).isPresent();
    }

    /** Why these two cannot start a game now, in words that fit both; only the target's coins are checked. */
    public Optional<String> fourRefusal(UUID sender, UUID target, long stake) {
        GamesSettings.ConnectFour settings = host.settings().connectFour();
        if (stopped) {
            return Optional.of("Connect four is " + CLOSED);
        }
        if (!settings.enabled()) {
            return Optional.of("Connect four is switched off.");
        }
        if (stake != 0 && fourClosed) {
            return Optional.of("Games for coins are " + CLOSED + " Free games still work.");
        }
        if (stake != 0 && (stake < settings.minStake() || stake > settings.maxStake())) {
            return Optional.of("The stake must be between " + coins(settings.minStake()) + " and "
                    + coins(settings.maxStake()) + ".");
        }
        for (UUID player : List.of(sender, target)) {
            if (playing(player)) {
                return Optional.of(host.name(player) + " is already in a game.");
            }
        }
        OptionalLong balance = host.balance(target);
        return balance.isPresent() && balance.getAsLong() < stake
                ? Optional.of(host.name(target) + " does not have enough coins.") : Optional.empty();
    }

    public void startFour(UUID sender, UUID target, long stake) {
        guarded(() -> {
            if (playing(sender) || playing(target)) {
                throw new IllegalStateException("A player is already in a game");
            }
            GamesSettings.ConnectFour settings = host.settings().connectFour();
            FourSession session = FourSession.create(UUID.randomUUID(), sender, target, stake,
                    new FourSession.Rules(settings.turnSeconds() * TICKS_PER_SECOND,
                            settings.warnSeconds() * TICKS_PER_SECOND,
                            settings.disconnectGraceSeconds() * TICKS_PER_SECOND), random);
            Table table = new Table(session, target);
            tables.put(session.id(), table);
            four(table, session.start());
        });
    }

    private void tick(Table table) {
        FourSession session = table.session;
        four(table, session.tick(id -> host.player(id).isPresent()));
        if (session.over()) {
            tables.remove(session.id());
            players(table).filter(player -> viewing(player, table)).forEach(host::lobby);
            return;
        }
        Optional<Face> face = Optional.of(new Face(seconds(session.ticksLeft()), seconds(session.graceLeft(session.turn())),
                session.giveUpArmed(Piece.RED), session.giveUpArmed(Piece.GOLD)));
        boolean askable = session.state() == FourSession.State.DONE && now % TICKS_PER_SECOND == 0;
        if (askable || !face.equals(table.shown)) {
            table.shown = face;
            redraw(table);
        }
    }

    private void four(Table table, List<FourSession.Event> events) {
        if (events.isEmpty()) {
            return;
        }
        redraw(table);
        events.forEach(event -> four(table, event));
    }

    private void four(Table table, FourSession.Event event) {
        FourSession session = table.session;
        switch (event) {
            case FourSession.Write write -> submit(table, write);
            case FourSession.TurnStarted turn when !table.opened -> {
                table.opened = true;
                online(table.accepter, player -> open(player, table));
                online(other(session, table.accepter), player -> openForSender(player, table));
            }
            case FourSession.TurnStarted turn -> online(turn.player(), player -> {
                if (viewing(player, table)) {
                    Feedback.play(player, SoundEvents.NOTE_BLOCK_CHIME.value(), 0.4f, 1.5f);
                } else {
                    yourTurn(player, table, seconds(session.ticksLeft()));
                }
            });
            case FourSession.Moved moved -> players(table).filter(player -> viewing(player, table))
                    .forEach(player -> Feedback.play(player, SoundEvents.STONE_PLACE, 0.6f, 1.0f));
            case FourSession.Countdown countdown -> online(countdown.player(), player -> {
                if (countdown.first() && !viewing(player, table)) {
                    yourTurn(player, table, countdown.seconds());
                }
                Feedback.actionBar(player, HubSupport.text("Your turn: " + countdown.seconds() + " s", ChatFormatting.RED));
                if (countdown.sound()) {
                    Feedback.play(player, SoundEvents.NOTE_BLOCK_HAT.value(), 0.7f, 1.0f);
                }
            });
            case FourSession.ConnectionChanged changed -> {
                // The board shows this with the seconds left.
            }
            case FourSession.NotStarted failed -> {
                fourClosed |= failed.status() == RoundResult.Status.UNAVAILABLE;
                players(table).forEach(player -> {
                    if (failed.refunded()) {
                        tell(session.id(), player.getUUID(), told -> Feedback.error(told, text(
                                "The game could not start. Your " + coins(session.stake()) + " are back.")));
                    } else {
                        Feedback.error(player, text(notStarted(failed, player.getUUID())));
                    }
                });
            }
            case FourSession.Finished finished -> players(table).forEach(player -> finished(session, player));
            case FourSession.Halted halted -> {
                fourClosed = true;
                players(table).forEach(player -> Feedback.info(player, text(SAFE)));
            }
        }
    }

    private void finished(FourSession session, ServerPlayer player) {
        UUID id = player.getUUID();
        Piece piece = session.pieceOf(id).orElseThrow();
        FourSession.Outcome outcome = session.outcome().orElseThrow();
        Component line = text(result(outcome, piece, host.name(other(session, id))) + session.received(piece).stream()
                .mapToObj(received -> outcome.winner().isEmpty() ? " You get your " + coins(received) + " back."
                        : outcome.winner().get() == piece ? " You get " + coins(received) + "."
                        : " You lost " + coins(session.stake()) + ".").findFirst().orElse(""));
        Consumer<ServerPlayer> say = online -> {
            if (outcome.winner().isEmpty()) {
                Feedback.info(online, line);
            } else if (outcome.winner().get() == piece) {
                Feedback.success(online, line);
            } else {
                Feedback.error(online, line);
            }
        };
        if (session.free()) {
            say.accept(player);
        } else {
            tell(session.id(), id, say);
        }
    }

    private void open(ServerPlayer player, Table table) {
        UUID id = player.getUUID();
        ServerMenu.open(player, table.views.computeIfAbsent(id, viewer -> new FourView(
                () -> FourView.Model.of(table.session, viewer, host::name, rematch(table.session, viewer)),
                new FourHost(), host.money())));
    }

    // A menu that has nothing to do with games stays open.
    private void openForSender(ServerPlayer player, Table table) {
        if (player.containerMenu == player.inventoryMenu || view(player).filter(FourView.class::isInstance).isPresent()) {
            open(player, table);
        } else {
            Feedback.info(player, text(host.name(table.accepter) + " accepted. Your game has started. ")
                    .append(Feedback.button("[Open game]", "/connect4", "Open the board", ChatFormatting.GREEN)));
        }
    }

    private void yourTurn(ServerPlayer player, Table table, int seconds) {
        Feedback.info(player, text("Your turn against " + opponent(player, table) + ". " + seconds + " seconds left. ")
                .append(backToGame()));
    }

    private void stillRunning(ServerPlayer player, Table table) {
        player.sendSystemMessage(text("Your game against " + opponent(player, table) + " is still running. ")
                .append(backToGame()));
    }

    private static Component backToGame() {
        return Feedback.button("[Back to the game]", "/connect4", "Open the board", ChatFormatting.AQUA);
    }

    private FourView.Rematch rematch(FourSession session, UUID viewer) {
        if (closed(Game.CONNECT_FOUR) && (stopped || !session.free()) || !host.settings().connectFour().enabled()) {
            return FourView.Rematch.CLOSED;
        }
        return host.asked(viewer, other(session, viewer)) ? FourView.Rematch.WAITING : FourView.Rematch.ASK;
    }

    private final class FourHost implements FourView.Host {
        @Override
        public void drop(ServerPlayer player, UUID round, int column) {
            click(round, table -> four(table, table.session.drop(player.getUUID(), column)));
        }

        @Override
        public void giveUp(ServerPlayer player, UUID round) {
            click(round, table -> four(table, table.session.giveUp(player.getUUID())));
        }

        @Override
        public void rematch(ServerPlayer player, UUID round) {
            click(round, table -> {
                FourSession session = table.session;
                UUID id = player.getUUID();
                if (session.state() != FourSession.State.DONE
                        || GameSessions.this.rematch(session, id) != FourView.Rematch.ASK) {
                    return;
                }
                UUID other = other(session, id);
                invites.rematch(player, other, session.stake());
                // The other asked first, and the buttons of that request in chat cannot be clicked behind a menu.
                if (host.asked(other, id)) {
                    player.closeContainer();
                }
            });
        }

        @Override
        public void back(ServerPlayer player) {
            host.lobby(player);
        }

        @Override
        public void closed(ServerPlayer player, UUID round) {
            click(round, table -> {
                if (table.session.state() == FourSession.State.PLAYING && !player.hasDisconnected()) {
                    stillRunning(player, table);
                }
            });
        }

        private void click(UUID round, Consumer<Table> action) {
            guarded(() -> Optional.ofNullable(tables.get(round)).ifPresent(action));
        }
    }

    // --- players and menus

    private void online(UUID id, Consumer<ServerPlayer> action) {
        host.player(id).ifPresent(action);
    }

    private Stream<ServerPlayer> players(Table table) {
        return List.of(Piece.RED, Piece.GOLD).stream().map(table.session::player).map(host::player)
                .flatMap(Optional::stream);
    }

    private Optional<Table> game(UUID player) {
        return tables.values().stream()
                .filter(table -> table.session.busy() && table.session.pieceOf(player).isPresent()).findFirst();
    }

    private static UUID other(FourSession session, UUID player) {
        return session.player(session.pieceOf(player).orElseThrow().other());
    }

    private String opponent(ServerPlayer player, Table table) {
        return host.name(other(table.session, player.getUUID()));
    }

    private static Optional<MenuView> view(ServerPlayer player) {
        return player.containerMenu instanceof ServerMenu menu ? Optional.of(menu.view()) : Optional.empty();
    }

    private static boolean watching(ServerPlayer player) {
        return view(player).filter(RaceView.class::isInstance).isPresent();
    }

    private static boolean viewing(ServerPlayer player, Table table) {
        MenuView board = table.views.get(player.getUUID());
        return board != null && HubSupport.viewing(player, board);
    }

    private void redraw(Table table) {
        players(table).filter(player -> viewing(player, table)).forEach(ServerMenu::redraw);
    }

    private void redraw(Predicate<MenuView> which) {
        host.players().stream().filter(player -> view(player).filter(which).isPresent()).forEach(ServerMenu::redraw);
    }

    // --- words

    private String entered(Seat seat, long added) {
        String pig = pig(seat.choice());
        return added == seat.stake() ? "You put " + coins(added) + " on " + pig + "."
                : "You added " + coins(added) + " to " + pig + ". Your stake is now " + coins(seat.stake()) + ".";
    }

    private String refusal(RoundResult.Status status) {
        GamesSettings.PigRace settings = host.settings().pigRace();
        return switch (status) {
            case DISABLED -> "The pig race is switched off.";
            case INVALID_STAKE -> "Your stake in a race must be between " + coins(settings.minStake()) + " and "
                    + coins(settings.maxStake()) + ".";
            case INSUFFICIENT_FUNDS -> "You do not have enough coins.";
            case NOT_FOUND -> "You have no stake in this race.";
            case NOT_OPEN -> "The race is already starting.";
            case STALE_ROUND -> race.round().isPresent() ? "Another race has opened. Check it and press again."
                    : "That race is over. Check the new one and press again.";
            case OTHER_PIG -> "You already backed another pig in this race.";
            case FULL -> "This race is full.";
            case NOT_ALLOWED -> "You cannot join this race.";
            case BUSY -> "The server is busy and nothing was taken. Try again.";
            case UNAVAILABLE -> "The pig race is " + CLOSED;
            case SUCCESS, FAILED -> "Your stake could not be saved and nothing was taken. Try again.";
        };
    }

    private String result(OptionalInt winner, Seat seat) {
        String wins = winner.isPresent() ? pig(winner.getAsInt()) + " wins" : "";
        String back = "You get your " + coins(seat.stake()) + " back.";
        return switch (seat.state()) {
            case PAID -> wins + "! You get " + coins(seat.payout()) + ".";
            case LOST -> wins + ". You lost " + coins(seat.stake()) + ".";
            case HELD, REFUNDED -> winner.isPresent() ? wins + ", but nobody backed it. " + back
                    : seat.reason().equals(Optional.of(EndReason.TOO_FEW_PIGS)) ? "Fewer than two pigs were backed. " + back
                    : "The race could not be finished. Everybody gets their coins back.";
        };
    }

    private static String result(FourSession.Outcome outcome, Piece piece, String opponent) {
        if (outcome.winner().isEmpty()) {
            return outcome.reason() == EndReason.DRAW ? "Your game against " + opponent + " is a draw."
                    : "Your game against " + opponent + " could not be finished.";
        }
        boolean won = outcome.winner().get() == piece;
        return switch (outcome.reason()) {
            case GAVE_UP -> won ? opponent + " gave up, so you win!" : "You gave up against " + opponent + ".";
            case OUT_OF_TIME -> won ? opponent + " ran out of time, so you win!"
                    : "You ran out of time against " + opponent + ".";
            default -> won ? "You won against " + opponent + "!" : opponent + " won.";
        };
    }

    private String notStarted(FourSession.NotStarted failed, UUID reader) {
        String reason = switch (failed.status()) {
            case INSUFFICIENT_FUNDS -> failed.who().map(who -> who.equals(reader) ? "You do not have enough coins."
                    : host.name(who) + " does not have enough coins.").orElse("There are not enough coins.");
            case BUSY -> "The server is busy.";
            case DISABLED -> "Connect four is switched off.";
            case INVALID_STAKE -> "This stake is no longer allowed.";
            case UNAVAILABLE -> "Games for coins are " + CLOSED;
            default -> "The stakes could not be saved.";
        };
        return "The game did not start and no coins were taken. " + reason;
    }

    private String away(Untold untold) {
        Seat seat = untold.seat();
        boolean racing = untold.game() == Game.PIG_RACE;
        if (seat.state() == SeatState.PAID || seat.state() == SeatState.LOST) {
            boolean won = seat.state() == SeatState.PAID;
            String start = racing ? pig(untold.result().orElseThrow()) + " won" : "You " + (won ? "won" : "lost") + " Connect four";
            return start + " while you were away. "
                    + (won ? "You got " + coins(seat.payout()) : "You lost " + coins(seat.stake())) + ".";
        }
        if (racing && untold.result().isPresent() && seat.reason().equals(Optional.of(EndReason.NOBODY_BACKED_WINNER))) {
            return pig(untold.result().getAsInt()) + " won while you were away, but nobody backed it. Your "
                    + coins(seat.stake()) + " are back.";
        }
        return returned(untold.game(), seat);
    }

    private String returned(Game game, Seat seat) {
        boolean racing = game == Game.PIG_RACE;
        String why = switch (seat.reason().orElse(EndReason.NOT_SAVED)) {
            case TOOK_BACK -> "You took your stake back.";
            case LEFT -> "You left before the race started.";
            case TOO_FEW_PIGS -> "Fewer than two pigs were backed.";
            case RESTART -> "The server stopped during " + (racing ? "the pig race." : "Connect four.");
            case DRAW -> "Connect four ended in a draw.";
            default -> racing ? "The race could not be finished." : "Your game of Connect four could not be finished.";
        };
        return why + " Your " + coins(seat.stake()) + " are back.";
    }

    private String coins(long amount) {
        return host.money().format(amount);
    }

    private static String pig(int number) {
        return PIGS.get(number - 1);
    }

    /** Whole seconds, rounded up. */
    private static int seconds(int ticks) {
        return (ticks + TICKS_PER_SECOND - 1) / TICKS_PER_SECOND;
    }

    private static MutableComponent text(String text) {
        return Component.literal(text);
    }

    // --- the running server

    private record LiveRounds(GameRoundService service) implements Rounds {
        @Override
        public CompletableFuture<RoundResult> race(RaceSession.Write write) {
            return switch (write) {
                case RaceSession.Enter enter ->
                        service.raceEnter(enter.player(), enter.target(), enter.pig(), enter.amount());
                case RaceSession.Leave leave -> service.raceLeave(leave.player(), leave.round(), leave.reason());
                case RaceSession.Lock lock -> service.raceLock(lock.round());
                case RaceSession.Settle settle -> service.raceSettle(settle.round(), settle.winner());
                case RaceSession.Refund refund -> service.raceRefund(refund.round(), refund.reason());
                case RaceSession.Read read -> service.read(read.round());
            };
        }

        @Override
        public CompletableFuture<RoundResult> four(FourSession.Write write) {
            return switch (write) {
                case FourSession.Start start ->
                        service.fourStart(start.round(), start.first(), start.second(), start.stake());
                case FourSession.Settle settle ->
                        service.fourSettle(settle.round(), settle.winnerSeat(), settle.reason());
                case FourSession.Refund refund -> service.fourRefund(refund.round(), refund.reason());
            };
        }

        @Override
        public CompletableFuture<List<Untold>> untold(UUID player) {
            return service.untold(player);
        }

        @Override
        public CompletableFuture<Void> markTold(UUID round, UUID player) {
            return service.markTold(round, player);
        }
    }

    private record LiveHost(EconomyRuntime runtime) implements Host {
        @Override
        public Collection<ServerPlayer> players() {
            return runtime.server().getPlayerList().getPlayers();
        }

        @Override
        public Optional<ServerPlayer> player(UUID id) {
            return Optional.ofNullable(runtime.server().getPlayerList().getPlayer(id));
        }

        @Override
        public String name(UUID id) {
            return HubSupport.name(runtime, id);
        }

        @Override
        public GamesSettings settings() {
            return runtime.config().current().games();
        }

        @Override
        public Money money() {
            return new Money(runtime.config().current().currency());
        }

        @Override
        public OptionalLong balance(UUID player) {
            return runtime.economy().cache().get(player).map(AccountSnapshot::balance).map(OptionalLong::of)
                    .orElseGet(OptionalLong::empty);
        }

        @Override
        public boolean asked(UUID from, UUID to) {
            return runtime.requests().find("connect4", from, to).isPresent();
        }

        @Override
        public void lobby(ServerPlayer player) {
            GamesLobbyScreen.open(player);
        }

        @Override
        public Executor mainThread() {
            return runtime.mainThread();
        }
    }
}

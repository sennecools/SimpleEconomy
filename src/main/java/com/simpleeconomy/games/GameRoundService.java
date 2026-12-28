package com.simpleeconomy.games;

import com.simpleeconomy.api.TransactionType;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.economy.LedgerRequest;
import com.simpleeconomy.economy.PostResult;
import com.simpleeconomy.economy.Posting;
import com.simpleeconomy.economy.SystemAccounts;
import com.simpleeconomy.games.RoundResult.Status;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;
import com.simpleeconomy.storage.StorageRejectedException;
import com.simpleeconomy.storage.Tx;
import com.simpleeconomy.storage.TxWork;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public final class GameRoundService {

    private static final Logger LOG = LoggerFactory.getLogger(GameRoundService.class);
    private static final String RACE_SETTLE = "games.race.settle";
    private static final int PIGS = 4;
    private static final int FOUR_SEATS = 2;
    private static final int MAX_BACKERS = 100;
    private static final int RECOVERY_TRIES = 3;
    private static final int MAX_UNTOLD = 3;
    private static final String UNTOLD = "s.account_id = ? AND s.told = 0 AND s.state IN ('PAID','LOST','REFUNDED')";
    private static final String NEWEST_UNTOLD = " FROM game_seats s JOIN game_rounds r ON r.round_id = s.round_id WHERE "
            + UNTOLD + " ORDER BY r.resolved_at IS NULL DESC, r.resolved_at DESC, r.created_at DESC, r.round_id LIMIT "
            + MAX_UNTOLD;

    private final DbExecutor db;
    private final EconomyService economy;
    private final Supplier<EconomyConfig> config;
    private volatile Set<Game> closed = Set.of(Game.values());

    public GameRoundService(DbExecutor db, EconomyService economy, Supplier<EconomyConfig> config) {
        this.db = Objects.requireNonNull(db, "db");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.config = Objects.requireNonNull(config, "config");
    }

    /** Refunds every round the last run left unfinished; returns the games that must stay closed until the next start. */
    public Set<Game> start() {
        Map<UUID, Game> unfinished;
        try {
            unfinished = db.readBlocking("games.start.list", GameRoundService::unfinished);
        } catch (StorageException | RuntimeException e) {
            LOG.error("Unfinished game rounds could not be read; all games stay closed until the next start", e);
            closed = Set.of(Game.values());
            return closed;
        }
        Set<Game> failed = EnumSet.noneOf(Game.class);
        unfinished.forEach((id, game) -> {
            if (!recover(id, game)) {
                LOG.error("Round {} was not refunded; {} stays closed and its stakes stay in escrow until the next start",
                        id, game);
                failed.add(game);
            }
        });
        closed = Set.copyOf(failed);
        return closed;
    }

    public CompletableFuture<RoundResult> raceEnter(UUID player, RaceTarget target, int pig, long amount) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(target, "target");
        requireChoice("pig", pig, PIGS);
        if (closed.contains(Game.PIG_RACE)) {
            return done(Status.UNAVAILABLE);
        }
        var settings = config.get().games().pigRace();
        if (target instanceof RaceTarget.Open) {
            Optional<Status> refusal = newRoundRefusal(Game.PIG_RACE, settings.enabled());
            if (refusal.isPresent()) {
                return done(refusal.get());
            }
        }
        if (SystemAccounts.isSystem(player)) {
            return done(Status.NOT_ALLOWED);
        }
        long min = settings.minStake();
        long max = settings.maxStake();
        if (amount <= 0 || amount > max) {
            return done(Status.INVALID_STAKE);
        }
        int feeBps = settings.houseFeeBps();
        return submit("games.race.enter", tx -> {
            Optional<Round> race = switch (target) {
                case RaceTarget.Expected(UUID id) -> load(tx.connection(), id, Game.PIG_RACE)
                        .filter(round -> round.state() == RoundState.OPEN);
                case RaceTarget.Open(UUID id) -> openRace(tx, id, feeBps);
            };
            return race.isEmpty() ? refuse(tx, Status.STALE_ROUND) : enter(tx, race.get(), player, pig, amount, min, max);
        });
    }

    public CompletableFuture<RoundResult> raceLeave(UUID player, UUID round, EndReason reason) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(round, "round");
        if (reason != EndReason.TOOK_BACK && reason != EndReason.LEFT) {
            throw new IllegalArgumentException("a seat is given back with TOOK_BACK or LEFT, not " + reason);
        }
        return onRound("games.race.leave", round, Game.PIG_RACE, (tx, race) -> leave(tx, race, player, reason));
    }

    public CompletableFuture<RoundResult> raceLock(UUID round) {
        Objects.requireNonNull(round, "round");
        return onRound("games.race.lock", round, Game.PIG_RACE, (tx, race) -> {
            if (race.state() != RoundState.OPEN) {
                return success(race);
            }
            if (held(race).stream().map(Seat::choice).distinct().count() < 2) {
                return refund(tx, race, OptionalInt.empty(), EndReason.TOO_FEW_PIGS);
            }
            try (PreparedStatement update = tx.connection().prepareStatement(
                    "UPDATE game_rounds SET state = 'RUNNING' WHERE round_id = ? AND state = 'OPEN'")) {
                update.setString(1, round.toString());
                requireOneRow(update);
            }
            return success(reload(tx, race));
        });
    }

    public CompletableFuture<RoundResult> raceSettle(UUID round, int winner) {
        Objects.requireNonNull(round, "round");
        requireChoice("winner", winner, PIGS);
        return settle(RACE_SETTLE, round, Game.PIG_RACE, OptionalInt.of(winner), EndReason.FINISHED,
                EndReason.NOBODY_BACKED_WINNER);
    }

    public CompletableFuture<RoundResult> raceRefund(UUID round, EndReason reason) {
        return refund("games.race.refund", round, Game.PIG_RACE, reason);
    }

    public CompletableFuture<RoundResult> fourStart(UUID newRound, UUID first, UUID second, long stake) {
        Objects.requireNonNull(newRound, "newRound");
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        var settings = config.get().games().connectFour();
        Optional<Status> refusal = newRoundRefusal(Game.CONNECT_FOUR, settings.enabled());
        if (refusal.isPresent()) {
            return done(refusal.get());
        }
        if (first.equals(second) || SystemAccounts.isSystem(first) || SystemAccounts.isSystem(second)) {
            return done(Status.NOT_ALLOWED);
        }
        if (stake <= 0 || stake < settings.minStake() || stake > settings.maxStake() || stake > Long.MAX_VALUE / 2) {
            return done(Status.INVALID_STAKE);
        }
        int feeBps = settings.houseFeeBps();
        return submit("games.four.start", tx -> {
            if (load(tx.connection(), newRound).isPresent()) {
                return refuse(tx, Status.STALE_ROUND);
            }
            Round round = insertRound(tx, newRound, Game.CONNECT_FOUR, RoundState.RUNNING, feeBps);
            List<UUID> players = List.of(first, second);
            for (int seat = 1; seat <= FOUR_SEATS; seat++) {
                UUID player = players.get(seat - 1);
                Optional<RoundResult> rejected = takeStake(tx, round, player, stake, 1);
                if (rejected.isPresent()) {
                    return rejected.get();
                }
                saveSeat(tx, round, player, seat, seat, stake, 1);
            }
            return success(reload(tx, round));
        });
    }

    public CompletableFuture<RoundResult> fourSettle(UUID round, OptionalInt winnerSeat, EndReason reason) {
        Objects.requireNonNull(round, "round");
        Objects.requireNonNull(winnerSeat, "winnerSeat");
        Objects.requireNonNull(reason, "reason");
        winnerSeat.ifPresent(seat -> requireChoice("winnerSeat", seat, FOUR_SEATS));
        if (winnerSeat.isPresent() == (reason == EndReason.DRAW)) {
            throw new IllegalArgumentException("a draw has no winner and every other end has one: " + reason);
        }
        return settle("games.four.settle", round, Game.CONNECT_FOUR, winnerSeat, reason, EndReason.DRAW);
    }

    public CompletableFuture<RoundResult> fourRefund(UUID round, EndReason reason) {
        return refund("games.four.refund", round, Game.CONNECT_FOUR, reason);
    }

    public CompletableFuture<RoundResult> read(UUID round) {
        Objects.requireNonNull(round, "round");
        return recovering("games.read", db.read("games.read", connection -> load(connection, round)
                .map(GameRoundService::success).orElseGet(() -> of(Status.NOT_FOUND))));
    }

    public CompletableFuture<List<Untold>> untold(UUID player) {
        Objects.requireNonNull(player, "player");
        return db.read("games.untold", connection -> {
            List<Untold> untold = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement("SELECT r.round_id, r.game, r.result, s.account_id, "
                    + "s.seat_no, s.choice, s.stake, s.state, s.payout, s.reason" + NEWEST_UNTOLD)) {
                select.setString(1, player.toString());
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        untold.add(new Untold(UUID.fromString(rows.getString(1)), Game.valueOf(rows.getString(2)),
                                optionalInt(rows, 3), seat(rows, 4)));
                    }
                }
            }
            return List.copyOf(untold);
        });
    }

    /** Marks this seat, and the player's untold seats too old for {@link #untold} to return. */
    public CompletableFuture<Void> markTold(UUID round, UUID player) {
        Objects.requireNonNull(round, "round");
        Objects.requireNonNull(player, "player");
        return db.write("games.told", tx -> {
            String mark = "UPDATE game_seats AS s SET told = 1 WHERE " + UNTOLD;
            try (PreparedStatement older = tx.connection().prepareStatement(
                    mark + " AND s.round_id NOT IN (SELECT r.round_id" + NEWEST_UNTOLD + ")");
                 PreparedStatement own = tx.connection().prepareStatement(mark + " AND s.round_id = ?")) {
                older.setString(1, player.toString());
                older.setString(2, player.toString());
                older.executeUpdate();
                own.setString(1, player.toString());
                own.setString(2, round.toString());
                own.executeUpdate();
            }
            return null;
        });
    }

    private boolean recover(UUID id, Game game) {
        for (int attempt = 1; attempt <= RECOVERY_TRIES; attempt++) {
            try {
                RoundResult result = db.writeBlocking("games.start.refund", tx -> refund(tx, id, game, EndReason.RESTART));
                if (result.status() == Status.SUCCESS) {
                    return true;
                }
                LOG.warn("Refund of round {} gave {} on try {}", id, result.status(), attempt);
            } catch (StorageException | RuntimeException e) {
                LOG.warn("Refund of round {} failed on try {}", id, attempt, e);
            }
        }
        return false;
    }

    private Optional<Status> newRoundRefusal(Game game, boolean enabled) {
        if (!enabled) {
            return Optional.of(Status.DISABLED);
        }
        return closed.contains(game) ? Optional.of(Status.UNAVAILABLE) : Optional.empty();
    }

    private Optional<Round> openRace(Tx tx, UUID id, int feeBps) throws SQLException {
        try (PreparedStatement select = tx.connection().prepareStatement("SELECT 1 FROM game_rounds WHERE round_id = ? "
                + "OR (game = 'PIG_RACE' AND state IN ('OPEN','RUNNING'))")) {
            select.setString(1, id.toString());
            try (ResultSet row = select.executeQuery()) {
                if (row.next()) {
                    return Optional.empty();
                }
            }
        }
        return Optional.of(insertRound(tx, id, Game.PIG_RACE, RoundState.OPEN, feeBps));
    }

    private RoundResult enter(Tx tx, Round race, UUID player, int pig, long amount, long min, long max)
            throws SQLException {
        List<Seat> held = held(race);
        Optional<Seat> mine = held.stream().filter(seat -> seat.account().equals(player)).findFirst();
        if (mine.filter(seat -> seat.choice() != pig).isPresent()) {
            return refuse(tx, Status.OTHER_PIG);
        }
        long before = mine.map(Seat::stake).orElse(0L);
        long pot = held.stream().mapToLong(Seat::stake).sum();
        if (amount > max - before || before + amount < min || amount > Long.MAX_VALUE - pot) {
            return refuse(tx, Status.INVALID_STAKE);
        }
        if (mine.isEmpty() && held.size() >= MAX_BACKERS) {
            return refuse(tx, Status.FULL);
        }
        long move = moves(tx, race, player) + 1;
        Optional<RoundResult> rejected = takeStake(tx, race, player, amount, move);
        if (rejected.isPresent()) {
            return rejected.get();
        }
        int seatNo = mine.map(Seat::seatNo)
                .orElseGet(() -> race.seats().stream().mapToInt(Seat::seatNo).max().orElse(0) + 1);
        saveSeat(tx, race, player, seatNo, pig, before + amount, move);
        return success(reload(tx, race));
    }

    private RoundResult leave(Tx tx, Round race, UUID player, EndReason reason) throws SQLException {
        Optional<Seat> found = race.seats().stream().filter(seat -> seat.account().equals(player)).findFirst();
        if (found.isEmpty()) {
            return refuse(tx, Status.NOT_FOUND);
        }
        Seat seat = found.get();
        if (seat.state() == SeatState.REFUNDED) {
            return success(race);
        }
        if (race.state() != RoundState.OPEN) {
            return refuse(tx, Status.NOT_OPEN);
        }
        long move = moves(tx, race, player) + 1;
        post(tx, race, TransactionType.GAME_REFUND, player + ":refund:" + move, "refund",
                List.of(new Posting(SystemAccounts.ESCROW, -seat.stake()), new Posting(player, seat.stake())));
        try (PreparedStatement update = tx.connection().prepareStatement("UPDATE game_seats SET state = 'REFUNDED', "
                + "reason = ?, moves = ? WHERE round_id = ? AND account_id = ? AND state = 'HELD' AND moves = ?")) {
            update.setString(1, reason.name());
            update.setLong(2, move);
            update.setString(3, race.id().toString());
            update.setString(4, player.toString());
            update.setLong(5, move - 1);
            requireOneRow(update);
        }
        if (held(race).size() == 1) {
            return finish(tx, race, RoundState.REFUNDED, 0, OptionalInt.empty(), EndReason.EVERYONE_LEFT);
        }
        return success(reload(tx, race));
    }

    private CompletableFuture<RoundResult> settle(String operation, UUID id, Game game, OptionalInt winner,
                                                  EndReason paidReason, EndReason refundReason) {
        return onRound(operation, id, game, (tx, round) -> {
            if (finished(round)) {
                return success(round);
            }
            if (round.state() != RoundState.RUNNING) {
                return refuse(tx, Status.NOT_OPEN);
            }
            boolean backed = winner.isPresent()
                    && held(round).stream().anyMatch(seat -> seat.choice() == winner.getAsInt());
            return backed ? pay(tx, round, winner.getAsInt(), paidReason) : refund(tx, round, winner, refundReason);
        });
    }

    private CompletableFuture<RoundResult> refund(String operation, UUID round, Game game, EndReason reason) {
        Objects.requireNonNull(round, "round");
        Objects.requireNonNull(reason, "reason");
        return submit(operation, tx -> refund(tx, round, game, reason));
    }

    private RoundResult refund(Tx tx, UUID id, Game game, EndReason reason) throws SQLException {
        Optional<Round> round = load(tx.connection(), id, game);
        if (round.isEmpty()) {
            return refuse(tx, Status.NOT_FOUND);
        }
        return finished(round.get()) ? success(round.get()) : refund(tx, round.get(), OptionalInt.empty(), reason);
    }

    private RoundResult refund(Tx tx, Round round, OptionalInt result, EndReason reason) throws SQLException {
        List<Seat> held = held(round);
        if (!held.isEmpty()) {
            List<Posting> postings = new ArrayList<>();
            postings.add(new Posting(SystemAccounts.ESCROW, -held.stream().mapToLong(Seat::stake).sum()));
            held.forEach(seat -> postings.add(new Posting(seat.account(), seat.stake())));
            post(tx, round, TransactionType.GAME_REFUND, "refund", "refund", postings);
        }
        for (Seat seat : held) {
            endSeat(tx, round, seat, SeatState.REFUNDED, 0, reason);
        }
        return finish(tx, round, RoundState.REFUNDED, 0, result, reason);
    }

    private RoundResult pay(Tx tx, Round round, int winner, EndReason reason) throws SQLException {
        Map<Boolean, List<Seat>> byWin = held(round).stream()
                .collect(Collectors.partitioningBy(seat -> seat.choice() == winner));
        List<Seat> winners = byWin.get(true);
        List<Seat> losers = byWin.get(false);
        List<Long> stakes = winners.stream().map(Seat::stake).toList();
        long lost = losers.stream().mapToLong(Seat::stake).sum();
        PotSplit split = PotSplit.of(stakes, lost, round.feeBps());

        List<Posting> postings = new ArrayList<>();
        postings.add(new Posting(SystemAccounts.ESCROW, -(stakes.stream().mapToLong(Long::longValue).sum() + lost)));
        for (int i = 0; i < winners.size(); i++) {
            long payout = split.payouts().get(i);
            postings.add(new Posting(winners.get(i).account(), payout));
            endSeat(tx, round, winners.get(i), SeatState.PAID, payout, reason);
        }
        for (Seat loser : losers) {
            endSeat(tx, round, loser, SeatState.LOST, 0, reason);
        }
        if (split.fee() > 0) {
            postings.add(new Posting(SystemAccounts.SINK, split.fee()));
        }
        post(tx, round, TransactionType.GAME_PAYOUT, "payout", "winnings", postings);
        return finish(tx, round, RoundState.SETTLED, split.fee(), OptionalInt.of(winner), reason);
    }

    private RoundResult finish(Tx tx, Round round, RoundState state, long fee, OptionalInt result, EndReason reason)
            throws SQLException {
        try (PreparedStatement update = tx.connection().prepareStatement("UPDATE game_rounds SET state = ?, fee = ?, "
                + "result = ?, end_reason = ?, resolved_at = ? WHERE round_id = ? AND state = ?")) {
            update.setString(1, state.name());
            update.setLong(2, fee);
            if (result.isPresent()) {
                update.setInt(3, result.getAsInt());
            } else {
                update.setNull(3, Types.INTEGER);
            }
            update.setString(4, reason.name());
            update.setLong(5, tx.now());
            update.setString(6, round.id().toString());
            update.setString(7, round.state().name());
            requireOneRow(update);
        }
        Round ended = reload(tx, round);
        tx.afterCommit(() -> LOG.info("{} round {} ended {} ({}), result {}, fee {}, seats {}", ended.game(), ended.id(),
                ended.state(), reason, result.isPresent() ? result.getAsInt() : "none", ended.fee(), ended.seats().stream()
                        .map(seat -> seat.account() + " on " + seat.choice() + " stake " + seat.stake() + " " + seat.state()
                                + " payout " + seat.payout())
                        .collect(Collectors.joining(", ", "[", "]"))));
        return success(ended);
    }

    private Optional<RoundResult> takeStake(Tx tx, Round round, UUID player, long amount, long move) throws SQLException {
        PostResult posted = tryPost(tx, round, TransactionType.GAME_ESCROW, player + ":stake:" + move, "stake",
                List.of(new Posting(player, -amount), new Posting(SystemAccounts.ESCROW, amount)));
        if (!(posted instanceof PostResult.Rejected rejected)) {
            return Optional.empty();
        }
        return switch (rejected.status()) {
            case INSUFFICIENT_FUNDS, ACCOUNT_NOT_FOUND -> {
                tx.setRollbackOnly();
                yield Optional.of(new RoundResult(Status.INSUFFICIENT_FUNDS, Optional.empty(), Optional.of(player)));
            }
            default -> throw rejection(round, rejected);
        };
    }

    private void post(Tx tx, Round round, TransactionType type, String key, String what, List<Posting> postings)
            throws SQLException {
        if (tryPost(tx, round, type, key, what, postings) instanceof PostResult.Rejected rejected) {
            throw rejection(round, rejected);
        }
    }

    private PostResult tryPost(Tx tx, Round round, TransactionType type, String key, String what, List<Posting> postings)
            throws SQLException {
        String name = round.game() == Game.PIG_RACE ? "Pig race " : "Connect four ";
        PostResult posted = economy.ledger().post(tx, new LedgerRequest(type, "game:" + round.id() + ":" + key,
                name + what, Optional.empty(), postings));
        // A replay moves no coins, so saving the seats on top of it would break the escrow.
        if (posted instanceof PostResult.Committed committed && committed.replayed()) {
            throw new IllegalStateException("round " + round.id() + " already had this ledger post");
        }
        return posted;
    }

    // Leaves out the account: in a failed settle it would name a winner.
    private static IllegalStateException rejection(Round round, PostResult.Rejected rejected) {
        return new IllegalStateException("ledger rejected a post of round " + round.id() + ": " + rejected.status());
    }

    private CompletableFuture<RoundResult> onRound(String operation, UUID id, Game game, RoundWork work) {
        return submit(operation, tx -> {
            Optional<Round> round = load(tx.connection(), id, game);
            return round.isEmpty() ? refuse(tx, Status.NOT_FOUND) : work.run(tx, round.get());
        });
    }

    private CompletableFuture<RoundResult> submit(String operation, TxWork<RoundResult> work) {
        return recovering(operation, db.write(operation, work));
    }

    private static CompletableFuture<RoundResult> recovering(String operation, CompletableFuture<RoundResult> future) {
        return future.handle((result, error) -> error == null ? result : of(failure(operation, error)));
    }

    private static Status failure(String operation, Throwable error) {
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        if (cause instanceof StorageRejectedException rejected) {
            return rejected.reason() == StorageRejectedException.Reason.BUSY ? Status.BUSY : Status.UNAVAILABLE;
        }
        if (operation.equals(RACE_SETTLE)) {
            // No stack trace: the failing line can tell whether anybody backed the winner.
            LOG.error("{} failed: {}", operation, cause.toString());
        } else {
            LOG.error("{} failed", operation, cause);
        }
        return Status.FAILED;
    }

    private static RoundResult refuse(Tx tx, Status status) {
        tx.setRollbackOnly();
        return of(status);
    }

    private static CompletableFuture<RoundResult> done(Status status) {
        return CompletableFuture.completedFuture(of(status));
    }

    private static RoundResult of(Status status) {
        return new RoundResult(status, Optional.empty(), Optional.empty());
    }

    private static RoundResult success(Round round) {
        return new RoundResult(Status.SUCCESS, Optional.of(round), Optional.empty());
    }

    private static boolean finished(Round round) {
        return round.state() == RoundState.SETTLED || round.state() == RoundState.REFUNDED;
    }

    private static List<Seat> held(Round round) {
        return round.seats().stream().filter(seat -> seat.state() == SeatState.HELD).toList();
    }

    private static void requireChoice(String what, int value, int max) {
        if (value < 1 || value > max) {
            throw new IllegalArgumentException(what + " must be 1.." + max);
        }
    }

    private static void requireOneRow(PreparedStatement update) throws SQLException {
        if (update.executeUpdate() != 1) {
            throw new SQLException("a game round or seat was not in the expected state");
        }
    }

    private static Map<UUID, Game> unfinished(Connection connection) throws SQLException {
        Map<UUID, Game> rounds = new LinkedHashMap<>();
        try (PreparedStatement select = connection.prepareStatement("SELECT round_id, game FROM game_rounds "
                + "WHERE state IN ('OPEN','RUNNING') ORDER BY created_at, round_id");
             ResultSet rows = select.executeQuery()) {
            while (rows.next()) {
                rounds.put(UUID.fromString(rows.getString(1)), Game.valueOf(rows.getString(2)));
            }
        }
        return rounds;
    }

    private static Round insertRound(Tx tx, UUID id, Game game, RoundState state, int feeBps) throws SQLException {
        try (PreparedStatement insert = tx.connection().prepareStatement(
                "INSERT INTO game_rounds (round_id, game, state, fee_bps, created_at) VALUES (?, ?, ?, ?, ?)")) {
            insert.setString(1, id.toString());
            insert.setString(2, game.name());
            insert.setString(3, state.name());
            insert.setInt(4, feeBps);
            insert.setLong(5, tx.now());
            insert.executeUpdate();
        }
        return new Round(id, game, state, feeBps, 0, OptionalInt.empty(), Optional.empty(), List.of());
    }

    private static void saveSeat(Tx tx, Round round, UUID player, int seatNo, int choice, long stake, long move)
            throws SQLException {
        try (PreparedStatement save = tx.connection().prepareStatement("""
                INSERT INTO game_seats (round_id, account_id, seat_no, choice, stake, state, moves)
                VALUES (?, ?, ?, ?, ?, 'HELD', ?)
                ON CONFLICT (round_id, account_id) DO UPDATE SET seat_no = excluded.seat_no, choice = excluded.choice,
                  stake = excluded.stake, state = 'HELD', payout = 0, moves = excluded.moves, reason = NULL, told = 0
                WHERE game_seats.state IN ('HELD','REFUNDED') AND game_seats.moves = excluded.moves - 1""")) {
            save.setString(1, round.id().toString());
            save.setString(2, player.toString());
            save.setInt(3, seatNo);
            save.setInt(4, choice);
            save.setLong(5, stake);
            save.setLong(6, move);
            requireOneRow(save);
        }
    }

    private static void endSeat(Tx tx, Round round, Seat seat, SeatState state, long payout, EndReason reason)
            throws SQLException {
        try (PreparedStatement update = tx.connection().prepareStatement("UPDATE game_seats SET state = ?, payout = ?, "
                + "reason = ? WHERE round_id = ? AND account_id = ? AND state = 'HELD'")) {
            update.setString(1, state.name());
            update.setLong(2, payout);
            update.setString(3, reason.name());
            update.setString(4, round.id().toString());
            update.setString(5, seat.account().toString());
            requireOneRow(update);
        }
    }

    private static long moves(Tx tx, Round round, UUID player) throws SQLException {
        try (PreparedStatement select = tx.connection().prepareStatement(
                "SELECT moves FROM game_seats WHERE round_id = ? AND account_id = ?")) {
            select.setString(1, round.id().toString());
            select.setString(2, player.toString());
            try (ResultSet row = select.executeQuery()) {
                return row.next() ? row.getLong(1) : 0;
            }
        }
    }

    private static Round reload(Tx tx, Round round) throws SQLException {
        return load(tx.connection(), round.id()).orElseThrow();
    }

    private static Optional<Round> load(Connection connection, UUID id, Game game) throws SQLException {
        return load(connection, id).filter(round -> round.game() == game);
    }

    // One query, so a read next to a running write never mixes an old round with new seats.
    private static Optional<Round> load(Connection connection, UUID id) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement("SELECT r.game, r.state, r.fee_bps, r.fee, r.result, "
                + "r.end_reason, s.account_id, s.seat_no, s.choice, s.stake, s.state, s.payout, s.reason FROM game_rounds r "
                + "LEFT JOIN game_seats s ON s.round_id = r.round_id WHERE r.round_id = ? ORDER BY s.seat_no")) {
            select.setString(1, id.toString());
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                Game game = Game.valueOf(rows.getString(1));
                RoundState state = RoundState.valueOf(rows.getString(2));
                int feeBps = rows.getInt(3);
                long fee = rows.getLong(4);
                OptionalInt result = optionalInt(rows, 5);
                Optional<EndReason> reason = reason(rows, 6);
                List<Seat> seats = new ArrayList<>();
                do {
                    if (rows.getString(7) != null) {
                        seats.add(seat(rows, 7));
                    }
                } while (rows.next());
                return Optional.of(new Round(id, game, state, feeBps, fee, result, reason, seats));
            }
        }
    }

    private static Seat seat(ResultSet row, int first) throws SQLException {
        return new Seat(UUID.fromString(row.getString(first)), row.getInt(first + 1), row.getInt(first + 2),
                row.getLong(first + 3), SeatState.valueOf(row.getString(first + 4)), row.getLong(first + 5),
                reason(row, first + 6));
    }

    private static Optional<EndReason> reason(ResultSet row, int column) throws SQLException {
        return Optional.ofNullable(row.getString(column)).map(EndReason::valueOf);
    }

    private static OptionalInt optionalInt(ResultSet row, int column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? OptionalInt.empty() : OptionalInt.of(value);
    }

    @FunctionalInterface
    private interface RoundWork {
        RoundResult run(Tx tx, Round round) throws SQLException;
    }
}

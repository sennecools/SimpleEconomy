package com.simpleeconomy.games;

import com.simpleeconomy.games.FourBoard.Cell;
import com.simpleeconomy.games.FourBoard.Piece;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.random.RandomGenerator;

/** One Connect four game, in memory only. Server thread only; the caller submits the writes it returns. */
public final class FourSession {

    public static final int GUARD_TICKS = 10;
    public static final int GIVE_UP_TICKS = 100;
    public static final int DONE_TICKS = 1_200;
    private static final int TICKS_PER_SECOND = 20;
    private static final int LAST_SOUNDS = 3;

    /** CANCELLED means that the game never began. */
    public enum State { STARTING, PLAYING, SETTLING, DONE, HALTED, CANCELLED }

    public record Rules(int turnTicks, int warnTicks, int graceTicks) {

        public Rules {
            if (turnTicks <= GUARD_TICKS || warnTicks < 0 || warnTicks > turnTicks || graceTicks < 0) {
                throw new IllegalArgumentException("Impossible clock: " + turnTicks + ", " + warnTicks + ", " + graceTicks);
            }
        }
    }

    public record Outcome(Optional<Piece> winner, EndReason reason) {}

    public sealed interface Event {}

    public record TurnStarted(UUID player) implements Event {}

    public record Moved(Piece piece, Cell cell) implements Event {}

    /** Once per second in the last part of a turn; first marks the start of that part. */
    public record Countdown(UUID player, int seconds, boolean first) implements Event {

        public boolean sound() {
            return first || seconds <= LAST_SOUNDS;
        }
    }

    public record ConnectionChanged(UUID player, boolean connected) implements Event {}

    /** Refunded means that the stakes were saved after all and are back. */
    public record NotStarted(RoundResult.Status status, Optional<UUID> who, boolean refunded) implements Event {}

    public record Finished() implements Event {}

    public record Halted() implements Event {}

    public sealed interface Write extends Event {
        UUID round();

        long operation();
    }

    public record Start(UUID round, long operation, UUID first, UUID second, long stake) implements Write {}

    public record Settle(UUID round, long operation, OptionalInt winnerSeat, EndReason reason) implements Write {}

    public record Refund(UUID round, long operation, EndReason reason) implements Write {}

    private static final class Side {
        private final UUID player;
        private boolean connected = true;
        private int graceLeft;
        private OptionalLong giveUpAt = OptionalLong.empty();
        private OptionalLong received = OptionalLong.empty();

        private Side(UUID player, int graceLeft) {
            this.player = Objects.requireNonNull(player, "player");
            this.graceLeft = graceLeft;
        }
    }

    private final UUID id;
    private final long stake;
    private final Rules rules;
    private final Map<Piece, Side> sides = new EnumMap<>(Piece.class);
    private final FourBoard board = new FourBoard();
    private State state = State.STARTING;
    private Piece turn = Piece.RED;
    private int ticksLeft;
    private long now;
    private long turnStartedAt;
    private long endedAt;
    private long prize;
    private long operations;
    private Optional<Write> pending = Optional.empty();
    private Optional<Outcome> outcome = Optional.empty();

    public static FourSession create(UUID id, UUID one, UUID two, long stake, Rules rules, RandomGenerator random) {
        return random.nextBoolean() ? new FourSession(id, one, two, stake, rules) : new FourSession(id, two, one, stake, rules);
    }

    /** Red starts. A stake of zero is a free game, which never asks for a write. */
    public FourSession(UUID id, UUID red, UUID gold, long stake, Rules rules) {
        this.id = Objects.requireNonNull(id, "id");
        this.rules = Objects.requireNonNull(rules, "rules");
        if (stake < 0) {
            throw new IllegalArgumentException("Stake is negative");
        }
        if (red.equals(gold)) {
            throw new IllegalArgumentException("A game needs two players");
        }
        this.stake = stake;
        this.ticksLeft = rules.turnTicks();
        sides.put(Piece.RED, new Side(red, rules.graceTicks()));
        sides.put(Piece.GOLD, new Side(gold, rules.graceTicks()));
    }

    public List<Event> start() {
        if (state != State.STARTING || operations > 0) {
            throw new IllegalStateException("The game was already started");
        }
        if (free()) {
            return List.of(play());
        }
        return List.of(submit(new Start(id, ++operations, player(Piece.RED), player(Piece.GOLD), stake)));
    }

    public List<Event> tick(Predicate<UUID> online) {
        now++;
        List<Event> events = new ArrayList<>();
        for (Side side : sides.values()) {
            boolean connected = online.test(side.player);
            if (connected != side.connected) {
                side.connected = connected;
                events.add(new ConnectionChanged(side.player, connected));
            }
        }
        if (state == State.PLAYING) {
            tickTurn(events);
        }
        return List.copyOf(events);
    }

    public List<Event> drop(UUID player, int column) {
        if (state != State.PLAYING || !player.equals(player(turn)) || now - turnStartedAt < GUARD_TICKS) {
            return List.of();
        }
        Optional<Cell> cell = board.drop(turn, column);
        if (cell.isEmpty()) {
            return List.of();
        }
        List<Event> events = new ArrayList<>();
        events.add(new Moved(turn, cell.get()));
        if (board.winner().isPresent()) {
            events.addAll(end(board.winner(), EndReason.FINISHED));
        } else if (board.full()) {
            events.addAll(end(Optional.empty(), EndReason.DRAW));
        } else {
            turn = turn.other();
            events.add(beginTurn());
        }
        return List.copyOf(events);
    }

    public List<Event> giveUp(UUID player) {
        Optional<Piece> piece = pieceOf(player);
        if (state != State.PLAYING || piece.isEmpty()) {
            return List.of();
        }
        Side side = sides.get(piece.get());
        if (!giveUpArmed(piece.get())) {
            side.giveUpAt = OptionalLong.of(now);
            return List.of();
        }
        if (now - side.giveUpAt.getAsLong() < GUARD_TICKS) {
            return List.of();
        }
        return end(Optional.of(piece.get().other()), EndReason.GAVE_UP);
    }

    /** Ignores an answer to anything but the write that is waiting. */
    public List<Event> answer(UUID round, long operation, RoundResult result) {
        Objects.requireNonNull(result, "result");
        if (pending.isEmpty() || !pending.get().round().equals(round) || pending.get().operation() != operation) {
            return List.of();
        }
        Write write = pending.get();
        pending = Optional.empty();
        if (result.status() == RoundResult.Status.UNAVAILABLE) {
            // A start that storage turned away was never run, so there is no stake to give back.
            return write instanceof Start ? cancel(result.status(), result.who(), false) : halt();
        }
        return switch (write) {
            case Start start -> started(result);
            case Settle settle -> result.status() == RoundResult.Status.SUCCESS ? finish(saved(result)) : List.of(refund());
            case Refund refund -> refunded(result);
        };
    }

    public UUID id() {
        return id;
    }

    public State state() {
        return state;
    }

    public FourBoard board() {
        return board;
    }

    public Rules rules() {
        return rules;
    }

    public long stake() {
        return stake;
    }

    public boolean free() {
        return stake == 0;
    }

    /** What the winner gets, after the fee. Known from PLAYING on, zero in a free game. */
    public long prize() {
        return prize;
    }

    public Optional<Piece> pieceOf(UUID player) {
        return sides.entrySet().stream().filter(side -> side.getValue().player.equals(player)).map(Map.Entry::getKey).findFirst();
    }

    public UUID player(Piece piece) {
        return sides.get(piece).player;
    }

    public Piece turn() {
        return turn;
    }

    public int ticksLeft() {
        return ticksLeft;
    }

    public boolean warning() {
        return state == State.PLAYING && ticksLeft <= rules.warnTicks();
    }

    public int graceLeft(Piece piece) {
        return sides.get(piece).graceLeft;
    }

    public boolean connected(Piece piece) {
        return sides.get(piece).connected;
    }

    public boolean giveUpArmed(Piece piece) {
        OptionalLong at = sides.get(piece).giveUpAt;
        return state == State.PLAYING && at.isPresent() && now - at.getAsLong() <= GIVE_UP_TICKS;
    }

    /** From SETTLING on what the board says, in DONE what was saved. */
    public Optional<Outcome> outcome() {
        return outcome;
    }

    /** Coins paid or given back, only in DONE of a paid game. */
    public OptionalLong received(Piece piece) {
        return sides.get(piece).received;
    }

    public boolean busy() {
        return state == State.STARTING || state == State.PLAYING || state == State.SETTLING;
    }

    public boolean over() {
        return state == State.CANCELLED || (state == State.DONE || state == State.HALTED) && now - endedAt >= DONE_TICKS;
    }

    private void tickTurn(List<Event> events) {
        Side side = sides.get(turn);
        if (!side.connected && side.graceLeft > 0) {
            side.graceLeft--;
            return;
        }
        ticksLeft--;
        if (ticksLeft == 0) {
            events.addAll(end(Optional.of(turn.other()), EndReason.OUT_OF_TIME));
        } else if (warning() && ticksLeft % TICKS_PER_SECOND == 0) {
            events.add(new Countdown(side.player, ticksLeft / TICKS_PER_SECOND, ticksLeft == rules.warnTicks()));
        }
    }

    private Event play() {
        state = State.PLAYING;
        return beginTurn();
    }

    private Event beginTurn() {
        ticksLeft = rules.turnTicks();
        turnStartedAt = now;
        return new TurnStarted(player(turn));
    }

    private List<Event> end(Optional<Piece> winner, EndReason reason) {
        outcome = Optional.of(new Outcome(winner, reason));
        state = State.SETTLING;
        if (free()) {
            return done();
        }
        OptionalInt seat = winner.map(piece -> OptionalInt.of(piece.seat())).orElseGet(OptionalInt::empty);
        return List.of(submit(new Settle(id, ++operations, seat, reason)));
    }

    private List<Event> started(RoundResult result) {
        return switch (result.status()) {
            case SUCCESS -> {
                prize = PotSplit.of(List.of(stake), stake, saved(result).feeBps()).payouts().getFirst();
                yield List.of(play());
            }
            // The stakes may be saved although the write reported a failure.
            case FAILED -> List.of(refund());
            default -> cancel(result.status(), result.who(), false);
        };
    }

    private List<Event> refunded(RoundResult result) {
        if (state == State.STARTING) {
            return switch (result.status()) {
                case SUCCESS -> cancel(RoundResult.Status.FAILED, Optional.empty(), true);
                case NOT_FOUND -> cancel(RoundResult.Status.FAILED, Optional.empty(), false);
                default -> halt();
            };
        }
        return result.status() == RoundResult.Status.SUCCESS ? finish(saved(result)) : halt();
    }

    private Write refund() {
        return submit(new Refund(id, ++operations, EndReason.NOT_SAVED));
    }

    private Write submit(Write write) {
        pending = Optional.of(write);
        return write;
    }

    private List<Event> finish(Round round) {
        Optional<Piece> winner = round.result().isPresent()
                ? Optional.of(Piece.ofSeat(round.result().getAsInt())) : Optional.empty();
        outcome = Optional.of(new Outcome(winner, round.reason().orElseThrow()));
        for (Seat seat : round.seats()) {
            sides.get(Piece.ofSeat(seat.choice())).received = OptionalLong.of(received(seat));
        }
        return done();
    }

    private static long received(Seat seat) {
        return switch (seat.state()) {
            case PAID -> seat.payout();
            case REFUNDED -> seat.stake();
            case LOST -> 0;
            case HELD -> throw new IllegalStateException("A finished round still holds a stake");
        };
    }

    private List<Event> done() {
        state = State.DONE;
        endedAt = now;
        return List.of(new Finished());
    }

    private List<Event> cancel(RoundResult.Status status, Optional<UUID> who, boolean refunded) {
        state = State.CANCELLED;
        return List.of(new NotStarted(status, who, refunded));
    }

    private List<Event> halt() {
        state = State.HALTED;
        endedAt = now;
        return List.of(new Halted());
    }

    private static Round saved(RoundResult result) {
        return result.round().orElseThrow();
    }
}

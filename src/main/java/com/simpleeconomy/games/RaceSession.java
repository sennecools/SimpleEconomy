package com.simpleeconomy.games;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;
import java.util.stream.IntStream;

/** The one pig race of the server, in memory only. Server thread only; the caller submits the writes it returns. */
public final class RaceSession {

    public static final int GUARD_TICKS = 10;
    public static final int FRAME_TICKS = 4;
    public static final int DONE_TICKS = 160;
    private static final int TICKS_PER_SECOND = 20;
    private static final List<Integer> AT_START = Collections.nCopies(RaceCourse.PIGS, 0);

    public enum State { IDLE, JOINING, CLOSING, LOCKING, RUNNING, SETTLING, DONE, HALTED }

    public record Times(int joinTicks, int raceTicks) {

        public Times {
            if (joinTicks < 1 || raceTicks < 1) {
                throw new IllegalArgumentException("Impossible clock: " + joinTicks + ", " + raceTicks);
            }
        }
    }

    /** Seats are those that were in to the end. Index 0 of positions and ranks is pig 1; ranks is empty without a winner. */
    public record Finish(Round round, List<Seat> seats, List<Integer> positions, List<Integer> ranks) {}

    public sealed interface Event {}

    public record Redraw() implements Event {}

    public record Opened(UUID round) implements Event {}

    public record Entered(UUID round, Seat seat, long added) implements Event {}

    public record Refused(UUID player, RoundResult.Status status) implements Event {}

    public record TakenBack(UUID round, Seat seat) implements Event {}

    public record Started(Round round) implements Event {}

    public record Ended(Finish finish) implements Event {}

    /** Holders may still have coins in the round, which come back at the next start. */
    public record Halted(Set<UUID> holders) implements Event {}

    public sealed interface Write extends Event {
        UUID round();

        long operation();

        /** Whether the caller may send the same write again after BUSY or FAILED. */
        default boolean repeats() {
            return true;
        }
    }

    public record Enter(UUID round, long operation, UUID player, RaceTarget target, int pig, long amount) implements Write {

        @Override
        public boolean repeats() {
            return false;
        }
    }

    public record Leave(UUID round, long operation, UUID player, EndReason reason) implements Write {}

    public record Lock(UUID round, long operation) implements Write {}

    public record Settle(UUID round, long operation, int winner) implements Write {

        /** The winner may not reach a log before it is saved. */
        @Override
        public String toString() {
            return "Settle[round=" + round + ", operation=" + operation + "]";
        }
    }

    public record Refund(UUID round, long operation, EndReason reason) implements Write {}

    public record Read(UUID round, long operation) implements Write {}

    /** A stake whose outcome is not known yet. */
    private static final class Entry {
        private final UUID player;
        private final long before;
        private boolean leaveAfter;

        private Entry(UUID player, long before) {
            this.player = player;
            this.before = before;
        }
    }

    private record Pending(Write write, Optional<Entry> entry) {

        private Optional<UUID> player() {
            return write instanceof Leave leave ? Optional.of(leave.player()) : entry.map(waiting -> waiting.player);
        }
    }

    private static final class Live {
        private final UUID id;
        private final int feeBps;
        private final int raceTicks;
        private final Map<UUID, Seat> seats = new HashMap<>();
        private final Set<UUID> unsure = new HashSet<>();
        private State state = State.JOINING;
        private int ticksLeft;
        private int ticksTotal;
        private boolean broken;
        private int winner;
        private Optional<RaceCourse> course = Optional.empty();
        private List<Integer> positions = AT_START;

        private Live(Round round, Times times) {
            this.id = round.id();
            this.feeBps = round.feeBps();
            this.raceTicks = times.raceTicks();
            clock(times.joinTicks());
        }

        private void clock(int ticks) {
            ticksLeft = ticks;
            ticksTotal = ticks;
        }
    }

    private final Supplier<Times> times;
    private final RandomGenerator random;
    private final Map<Long, Pending> pending = new HashMap<>();
    private final Map<UUID, Long> heldUntil = new HashMap<>();
    private Optional<Live> live = Optional.empty();
    private Optional<Finish> finish = Optional.empty();
    private int finishTicksLeft;
    private boolean halted;
    private long now;
    private long operations;

    /** Times are read when a round opens. Closed means that recovery could not finish the last race. */
    public RaceSession(Supplier<Times> times, RandomGenerator random, boolean closed) {
        this.times = Objects.requireNonNull(times, "times");
        this.random = Objects.requireNonNull(random, "random");
        this.halted = closed;
    }

    public List<Event> tick() {
        now++;
        heldUntil.values().removeIf(until -> until <= now);
        List<Event> events = new ArrayList<>();
        if (finish.isPresent() && --finishTicksLeft == 0) {
            finish = Optional.empty();
            events.add(new Redraw());
        }
        if (!halted && live.isPresent()) {
            Live race = live.get();
            if (race.state == State.JOINING) {
                tickJoining(race, events);
            } else if (race.state == State.RUNNING) {
                tickRunning(race, events);
            }
        }
        return List.copyOf(events);
    }

    /** Shown is the round the player was looking at, empty for a new race. An empty answer means that the click is ignored. */
    public List<Event> enter(UUID player, Optional<UUID> shown, int pig, long amount) {
        Objects.requireNonNull(player, "player");
        if (pig < 1 || pig > RaceCourse.PIGS) {
            throw new IllegalArgumentException("Unknown pig: " + pig);
        }
        if (ignores(player)) {
            return List.of();
        }
        Optional<RoundResult.Status> refusal = refusal(player, shown);
        if (refusal.isPresent()) {
            return List.of(new Refused(player, refusal.get()));
        }
        RaceTarget target = shown.<RaceTarget>map(RaceTarget.Expected::new)
                .orElseGet(() -> new RaceTarget.Open(UUID.randomUUID()));
        UUID round = switch (target) {
            case RaceTarget.Expected expected -> expected.round();
            case RaceTarget.Open open -> open.newRound();
        };
        Entry entry = new Entry(player, seat(player).map(Seat::stake).orElse(0L));
        return List.of(submit(new Enter(round, ++operations, player, target, pig, amount), Optional.of(entry)));
    }

    public List<Event> takeBack(UUID player, UUID shown) {
        if (ignores(player)) {
            return List.of();
        }
        Optional<RoundResult.Status> refusal = refusal(player, Optional.of(shown));
        if (refusal.isEmpty() && seat(player).isEmpty()) {
            refusal = Optional.of(RoundResult.Status.NOT_FOUND);
        }
        if (refusal.isPresent()) {
            return List.of(new Refused(player, refusal.get()));
        }
        return List.of(leave(shown, player, EndReason.TOOK_BACK));
    }

    /** Everybody with a stake in the current round or with a write that is waiting. */
    public Set<UUID> players() {
        Set<UUID> players = new HashSet<>();
        live.ifPresent(race -> players.addAll(race.seats.keySet()));
        pending.values().forEach(waiting -> waiting.player().ifPresent(players::add));
        return Set.copyOf(players);
    }

    /** The player is gone from the server. After the lock is sent this changes nothing. */
    public List<Event> left(UUID player) {
        Optional<Pending> waiting = waitingFor(player);
        if (waiting.isPresent()) {
            waiting.get().entry().ifPresent(entry -> entry.leaveAfter = true);
            return List.of();
        }
        boolean open = live.filter(race -> race.state == State.JOINING || race.state == State.CLOSING).isPresent();
        if (halted || !open || seat(player).isEmpty()) {
            return List.of();
        }
        return List.of(leave(live.get().id, player, EndReason.LEFT));
    }

    /** Ignores an answer to anything but a write that is waiting. */
    public List<Event> answer(UUID round, long operation, RoundResult result) {
        Objects.requireNonNull(result, "result");
        Pending answered = pending.get(operation);
        if (answered == null || !answered.write().round().equals(round)) {
            return List.of();
        }
        pending.remove(operation);
        answered.player().ifPresent(this::hold);
        Optional<Round> saved = result.status() == RoundResult.Status.SUCCESS
                ? result.round().filter(stored -> stored.id().equals(round)) : Optional.empty();
        List<Event> events = new ArrayList<>();
        switch (answered.write()) {
            case Enter enter -> entered(enter, answered.entry().orElseThrow(), result.status(), saved, events);
            case Read read -> read(read, answered.entry().orElseThrow(), result.status(), saved, events);
            case Leave leave -> takenBack(leave, result.status(), saved, events);
            case Lock lock -> locked(lock, result.status(), saved, events);
            case Settle settle -> settled(settle, result.status(), saved, events);
            case Refund refund -> refunded(refund, answered.entry(), result.status(), saved, events);
        }
        lockWhenReady(events);
        return List.copyOf(events);
    }

    /** Ignores stake and take back of this player for a moment, for when their menu switches to another round. */
    public void hold(UUID player) {
        heldUntil.put(player, now + GUARD_TICKS);
    }

    /** DONE means that the last finish is still shown and no new round is open. */
    public State state() {
        if (halted) {
            return State.HALTED;
        }
        return live.map(race -> race.state).orElse(finish.isPresent() ? State.DONE : State.IDLE);
    }

    public Optional<UUID> round() {
        return live.map(race -> race.id);
    }

    public int ticksLeft() {
        return ticking().map(race -> race.ticksLeft).orElse(0);
    }

    public int ticksTotal() {
        return ticking().map(race -> race.ticksTotal).orElse(0);
    }

    public List<Integer> positions() {
        return live.map(race -> race.positions).orElse(AT_START);
    }

    public List<Seat> seats() {
        return live.map(race -> race.seats.values().stream().sorted(Comparator.comparingInt(Seat::seatNo)).toList())
                .orElse(List.of());
    }

    public Optional<Seat> seat(UUID player) {
        return live.map(race -> race.seats.get(player));
    }

    public boolean waiting(UUID player) {
        return waitingFor(player).isPresent();
    }

    public OptionalInt feeBps() {
        return live.isPresent() ? OptionalInt.of(live.get().feeBps) : OptionalInt.empty();
    }

    public Optional<Finish> finish() {
        return finish;
    }

    private void tickJoining(Live race, List<Event> events) {
        race.ticksLeft--;
        if (race.ticksLeft == 0) {
            race.state = State.CLOSING;
            lockWhenReady(events);
        }
        if (race.ticksLeft % TICKS_PER_SECOND == 0) {
            events.add(new Redraw());
        }
    }

    private void tickRunning(Live race, List<Event> events) {
        race.ticksLeft--;
        int tick = race.ticksTotal - race.ticksLeft;
        if (tick % FRAME_TICKS == 0 || race.ticksLeft == 0) {
            race.positions = race.course.orElseThrow().positions(tick);
            events.add(new Redraw());
        }
        if (race.ticksLeft == 0) {
            race.state = State.SETTLING;
            events.add(submit(new Settle(race.id, ++operations, race.winner)));
        }
    }

    private boolean ignores(UUID player) {
        return waiting(player) || heldUntil.getOrDefault(player, now) > now;
    }

    private Optional<RoundResult.Status> refusal(UUID player, Optional<UUID> shown) {
        if (halted) {
            return Optional.of(RoundResult.Status.UNAVAILABLE);
        }
        if (!shown.equals(round())) {
            hold(player);
            return Optional.of(RoundResult.Status.STALE_ROUND);
        }
        return live.filter(race -> race.state != State.JOINING).map(race -> RoundResult.Status.NOT_OPEN);
    }

    private void entered(Enter write, Entry entry, RoundResult.Status status, Optional<Round> saved, List<Event> events) {
        if (saved.isPresent()) {
            take(entry, saved.get(), events);
            return;
        }
        switch (status) {
            case UNAVAILABLE -> {
                events.add(new Refused(entry.player, status));
                halt(Optional.empty(), events);
            }
            // The stake may be saved although the write reported a failure.
            case SUCCESS, FAILED -> {
                if (halted) {
                    halt(Optional.of(entry.player), events);
                } else {
                    events.add(submit(new Read(write.round(), ++operations), Optional.of(entry)));
                }
            }
            default -> notEntered(write.round(), entry, status, events);
        }
    }

    private void read(Read write, Entry entry, RoundResult.Status status, Optional<Round> saved, List<Event> events) {
        if (saved.isPresent()) {
            take(entry, saved.get(), events);
        } else if (status == RoundResult.Status.NOT_FOUND) {
            notEntered(write.round(), entry, RoundResult.Status.FAILED, events);
        } else if (halted || status == RoundResult.Status.UNAVAILABLE) {
            halt(Optional.of(entry.player), events);
        } else if (current(write.round()).isPresent()) {
            live.get().unsure.add(entry.player);
            giveUp(live.get());
        } else {
            events.add(submit(new Refund(write.round(), ++operations, EndReason.NOT_SAVED), Optional.of(entry)));
        }
    }

    private void take(Entry entry, Round round, List<Event> events) {
        Optional<Seat> seat = round.seats().stream()
                .filter(held -> held.account().equals(entry.player) && held.state() == SeatState.HELD && held.stake() > entry.before)
                .findFirst();
        if (seat.isEmpty()) {
            notEntered(round.id(), entry, RoundResult.Status.FAILED, events);
            return;
        }
        boolean opens = !halted && live.isEmpty() && round.state() == RoundState.OPEN;
        if (opens) {
            live = Optional.of(new Live(round, times.get()));
        }
        current(round.id()).ifPresent(race -> race.seats.put(entry.player, seat.get()));
        if (halted || current(round.id()).isEmpty()) {
            halt(Optional.of(entry.player), events);
        } else if (entry.leaveAfter) {
            events.add(leave(round.id(), entry.player, EndReason.LEFT));
        } else {
            events.add(new Entered(round.id(), seat.get(), seat.get().stake() - entry.before));
            if (opens) {
                events.add(new Opened(round.id()));
            }
        }
    }

    private void notEntered(UUID round, Entry entry, RoundResult.Status status, List<Event> events) {
        // A failed top-up of a player who left still leaves their first stake in the race.
        if (entry.leaveAfter && !halted && current(round).isPresent() && seat(entry.player).isPresent()) {
            events.add(leave(round, entry.player, EndReason.LEFT));
        }
        events.add(new Refused(entry.player, status));
    }

    private void takenBack(Leave write, RoundResult.Status status, Optional<Round> saved, List<Event> events) {
        if (saved.isPresent()) {
            current(write.round()).ifPresent(race -> race.seats.remove(write.player()));
            saved.get().seats().stream().filter(seat -> seat.account().equals(write.player())).findFirst()
                    .ifPresent(seat -> events.add(new TakenBack(write.round(), seat)));
            if (saved.get().state() == RoundState.REFUNDED && current(write.round()).isPresent()) {
                live = Optional.empty();
            }
        } else if (status == RoundResult.Status.UNAVAILABLE) {
            halt(Optional.empty(), events);
        } else {
            current(write.round()).ifPresent(this::giveUp);
        }
    }

    private void locked(Lock write, RoundResult.Status status, Optional<Round> saved, List<Event> events) {
        if (saved.isEmpty()) {
            refundAfter(write.round(), status, events);
        } else if (saved.get().state() != RoundState.RUNNING) {
            end(saved.get(), events);
        } else if (!halted) {
            start(live.orElseThrow(), saved.get(), events);
        }
    }

    private void start(Live race, Round round, List<Event> events) {
        race.seats.clear();
        round.seats().stream().filter(seat -> seat.state() == SeatState.HELD)
                .forEach(seat -> race.seats.put(seat.account(), seat));
        race.winner = 1 + random.nextInt(RaceCourse.PIGS);
        race.course = Optional.of(RaceCourse.make(random, race.raceTicks));
        race.clock(race.raceTicks);
        race.state = State.RUNNING;
        events.add(new Started(round));
    }

    private void settled(Settle write, RoundResult.Status status, Optional<Round> saved, List<Event> events) {
        if (saved.isPresent()) {
            end(saved.get(), events);
        } else {
            refundAfter(write.round(), status, events);
        }
    }

    private void refunded(Refund write, Optional<Entry> entry, RoundResult.Status status, Optional<Round> saved,
            List<Event> events) {
        if (saved.isPresent() && entry.isPresent()) {
            events.add(new Ended(new Finish(saved.get(), staying(saved.get()), AT_START, List.of())));
        } else if (saved.isPresent()) {
            end(saved.get(), events);
        } else if (status == RoundResult.Status.NOT_FOUND && entry.isPresent()) {
            notEntered(write.round(), entry.get(), RoundResult.Status.FAILED, events);
        } else {
            halt(entry.map(unsaved -> unsaved.player), events);
        }
    }

    private void refundAfter(UUID round, RoundResult.Status status, List<Event> events) {
        if (status == RoundResult.Status.UNAVAILABLE) {
            halt(Optional.empty(), events);
        } else if (!halted) {
            events.add(submit(new Refund(round, ++operations, EndReason.NOT_SAVED)));
        }
    }

    /** Takes no more stakes; once nothing is being saved, everybody gets their coins back. */
    private void giveUp(Live race) {
        race.broken = true;
        race.state = State.CLOSING;
    }

    private void lockWhenReady(List<Event> events) {
        if (halted || live.isEmpty() || live.get().state != State.CLOSING) {
            return;
        }
        Live race = live.get();
        if (pending.values().stream().anyMatch(waiting -> waiting.write().round().equals(race.id))) {
            return;
        }
        race.state = State.LOCKING;
        events.add(submit(race.broken
                ? new Refund(race.id, ++operations, EndReason.NOT_SAVED) : new Lock(race.id, ++operations)));
    }

    private void end(Round round, List<Event> events) {
        Live race = live.orElseThrow();
        List<Seat> seats = staying(round);
        List<Integer> positions = race.positions;
        List<Integer> ranks = List.of();
        if (round.result().isPresent()) {
            int winner = round.result().getAsInt() - 1;
            positions = IntStream.range(0, RaceCourse.PIGS)
                    .mapToObj(pig -> pig == winner ? RaceCourse.TRACK : race.positions.get(pig)).toList();
            ranks = ranks(positions);
        }
        Finish ended = new Finish(round, seats, positions, ranks);
        finish = Optional.of(ended);
        finishTicksLeft = DONE_TICKS;
        live = Optional.empty();
        events.add(new Ended(ended));
        race.unsure.stream().filter(player -> seats.stream().noneMatch(seat -> seat.account().equals(player)))
                .forEach(player -> events.add(new Refused(player, RoundResult.Status.FAILED)));
    }

    private static List<Integer> ranks(List<Integer> positions) {
        return positions.stream().map(own -> 1 + (int) positions.stream().filter(other -> other > own).count()).toList();
    }

    private static List<Seat> staying(Round round) {
        return round.seats().stream()
                .filter(seat -> seat.reason().filter(why -> why == EndReason.TOOK_BACK || why == EndReason.LEFT).isEmpty())
                .toList();
    }

    /** The first time everybody with a stake is told, later only the player whose stake became known. */
    private void halt(Optional<UUID> player, List<Event> events) {
        Set<UUID> holders = new HashSet<>();
        player.ifPresent(holders::add);
        if (!halted) {
            live.ifPresent(race -> {
                holders.addAll(race.seats.keySet());
                holders.addAll(race.unsure);
            });
            halted = true;
            events.add(new Halted(Set.copyOf(holders)));
        } else if (!holders.isEmpty()) {
            events.add(new Halted(Set.copyOf(holders)));
        }
    }

    private Optional<Live> current(UUID round) {
        return live.filter(race -> race.id.equals(round));
    }

    private Optional<Live> ticking() {
        return live.filter(race -> !halted && (race.state == State.JOINING || race.state == State.RUNNING));
    }

    private Optional<Pending> waitingFor(UUID player) {
        return pending.values().stream().filter(waiting -> waiting.player().filter(player::equals).isPresent()).findFirst();
    }

    private Write leave(UUID round, UUID player, EndReason reason) {
        return submit(new Leave(round, ++operations, player, reason));
    }

    private Write submit(Write write) {
        return submit(write, Optional.empty());
    }

    private Write submit(Write write, Optional<Entry> entry) {
        pending.put(write.operation(), new Pending(write, entry));
        return write;
    }
}

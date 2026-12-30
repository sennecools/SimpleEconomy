package com.simpleeconomy.inventory;

import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.ReadWork;
import com.simpleeconomy.storage.StorageRejectedException;
import com.simpleeconomy.storage.Tx;
import com.simpleeconomy.storage.TxWork;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.IntStream;

public final class HandoffService {
    private static final Logger LOG = LoggerFactory.getLogger(HandoffService.class);
    private static final int MAX_BUSY_RETRIES = 5;
    private static final String CLAIM_PURPOSE = "claim";
    private static final String RECOVERY_PURPOSE = "recovery";

    private final Storage db;
    private final Executor mainThread;
    private final Consumer<InboxEvent> events;
    private final ConcurrentHashMap<UUID, UUID> inFlight = new ConcurrentHashMap<>();
    private final Set<UUID> unresolvedIds = ConcurrentHashMap.newKeySet();

    public HandoffService(DbExecutor db, Executor mainThread, Clock clock, Consumer<InboxEvent> events) {
        this(new DbStorage(Objects.requireNonNull(db, "db")), mainThread, clock, events);
    }

    HandoffService(Storage db, Executor mainThread, Clock clock, Consumer<InboxEvent> events) {
        this.db = Objects.requireNonNull(db, "db");
        this.mainThread = Objects.requireNonNull(mainThread, "mainThread");
        Objects.requireNonNull(clock, "clock");
        this.events = Objects.requireNonNull(events, "events");
    }

    public UUID addToInbox(Tx tx, UUID account, ItemLine line, InboxSource source, String sourceRef) throws SQLException {
        Objects.requireNonNull(tx, "tx");
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(line, "line");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(sourceRef, "sourceRef");
        UUID inboxId = UUID.randomUUID();
        insertInbox(tx, inboxId, account, line, source, sourceRef);
        publishAdded(tx, account, 1, source);
        return inboxId;
    }

    public CompletableFuture<List<InboxEntry>> inbox(UUID account) {
        Objects.requireNonNull(account, "account");
        return db.read("handoff.inbox", c -> {
            List<InboxEntry> entries = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT inbox_id, item_id, item_snbt, item_data_version, quantity, source, "
                    + "source_ref, state, created_at FROM inbox_items WHERE account_id = ? AND state = 'AVAILABLE' ORDER BY created_at, rowid")) {
                ps.setString(1, account.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        entries.add(new InboxEntry(UUID.fromString(rs.getString(1)), account,
                                new ItemKey(rs.getString(2), rs.getString(3), rs.getInt(4)), rs.getLong(5),
                                InboxSource.valueOf(rs.getString(6)), rs.getString(7), InboxState.valueOf(rs.getString(8)), rs.getLong(9)));
                    }
                }
            }
            return List.copyOf(entries);
        });
    }

    public <R> CompletableFuture<DepositResult<R>> depositFromPlayer(PlayerInventoryPort player, String purpose,
            List<TakeRequest> takes, DepositEffect<R> effect) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(purpose, "purpose");
        Objects.requireNonNull(effect, "effect");
        List<TakeRequest> requests = List.copyOf(takes);
        if (purpose.isBlank() || requests.isEmpty()) {
            throw new IllegalArgumentException("purpose must not be blank and takes must not be empty");
        }
        if (!player.isOnline()) {
            return CompletableFuture.completedFuture(DepositResult.of(DepositResult.Status.PLAYER_OFFLINE));
        }
        if (!ItemDataLimits.accepts(requests.stream().map(TakeRequest::item).toList())) {
            return CompletableFuture.completedFuture(DepositResult.of(DepositResult.Status.TOO_MUCH_DATA));
        }
        UUID account = player.playerId();
        UUID handoffId = UUID.randomUUID();
        if (inFlight.putIfAbsent(account, handoffId) != null) {
            return CompletableFuture.completedFuture(DepositResult.of(DepositResult.Status.IN_PROGRESS));
        }
        CompletableFuture<DepositResult<R>> out = new CompletableFuture<>();
        Flow<DepositResult<R>> flow = new Flow<>(player, account, handoffId, out);
        guard(flow, () -> {
            List<ItemLine> taken = requests.stream().map(r -> new ItemLine(r.item(), r.quantity())).toList();
            if (!hasAll(player, taken)) {
                flow.finish(DepositResult.of(DepositResult.Status.ITEMS_MISSING));
                return;
            }
            List<JournalCodec.Line> payload = taken.stream().map(l -> new JournalCodec.Line(Optional.empty(), l)).toList();
            submit("handoff.deposit.prepare", tx -> {
                insertJournal(tx, handoffId, account, HandoffDirection.FROM_PLAYER, purpose, HandoffState.PREPARED, payload, null);
                return Boolean.TRUE;
            }).whenCompleteAsync((ignored, error) -> guard(flow, () -> {
                if (error != null) {
                    flow.finish(DepositResult.of(depositStatus(classify(error, "handoff.deposit.prepare"))));
                    return;
                }
                takeFromPlayer(flow, requests, taken, effect);
            }), mainThread);
        });
        return out;
    }

    public CompletableFuture<ClaimResult> claim(PlayerInventoryPort player, List<UUID> inboxIds) {
        Objects.requireNonNull(player, "player");
        List<UUID> requested = List.copyOf(new LinkedHashSet<>(inboxIds));
        if (!player.isOnline()) {
            return CompletableFuture.completedFuture(ClaimResult.of(ClaimResult.Status.PLAYER_OFFLINE));
        }
        UUID account = player.playerId();
        UUID handoffId = UUID.randomUUID();
        if (inFlight.putIfAbsent(account, handoffId) != null) {
            return CompletableFuture.completedFuture(ClaimResult.of(ClaimResult.Status.IN_PROGRESS));
        }
        CompletableFuture<ClaimResult> out = new CompletableFuture<>();
        Flow<ClaimResult> flow = new Flow<>(player, account, handoffId, out);
        guard(flow, () -> submit("handoff.claim.prepare", tx -> reserve(tx, account, handoffId, requested))
                .whenCompleteAsync((lines, error) -> guard(flow, () -> {
                    if (error != null) {
                        flow.finish(ClaimResult.of(claimStatus(classify(error, "handoff.claim.prepare"))));
                    } else if (lines.isEmpty()) {
                        flow.finish(ClaimResult.of(ClaimResult.Status.NOTHING_TO_CLAIM));
                    } else {
                        giveToPlayer(flow, lines);
                    }
                }), mainThread));
        return out;
    }

    public CompletableFuture<RecoveryReport> recover(PlayerInventoryPort player) {
        Objects.requireNonNull(player, "player");
        if (!player.isOnline()) {
            return CompletableFuture.completedFuture(new RecoveryReport(0, 0, 0, 0));
        }
        UUID account = player.playerId();
        UUID busy = inFlight.get(account);
        Set<UUID> unresolvedBefore = Set.copyOf(unresolvedIds);
        Map<UUID, HandoffMarker> markers = new LinkedHashMap<>();
        for (HandoffMarker marker : player.markers()) {
            if (!marker.handoffId().equals(busy)) {
                markers.put(marker.handoffId(), marker);
            }
        }
        // The markers were read now, so they say nothing about an exchange that ends unresolved after this point.
        Predicate<UUID> recoverable = id -> !id.equals(busy) && !id.equals(inFlight.get(account))
                && (unresolvedBefore.contains(id) || !unresolvedIds.contains(id));
        return writeRetrying("handoff.recover", tx -> recoverTx(tx, account, markers, recoverable))
                .handleAsync((checked, error) -> {
                    if (error != null) {
                        classify(error, "handoff.recover");
                        return new RecoveryReport(0, 0, 0, 0);
                    }
                    if (!checked.committed().get()) {
                        LOG.error("Handoff recovery for {} was rolled back; markers kept", account);
                        return new RecoveryReport(0, 0, 0, 0);
                    }
                    RecoveryOutcome outcome = checked.value();
                    int cleared = clearMarkers(player, outcome.clear());
                    return new RecoveryReport(outcome.committedCount(), outcome.aborted(), outcome.returned(), cleared);
                }, mainThread);
    }

    /** Swaps two offers: two FROM_PLAYER journals and one transaction that settles both. The future never fails. */
    public <R> CompletableFuture<ExchangeResult<R>> exchange(UUID exchangeId, ExchangeSide first, ExchangeSide second,
            BooleanSupplier enterSettling, ExchangeWork<R> work) {
        Objects.requireNonNull(exchangeId, "exchangeId");
        Objects.requireNonNull(enterSettling, "enterSettling");
        Objects.requireNonNull(work, "work");
        Exchange<R> exchange = new Exchange<>(exchangeId, new Leg(first), new Leg(second), work);
        if (exchange.first.account.equals(exchange.second.account)) {
            throw new IllegalArgumentException("a player cannot exchange with themselves: " + exchange.first.account);
        }
        for (Leg leg : exchange.legs()) {
            if (!ItemDataLimits.accepts(leg.takes.stream().map(TakeRequest::item).toList())) {
                LOG.warn("Exchange {} refused: the offer of {} holds too much item data", exchangeId, leg.account);
                return CompletableFuture.completedFuture(nothingMoved(ExchangeResult.Cause.GATE));
            }
        }
        if (inFlight.putIfAbsent(exchange.first.account, exchange.first.handoffId) != null) {
            return CompletableFuture.completedFuture(nothingMoved(ExchangeResult.Cause.IN_PROGRESS));
        }
        if (inFlight.putIfAbsent(exchange.second.account, exchange.second.handoffId) != null) {
            inFlight.remove(exchange.first.account, exchange.first.handoffId);
            return CompletableFuture.completedFuture(nothingMoved(ExchangeResult.Cause.IN_PROGRESS));
        }
        guard(exchange, () -> prepareExchange(exchange, enterSettling));
        return exchange.out;
    }

    private <R> void prepareExchange(Exchange<R> exchange, BooleanSupplier enterSettling) {
        writeRetrying("handoff.exchange.prepare", tx -> {
            Optional<R> rejection = Objects.requireNonNull(exchange.work.check(tx), "rejection");
            if (rejection.isEmpty()) {
                for (Leg leg : exchange.legs()) {
                    List<JournalCodec.Line> payload = leg.lines.stream().map(l -> new JournalCodec.Line(Optional.empty(), l)).toList();
                    insertJournal(tx, leg.handoffId, leg.account, HandoffDirection.FROM_PLAYER, exchange.reference(),
                            HandoffState.PREPARED, payload, null);
                }
            }
            return rejection;
        }).whenCompleteAsync((checked, error) -> guard(exchange, () -> {
            if (error != null) {
                abortExchange(exchange, exchangeCause(classify(error, "handoff.exchange.prepare")));
            } else if (!checked.committed().get()) {
                LOG.error("Exchange {} check rolled back its transaction", exchange.id);
                abortExchange(exchange, ExchangeResult.Cause.FAILED);
            } else if (checked.value().isPresent()) {
                exchange.finish(new ExchangeResult<>(ExchangeResult.Outcome.NOTHING_MOVED, ExchangeResult.Cause.REJECTED,
                        checked.value(), false, List.of(), List.of()));
            } else {
                takeExchange(exchange, enterSettling);
            }
        }), mainThread);
    }

    private <R> void takeExchange(Exchange<R> exchange, BooleanSupplier enterSettling) {
        boolean entered;
        try {
            entered = exchange.first.player.isOnline() && exchange.second.player.isOnline() && enterSettling.getAsBoolean();
        } catch (RuntimeException e) {
            LOG.error("Exchange {} gate failed", exchange.id, e);
            abortExchange(exchange, ExchangeResult.Cause.FAILED);
            return;
        }
        if (!entered) {
            abortExchange(exchange, ExchangeResult.Cause.GATE);
            return;
        }
        exchange.settling = true;
        for (Leg leg : exchange.legs()) {
            ExchangeResult.Cause failure = takeLeg(leg);
            if (failure == ExchangeResult.Cause.NONE) {
                continue;
            }
            if (exchange.legs().stream().allMatch(l -> l.taken == null)) {
                abortExchange(exchange, failure);
            } else {
                returnExchange(exchange, failure);
            }
            return;
        }
        settleExchange(exchange);
    }

    private static ExchangeResult.Cause takeLeg(Leg leg) {
        if (leg.takes.isEmpty()) {
            return ExchangeResult.Cause.NONE;
        }
        try {
            if (!leg.player.takeAndPersist(leg.handoffId, leg.takes)) {
                return ExchangeResult.Cause.ITEMS_MISSING;
            }
        } catch (PersistException e) {
            LOG.warn("Handoff {} could not persist player {} after taking items: {}", leg.handoffId, leg.account, e.getMessage());
            return ExchangeResult.Cause.PERSIST_FAILED;
        } catch (RuntimeException e) {
            LOG.error("Handoff {} take failed unexpectedly for {}", leg.handoffId, leg.account, e);
            // Unreadable markers throw on from here, which ends the exchange as UNRESOLVED.
            leg.taken = leg.player.markers().stream().filter(m -> m.handoffId().equals(leg.handoffId)).findFirst().orElse(null);
            return ExchangeResult.Cause.FAILED;
        }
        leg.taken = new HandoffMarker(leg.handoffId, HandoffDirection.FROM_PLAYER, leg.lines);
        return ExchangeResult.Cause.NONE;
    }

    private <R> void settleExchange(Exchange<R> exchange) {
        writeRetrying("handoff.exchange.settle", tx -> {
            for (Leg leg : exchange.legs()) {
                HandoffState state = requireJournal(tx.connection(), leg.handoffId).state();
                if (state != HandoffState.PREPARED) {
                    throw new IllegalStateException("handoff " + leg.handoffId + " was resolved as " + state + " while in flight");
                }
            }
            Optional<R> rejection = Objects.requireNonNull(exchange.work.settle(tx), "rejection");
            if (rejection.isPresent()) {
                for (Leg leg : exchange.legs()) {
                    if (leg.lines.isEmpty()) {
                        abortTx(tx, leg.handoffId);
                    } else {
                        returnToInbox(tx, leg.account, leg.handoffId, leg.lines);
                        resolveJournal(tx, leg.handoffId, HandoffState.RETURNED_TO_INBOX, null);
                    }
                }
                return rejection;
            }
            receiveExchanged(tx, exchange, exchange.first, exchange.second.lines);
            receiveExchanged(tx, exchange, exchange.second, exchange.first.lines);
            for (Leg leg : exchange.legs()) {
                resolveJournal(tx, leg.handoffId, HandoffState.COMMITTED, quantities(leg.lines));
            }
            return rejection;
        }).whenCompleteAsync((checked, error) -> guard(exchange, () -> {
            if (error != null) {
                resolveExchange(exchange, exchangeCause(classify(error, "handoff.exchange.settle")), true);
            } else if (!checked.committed().get()) {
                LOG.error("Exchange {} settle rolled back its transaction", exchange.id);
                resolveExchange(exchange, ExchangeResult.Cause.FAILED, true);
            } else {
                clearTaken(exchange);
                exchange.finish(checked.value().isEmpty() ? exchange.done(true)
                        : exchange.returned(ExchangeResult.Cause.REJECTED, checked.value(), true));
            }
        }), mainThread);
    }

    private void receiveExchanged(Tx tx, Exchange<?> exchange, Leg receiver, List<ItemLine> lines) throws SQLException {
        List<ItemLine> merged = merge(lines);
        for (int i = 0; i < merged.size(); i++) {
            insertInbox(tx, exchange.inboxId(receiver, i), receiver.account, merged.get(i), InboxSource.HANDOFF_RETURN, exchange.reference());
        }
        if (!merged.isEmpty()) {
            publishAdded(tx, receiver.account, merged.size(), InboxSource.HANDOFF_RETURN);
        }
    }

    /** After a write without a sure answer the journals decide. Markers stay, as the commit may not be on disk yet. */
    private <R> void resolveExchange(Exchange<R> exchange, ExchangeResult.Cause cause, boolean mayReturn) {
        db.read("handoff.exchange.resolve", c -> List.of(requireJournal(c, exchange.first.handoffId).state(),
                requireJournal(c, exchange.second.handoffId).state())).whenCompleteAsync((states, error) -> guard(exchange, () -> {
            if (error != null) {
                classify(error, "handoff.exchange.resolve");
                exchange.unresolved(cause);
            } else if (states.stream().allMatch(s -> s == HandoffState.COMMITTED)) {
                exchange.finish(exchange.done(false));
            } else if (mayReturn && states.stream().allMatch(s -> s == HandoffState.PREPARED)) {
                returnExchange(exchange, cause);
            } else if (states.stream().allMatch(s -> s == HandoffState.RETURNED_TO_INBOX || s == HandoffState.ABORTED)) {
                exchange.finish(exchange.returned(cause, Optional.empty(), false));
            } else {
                exchange.unresolved(cause);
            }
        }), mainThread);
    }

    private <R> void returnExchange(Exchange<R> exchange, ExchangeResult.Cause cause) {
        writeRetrying("handoff.exchange.return", tx -> {
            for (Leg leg : exchange.legs()) {
                Map<UUID, HandoffMarker> marker = leg.taken == null ? Map.of() : Map.of(leg.handoffId, leg.taken);
                RecoveryOutcome outcome = recoverTx(tx, leg.account, marker, leg.handoffId::equals);
                if ((leg.taken == null ? outcome.aborted() : outcome.returned()) != 1) {
                    throw new IllegalStateException("handoff " + leg.handoffId + " could not be returned: " + outcome);
                }
            }
            return Boolean.TRUE;
        }).whenCompleteAsync((checked, error) -> guard(exchange, () -> {
            if (error != null) {
                classify(error, "handoff.exchange.return");
                resolveExchange(exchange, cause, false);
            } else if (!checked.committed().get()) {
                resolveExchange(exchange, cause, false);
            } else {
                clearTaken(exchange);
                exchange.finish(exchange.returned(cause, Optional.empty(), true));
            }
        }), mainThread);
    }

    private <R> void abortExchange(Exchange<R> exchange, ExchangeResult.Cause cause) {
        writeRetrying("handoff.exchange.abort", tx -> abortTx(tx, exchange.first.handoffId) + abortTx(tx, exchange.second.handoffId))
                .whenCompleteAsync((checked, error) -> guard(exchange, () -> {
                    if (error != null) {
                        LOG.warn("Exchange {} abort left to recovery: {}", exchange.id, classify(error, "handoff.exchange.abort"));
                    }
                    exchange.finish(nothingMoved(cause));
                }), mainThread);
    }

    private static <R> ExchangeResult<R> nothingMoved(ExchangeResult.Cause cause) {
        return new ExchangeResult<>(ExchangeResult.Outcome.NOTHING_MOVED, cause, Optional.empty(), false, List.of(), List.of());
    }

    private static void clearTaken(Exchange<?> exchange) {
        for (Leg leg : exchange.legs()) {
            if (leg.taken != null) {
                clearMarkers(leg.player, List.of(leg.handoffId));
            }
        }
    }

    private <R> void takeFromPlayer(Flow<DepositResult<R>> flow, List<TakeRequest> requests, List<ItemLine> taken,
            DepositEffect<R> effect) {
        if (!flow.player.isOnline()) {
            abort(flow, DepositResult.of(DepositResult.Status.PLAYER_OFFLINE));
            return;
        }
        boolean ok;
        try {
            ok = flow.player.takeAndPersist(flow.handoffId, requests);
        } catch (PersistException e) {
            LOG.warn("Handoff {} could not persist player {} after taking items: {}", flow.handoffId, flow.account, e.getMessage());
            abort(flow, DepositResult.of(DepositResult.Status.PERSIST_FAILED));
            return;
        } catch (RuntimeException e) {
            LOG.error("Handoff {} take failed unexpectedly for {}", flow.handoffId, flow.account, e);
            resolveAfterFailure(flow, DepositResult.of(DepositResult.Status.FAILED));
            return;
        }
        if (!ok) {
            abort(flow, DepositResult.of(DepositResult.Status.ITEMS_MISSING));
            return;
        }
        writeRetrying("handoff.deposit.commit", tx -> {
            Journal journal = requireJournal(tx.connection(), flow.handoffId);
            if (journal.state() != HandoffState.PREPARED) {
                return new DepositOutcome<R>(journal.state(), Optional.empty());
            }
            DepositDecision<R> decision = Objects.requireNonNull(effect.apply(tx, flow.handoffId, taken), "decision");
            if (decision.accepted()) {
                resolveJournal(tx, flow.handoffId, HandoffState.COMMITTED, quantities(taken));
                return new DepositOutcome<>(HandoffState.COMMITTED, decision.value());
            }
            returnToInbox(tx, flow.account, flow.handoffId, taken);
            resolveJournal(tx, flow.handoffId, HandoffState.RETURNED_TO_INBOX, null);
            return new DepositOutcome<>(HandoffState.RETURNED_TO_INBOX, decision.value());
        }).whenCompleteAsync((checked, error) -> guard(flow, () -> {
            if (error != null) {
                Failure failure = classify(error, "handoff.deposit.commit");
                if (failure == Failure.FAILED) {
                    returnAfterFailedCommit(flow, taken);
                } else {
                    LOG.warn("Handoff {} commit left to recovery: {}", flow.handoffId, failure);
                    flow.finish(DepositResult.of(depositStatus(failure)));
                }
                return;
            }
            if (!checked.committed().get()) {
                LOG.error("Deposit effect for handoff {} rolled back its transaction; returning items to inbox", flow.handoffId);
                returnAfterFailedCommit(flow, taken);
                return;
            }
            DepositOutcome<R> outcome = checked.value();
            switch (outcome.state()) {
                case COMMITTED -> {
                    clearMarker(flow);
                    flow.finish(new DepositResult<>(DepositResult.Status.ACCEPTED, outcome.value(), List.of()));
                }
                case RETURNED_TO_INBOX -> {
                    clearMarker(flow);
                    flow.finish(new DepositResult<>(DepositResult.Status.RETURNED_TO_INBOX, outcome.value(), taken));
                }
                default -> {
                    LOG.error("Handoff {} was resolved as {} while in flight", flow.handoffId, outcome.state());
                    flow.finish(DepositResult.of(DepositResult.Status.FAILED));
                }
            }
        }), mainThread);
    }

    private <R> void returnAfterFailedCommit(Flow<DepositResult<R>> flow, List<ItemLine> taken) {
        Map<UUID, HandoffMarker> marker = Map.of(flow.handoffId, new HandoffMarker(flow.handoffId, HandoffDirection.FROM_PLAYER, taken));
        writeRetrying("handoff.deposit.return", tx -> recoverTx(tx, flow.account, marker, flow.handoffId::equals))
                .whenCompleteAsync((checked, error) -> guard(flow, () -> {
                    if (error != null || !checked.committed().get() || checked.value().returned() != 1) {
                        if (error != null) {
                            classify(error, "handoff.deposit.return");
                        }
                        LOG.error("Handoff {} left to recovery after failed commit", flow.handoffId);
                        flow.finish(DepositResult.of(DepositResult.Status.FAILED));
                        return;
                    }
                    clearMarkers(flow.player, checked.value().clear());
                    flow.finish(new DepositResult<>(DepositResult.Status.RETURNED_TO_INBOX, Optional.empty(), taken));
                }), mainThread);
    }

    private void giveToPlayer(Flow<ClaimResult> flow, List<JournalCodec.Line> lines) {
        if (!flow.player.isOnline()) {
            abort(flow, ClaimResult.of(ClaimResult.Status.PLAYER_OFFLINE));
            return;
        }
        List<ItemLine> give = lines.stream().map(JournalCodec.Line::line).toList();
        List<Long> applied;
        try {
            applied = List.copyOf(flow.player.giveAndPersist(flow.handoffId, give));
        } catch (PersistException e) {
            LOG.warn("Handoff {} could not persist player {} after giving items: {}", flow.handoffId, flow.account, e.getMessage());
            abort(flow, ClaimResult.of(ClaimResult.Status.PERSIST_FAILED));
            return;
        } catch (RuntimeException e) {
            LOG.error("Handoff {} give failed unexpectedly for {}", flow.handoffId, flow.account, e);
            resolveAfterFailure(flow, ClaimResult.of(ClaimResult.Status.FAILED));
            return;
        }
        if (!validApplied(give, applied)) {
            LOG.error("Handoff {} adapter returned invalid applied quantities {}", flow.handoffId, applied);
            resolveAfterFailure(flow, ClaimResult.of(ClaimResult.Status.FAILED));
            return;
        }
        writeRetrying("handoff.claim.commit", tx -> {
            Journal journal = requireJournal(tx.connection(), flow.handoffId);
            if (journal.state() != HandoffState.PREPARED) {
                return journal.state();
            }
            commitToPlayer(tx, journal, applied);
            return HandoffState.COMMITTED;
        }).whenCompleteAsync((checked, error) -> guard(flow, () -> {
            if (error != null) {
                Failure failure = classify(error, "handoff.claim.commit");
                LOG.warn("Handoff {} claim commit left to recovery: {}", flow.handoffId, failure);
                flow.finish(ClaimResult.of(claimStatus(failure)));
                return;
            }
            if (!checked.committed().get() || checked.value() != HandoffState.COMMITTED) {
                LOG.error("Handoff {} claim commit ended as {}; left to recovery", flow.handoffId, checked.value());
                flow.finish(ClaimResult.of(ClaimResult.Status.FAILED));
                return;
            }
            clearMarker(flow);
            List<ItemLine> delivered = new ArrayList<>();
            List<ItemLine> remaining = new ArrayList<>();
            long total = 0;
            long given = 0;
            for (int i = 0; i < give.size(); i++) {
                ItemLine line = give.get(i);
                long a = applied.get(i);
                total += line.quantity();
                given += a;
                if (a > 0) {
                    delivered.add(new ItemLine(line.item(), a));
                }
                if (a < line.quantity()) {
                    remaining.add(new ItemLine(line.item(), line.quantity() - a));
                }
            }
            ClaimResult.Status status = given == total ? ClaimResult.Status.CLAIMED
                    : given == 0 ? ClaimResult.Status.NO_SPACE : ClaimResult.Status.PARTIAL;
            flow.finish(new ClaimResult(status, delivered, remaining));
        }), mainThread);
    }

    private <T> void abort(Flow<T> flow, T result) {
        writeRetrying("handoff.abort", tx -> abortTx(tx, flow.handoffId)).whenCompleteAsync((checked, error) -> guard(flow, () -> {
            if (error != null) {
                LOG.warn("Handoff {} abort left to recovery: {}", flow.handoffId, classify(error, "handoff.abort"));
            }
            flow.finish(result);
        }), mainThread);
    }

    private <T> void resolveAfterFailure(Flow<T> flow, T result) {
        Map<UUID, HandoffMarker> markers = new LinkedHashMap<>();
        try {
            for (HandoffMarker marker : flow.player.markers()) {
                if (marker.handoffId().equals(flow.handoffId)) {
                    markers.put(marker.handoffId(), marker);
                }
            }
        } catch (RuntimeException e) {
            LOG.error("Handoff {} markers unreadable; left to recovery", flow.handoffId, e);
            flow.finish(result);
            return;
        }
        writeRetrying("handoff.resolve", tx -> recoverTx(tx, flow.account, markers, flow.handoffId::equals))
                .whenCompleteAsync((checked, error) -> guard(flow, () -> {
                    if (error != null) {
                        LOG.error("Handoff {} left to recovery: {}", flow.handoffId, classify(error, "handoff.resolve"));
                    } else if (checked.committed().get()) {
                        clearMarkers(flow.player, checked.value().clear());
                    }
                    flow.finish(result);
                }), mainThread);
    }

    private RecoveryOutcome recoverTx(Tx tx, UUID account, Map<UUID, HandoffMarker> markers, Predicate<UUID> include) throws SQLException {
        Set<UUID> clear = new LinkedHashSet<>();
        Set<UUID> seen = new LinkedHashSet<>();
        int done = 0;
        int aborted = 0;
        int returned = 0;
        for (Journal journal : preparedJournals(tx.connection(), account)) {
            if (!include.test(journal.id())) {
                continue;
            }
            seen.add(journal.id());
            HandoffMarker marker = markers.get(journal.id());
            if (marker == null) {
                abortTx(tx, journal.id());
                aborted++;
                continue;
            }
            if (marker.direction() != journal.direction()) {
                LOG.error("Handoff {} marker direction {} disagrees with journal {}; skipped", journal.id(), marker.direction(), journal.direction());
                continue;
            }
            if (journal.direction() == HandoffDirection.TO_PLAYER) {
                Optional<List<Long>> applied = distribute(journal.payload(), marker.lines());
                if (applied.isEmpty()) {
                    LOG.error("Handoff {} marker lines {} do not fit its payload; skipped", journal.id(), marker.lines());
                    continue;
                }
                commitToPlayer(tx, journal, applied.get());
                done++;
            } else {
                returnToInbox(tx, account, journal.id(), marker.lines());
                resolveJournal(tx, journal.id(), HandoffState.RETURNED_TO_INBOX, null);
                returned++;
            }
            clear.add(journal.id());
        }
        for (HandoffMarker marker : markers.values()) {
            UUID id = marker.handoffId();
            if (seen.contains(id) || !include.test(id)) {
                continue;
            }
            Optional<Journal> journal = loadJournal(tx.connection(), id);
            if (journal.isPresent()) {
                if (journal.get().state() != HandoffState.PREPARED) {
                    clear.add(id);
                }
            } else if (marker.direction() == HandoffDirection.FROM_PLAYER) {
                List<JournalCodec.Line> payload = new ArrayList<>();
                for (int i = 0; i < marker.lines().size(); i++) {
                    payload.add(new JournalCodec.Line(Optional.of(returnInboxId(id, i)), marker.lines().get(i)));
                }
                insertJournal(tx, id, account, HandoffDirection.FROM_PLAYER, RECOVERY_PURPOSE, HandoffState.RETURNED_TO_INBOX, payload, null);
                returnToInbox(tx, account, id, marker.lines());
                returned++;
                clear.add(id);
            } else {
                LOG.warn("Handoff {} has a TO_PLAYER marker without a journal row; clearing it", id);
                clear.add(id);
            }
        }
        return new RecoveryOutcome(done, aborted, returned, List.copyOf(clear));
    }

    private List<JournalCodec.Line> reserve(Tx tx, UUID account, UUID handoffId, List<UUID> requested) throws SQLException {
        Connection c = tx.connection();
        List<JournalCodec.Line> lines = new ArrayList<>();
        String columns = "SELECT inbox_id, item_id, item_snbt, item_data_version, quantity FROM inbox_items ";
        if (requested.isEmpty()) {
            try (PreparedStatement ps = c.prepareStatement(columns + "WHERE account_id = ? AND state = 'AVAILABLE' ORDER BY created_at, rowid")) {
                ps.setString(1, account.toString());
                readInboxLines(ps, lines);
            }
        } else {
            try (PreparedStatement ps = c.prepareStatement(columns + "WHERE inbox_id = ? AND account_id = ? AND state = 'AVAILABLE'")) {
                for (UUID id : requested) {
                    ps.setString(1, id.toString());
                    ps.setString(2, account.toString());
                    readInboxLines(ps, lines);
                }
            }
        }
        if (lines.isEmpty()) {
            return List.of();
        }
        insertJournal(tx, handoffId, account, HandoffDirection.TO_PLAYER, CLAIM_PURPOSE, HandoffState.PREPARED, lines, null);
        try (PreparedStatement ps = c.prepareStatement("UPDATE inbox_items SET state = 'RESERVED', handoff_id = ?, updated_at = ? "
                + "WHERE inbox_id = ? AND state = 'AVAILABLE'")) {
            for (JournalCodec.Line line : lines) {
                ps.setString(1, handoffId.toString());
                ps.setLong(2, tx.now());
                ps.setString(3, line.inboxId().orElseThrow().toString());
                expectOne(ps.executeUpdate(), "reserve inbox row");
            }
        }
        return List.copyOf(lines);
    }

    private static void readInboxLines(PreparedStatement ps, List<JournalCodec.Line> lines) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                lines.add(new JournalCodec.Line(Optional.of(UUID.fromString(rs.getString(1))),
                        new ItemLine(new ItemKey(rs.getString(2), rs.getString(3), rs.getInt(4)), rs.getLong(5))));
            }
        }
    }

    private void commitToPlayer(Tx tx, Journal journal, List<Long> applied) throws SQLException {
        List<JournalCodec.Line> payload = journal.payload();
        if (applied.size() != payload.size()) {
            throw new IllegalStateException("applied size mismatch for handoff " + journal.id());
        }
        Connection c = tx.connection();
        for (int i = 0; i < payload.size(); i++) {
            JournalCodec.Line line = payload.get(i);
            long a = applied.get(i);
            String inboxId = line.inboxId().orElseThrow(() -> new IllegalStateException("TO_PLAYER line without inbox id")).toString();
            boolean full = a == line.line().quantity();
            String sql = full
                    ? "UPDATE inbox_items SET state = 'CLAIMED', updated_at = ? WHERE inbox_id = ? AND handoff_id = ? AND state = 'RESERVED'"
                    : "UPDATE inbox_items SET quantity = quantity - ?, state = 'AVAILABLE', handoff_id = NULL, updated_at = ? "
                            + "WHERE inbox_id = ? AND handoff_id = ? AND state = 'RESERVED'";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                int p = 1;
                if (!full) {
                    ps.setLong(p++, a);
                }
                ps.setLong(p++, tx.now());
                ps.setString(p++, inboxId);
                ps.setString(p, journal.id().toString());
                expectOne(ps.executeUpdate(), "settle reserved inbox row");
            }
        }
        resolveJournal(tx, journal.id(), HandoffState.COMMITTED, applied);
    }

    private static int abortTx(Tx tx, UUID handoffId) throws SQLException {
        Connection c = tx.connection();
        try (PreparedStatement ps = c.prepareStatement("UPDATE handoff_journal SET state = 'ABORTED', resolved_at = ? "
                + "WHERE handoff_id = ? AND state = 'PREPARED'")) {
            ps.setLong(1, tx.now());
            ps.setString(2, handoffId.toString());
            if (ps.executeUpdate() == 0) {
                return 0;
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE inbox_items SET state = 'AVAILABLE', handoff_id = NULL, updated_at = ? "
                + "WHERE handoff_id = ? AND state = 'RESERVED'")) {
            ps.setLong(1, tx.now());
            ps.setString(2, handoffId.toString());
            ps.executeUpdate();
        }
        return 1;
    }

    private void returnToInbox(Tx tx, UUID account, UUID handoffId, List<ItemLine> lines) throws SQLException {
        for (int i = 0; i < lines.size(); i++) {
            insertInbox(tx, returnInboxId(handoffId, i), account, lines.get(i), InboxSource.HANDOFF_RETURN, handoffId.toString());
        }
        if (!lines.isEmpty()) {
            publishAdded(tx, account, lines.size(), InboxSource.HANDOFF_RETURN);
        }
    }

    private static UUID returnInboxId(UUID handoffId, int index) {
        return UUID.nameUUIDFromBytes(("simpleeconomy:handoff-return:" + handoffId + ":" + index).getBytes(StandardCharsets.UTF_8));
    }

    private static void insertInbox(Tx tx, UUID inboxId, UUID account, ItemLine line, InboxSource source, String sourceRef) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement("INSERT INTO inbox_items (inbox_id, account_id, item_id, item_snbt, "
                + "item_data_version, quantity, source, source_ref, state, handoff_id, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'AVAILABLE', NULL, ?, ?)")) {
            ps.setString(1, inboxId.toString());
            ps.setString(2, account.toString());
            ps.setString(3, line.item().itemId());
            ps.setString(4, line.item().snbt());
            ps.setInt(5, line.item().dataVersion());
            ps.setLong(6, line.quantity());
            ps.setString(7, source.name());
            ps.setString(8, sourceRef);
            ps.setLong(9, tx.now());
            ps.setLong(10, tx.now());
            ps.executeUpdate();
        }
    }

    private static void insertJournal(Tx tx, UUID handoffId, UUID account, HandoffDirection direction, String purpose,
            HandoffState state, List<JournalCodec.Line> payload, List<Long> applied) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement("INSERT INTO handoff_journal (handoff_id, account_id, direction, "
                + "purpose, state, payload, applied, created_at, resolved_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, handoffId.toString());
            ps.setString(2, account.toString());
            ps.setString(3, direction.name());
            ps.setString(4, purpose);
            ps.setString(5, state.name());
            ps.setString(6, JournalCodec.writePayload(payload));
            ps.setString(7, applied == null ? null : JournalCodec.writeApplied(applied));
            ps.setLong(8, tx.now());
            if (state == HandoffState.PREPARED) {
                ps.setNull(9, java.sql.Types.INTEGER);
            } else {
                ps.setLong(9, tx.now());
            }
            ps.executeUpdate();
        }
    }

    private static void resolveJournal(Tx tx, UUID handoffId, HandoffState state, List<Long> applied) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement("UPDATE handoff_journal SET state = ?, applied = ?, resolved_at = ? "
                + "WHERE handoff_id = ? AND state = 'PREPARED'")) {
            ps.setString(1, state.name());
            ps.setString(2, applied == null ? null : JournalCodec.writeApplied(applied));
            ps.setLong(3, tx.now());
            ps.setString(4, handoffId.toString());
            expectOne(ps.executeUpdate(), "resolve journal");
        }
    }

    private static Optional<Journal> loadJournal(Connection c, UUID handoffId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT handoff_id, account_id, direction, state, payload "
                + "FROM handoff_journal WHERE handoff_id = ?")) {
            ps.setString(1, handoffId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(journal(rs)) : Optional.empty();
            }
        }
    }

    private static Journal requireJournal(Connection c, UUID handoffId) throws SQLException {
        return loadJournal(c, handoffId).orElseThrow(() -> new IllegalStateException("journal missing " + handoffId));
    }

    private static List<Journal> preparedJournals(Connection c, UUID account) throws SQLException {
        List<Journal> journals = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT handoff_id, account_id, direction, state, payload FROM handoff_journal "
                + "WHERE account_id = ? AND state = 'PREPARED' ORDER BY created_at, rowid")) {
            ps.setString(1, account.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    journals.add(journal(rs));
                }
            }
        }
        return journals;
    }

    private static Journal journal(ResultSet rs) throws SQLException {
        return new Journal(UUID.fromString(rs.getString(1)), UUID.fromString(rs.getString(2)), HandoffDirection.valueOf(rs.getString(3)),
                HandoffState.valueOf(rs.getString(4)), JournalCodec.readPayload(rs.getString(5)));
    }

    static Optional<List<Long>> distribute(List<JournalCodec.Line> payload, List<ItemLine> markerLines) {
        Map<ItemKey, Long> left = new LinkedHashMap<>();
        for (ItemLine line : markerLines) {
            left.merge(line.item(), line.quantity(), Math::addExact);
        }
        List<Long> applied = new ArrayList<>();
        for (JournalCodec.Line line : payload) {
            long available = left.getOrDefault(line.line().item(), 0L);
            long a = Math.min(available, line.line().quantity());
            left.put(line.line().item(), available - a);
            applied.add(a);
        }
        return left.values().stream().allMatch(v -> v == 0) ? Optional.of(List.copyOf(applied)) : Optional.empty();
    }

    private static boolean validApplied(List<ItemLine> lines, List<Long> applied) {
        if (applied.size() != lines.size()) {
            return false;
        }
        for (int i = 0; i < lines.size(); i++) {
            Long a = applied.get(i);
            if (a == null || a < 0 || a > lines.get(i).quantity()) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasAll(PlayerInventoryPort player, List<ItemLine> lines) {
        Map<ItemKey, Long> needed = new LinkedHashMap<>();
        for (ItemLine line : lines) {
            needed.merge(line.item(), line.quantity(), Math::addExact);
        }
        return needed.entrySet().stream().allMatch(e -> player.count(e.getKey()) >= e.getValue());
    }

    private static List<ItemLine> merge(List<ItemLine> lines) {
        Map<ItemKey, Long> merged = new LinkedHashMap<>();
        for (ItemLine line : lines) {
            merged.merge(line.item(), line.quantity(), Math::addExact);
        }
        return merged.entrySet().stream().map(e -> new ItemLine(e.getKey(), e.getValue())).toList();
    }

    private static List<Long> quantities(List<ItemLine> lines) {
        return lines.stream().map(ItemLine::quantity).toList();
    }

    private static void expectOne(int updated, String what) {
        if (updated != 1) {
            throw new IllegalStateException(what + ": expected 1 row, got " + updated);
        }
    }

    private void publishAdded(Tx tx, UUID account, int lines, InboxSource source) {
        tx.afterCommit(() -> mainThread.execute(() -> {
            try {
                events.accept(new InboxEvent.ItemsAdded(account, lines, source));
            } catch (RuntimeException e) {
                LOG.error("Inbox event listener failed", e);
            }
        }));
    }

    private void clearMarker(Flow<?> flow) {
        clearMarkers(flow.player, List.of(flow.handoffId));
    }

    private static int clearMarkers(PlayerInventoryPort player, List<UUID> ids) {
        int cleared = 0;
        for (UUID id : ids) {
            try {
                player.clearMarker(id);
                cleared++;
            } catch (RuntimeException e) {
                LOG.error("Clearing handoff marker {} failed; recovery will retry", id, e);
            }
        }
        return cleared;
    }

    private <T> CompletableFuture<T> submit(String operation, TxWork<T> work) {
        try {
            return db.write(operation, work);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private <T> CompletableFuture<Checked<T>> writeRetrying(String operation, TxWork<T> work) {
        CompletableFuture<Checked<T>> out = new CompletableFuture<>();
        attempt(operation, tx -> {
            AtomicBoolean committed = new AtomicBoolean();
            tx.afterCommit(() -> committed.set(true));
            return new Checked<>(work.run(tx), committed);
        }, 0, out);
        return out;
    }

    private <T> void attempt(String operation, TxWork<T> work, int retries, CompletableFuture<T> out) {
        submit(operation, work).whenComplete((value, error) -> {
            if (error == null) {
                out.complete(value);
            } else if (retries < MAX_BUSY_RETRIES && isBusy(error)) {
                mainThread.execute(() -> attempt(operation, work, retries + 1, out));
            } else {
                out.completeExceptionally(error);
            }
        });
    }

    private <T> void guard(Flow<T> flow, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException e) {
            LOG.error("Handoff {} failed unexpectedly for {}", flow.handoffId, flow.account, e);
            flow.fail(e);
        }
    }

    private <R> void guard(Exchange<R> exchange, Runnable step) {
        try {
            step.run();
        } catch (VirtualMachineError e) {
            throw e;
        } catch (RuntimeException | Error e) {
            LOG.error("Exchange {} failed unexpectedly", exchange.id, e);
            if (exchange.settling) {
                exchange.unresolved(ExchangeResult.Cause.FAILED);
            } else {
                exchange.finish(nothingMoved(ExchangeResult.Cause.FAILED));
            }
        }
    }

    private static Throwable unwrap(Throwable error) {
        Throwable t = error;
        while ((t instanceof CompletionException || t instanceof ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    private static boolean isBusy(Throwable error) {
        return unwrap(error) instanceof StorageRejectedException r && r.reason() == StorageRejectedException.Reason.BUSY;
    }

    private static Failure classify(Throwable error, String operation) {
        Throwable t = unwrap(error);
        if (t instanceof StorageRejectedException r) {
            return r.reason() == StorageRejectedException.Reason.BUSY ? Failure.BUSY : Failure.UNAVAILABLE;
        }
        LOG.error("{} failed", operation, t);
        return Failure.FAILED;
    }

    private static DepositResult.Status depositStatus(Failure failure) {
        return switch (failure) {
            case BUSY -> DepositResult.Status.BUSY;
            case UNAVAILABLE -> DepositResult.Status.UNAVAILABLE;
            case FAILED -> DepositResult.Status.FAILED;
        };
    }

    private static ClaimResult.Status claimStatus(Failure failure) {
        return switch (failure) {
            case BUSY -> ClaimResult.Status.BUSY;
            case UNAVAILABLE -> ClaimResult.Status.UNAVAILABLE;
            case FAILED -> ClaimResult.Status.FAILED;
        };
    }

    private static ExchangeResult.Cause exchangeCause(Failure failure) {
        return switch (failure) {
            case BUSY -> ExchangeResult.Cause.BUSY;
            case UNAVAILABLE -> ExchangeResult.Cause.UNAVAILABLE;
            case FAILED -> ExchangeResult.Cause.FAILED;
        };
    }

    /** The part of {@link DbExecutor} used here, so a test can commit and then report an error. */
    interface Storage {
        <T> CompletableFuture<T> write(String operation, TxWork<T> work);

        <T> CompletableFuture<T> read(String operation, ReadWork<T> work);
    }

    private record DbStorage(DbExecutor db) implements Storage {
        @Override
        public <T> CompletableFuture<T> write(String operation, TxWork<T> work) {
            return db.write(operation, work);
        }

        @Override
        public <T> CompletableFuture<T> read(String operation, ReadWork<T> work) {
            return db.read(operation, work);
        }
    }

    private enum Failure { BUSY, UNAVAILABLE, FAILED }

    private record Journal(UUID id, UUID account, HandoffDirection direction, HandoffState state, List<JournalCodec.Line> payload) {}

    private record Checked<T>(T value, AtomicBoolean committed) {}

    private record DepositOutcome<R>(HandoffState state, Optional<R> value) {}

    private record RecoveryOutcome(int committedCount, int aborted, int returned, List<UUID> clear) {}

    private final class Flow<T> {
        final PlayerInventoryPort player;
        final UUID account;
        final UUID handoffId;
        private final CompletableFuture<T> out;

        Flow(PlayerInventoryPort player, UUID account, UUID handoffId, CompletableFuture<T> out) {
            this.player = player;
            this.account = account;
            this.handoffId = handoffId;
            this.out = out;
        }

        void finish(T value) {
            inFlight.remove(account, handoffId);
            out.complete(value);
        }

        void fail(Throwable error) {
            inFlight.remove(account, handoffId);
            out.completeExceptionally(error);
        }
    }

    private static final class Leg {
        final PlayerInventoryPort player;
        final UUID account;
        final UUID handoffId = UUID.randomUUID();
        final List<TakeRequest> takes;
        final List<ItemLine> lines;
        HandoffMarker taken;

        Leg(ExchangeSide side) {
            this.player = side.player();
            this.account = player.playerId();
            this.takes = side.takes();
            this.lines = takes.stream().map(t -> new ItemLine(t.item(), t.quantity())).toList();
        }
    }

    private final class Exchange<R> {
        final UUID id;
        final Leg first;
        final Leg second;
        final ExchangeWork<R> work;
        final CompletableFuture<ExchangeResult<R>> out = new CompletableFuture<>();
        boolean settling;

        Exchange(UUID id, Leg first, Leg second, ExchangeWork<R> work) {
            this.id = id;
            this.first = first;
            this.second = second;
            this.work = work;
        }

        List<Leg> legs() {
            return List.of(first, second);
        }

        String reference() {
            return "trade:" + id;
        }

        UUID inboxId(Leg receiver, int index) {
            String side = receiver == first ? "first" : "second";
            return UUID.nameUUIDFromBytes(("simpleeconomy:trade:" + id + ":" + side + ":" + index).getBytes(StandardCharsets.UTF_8));
        }

        ExchangeResult<R> done(boolean deliverNow) {
            return new ExchangeResult<>(ExchangeResult.Outcome.DONE, ExchangeResult.Cause.NONE, Optional.empty(), deliverNow,
                    received(first, second), received(second, first));
        }

        ExchangeResult<R> returned(ExchangeResult.Cause cause, Optional<R> rejection, boolean deliverNow) {
            return new ExchangeResult<>(ExchangeResult.Outcome.RETURNED, cause, rejection, deliverNow, returnedRows(first), returnedRows(second));
        }

        void unresolved(ExchangeResult.Cause cause) {
            LOG.error("Exchange {} left to recovery with handoffs {} and {}: {}", id, first.handoffId, second.handoffId, cause);
            unresolvedIds.add(first.handoffId);
            unresolvedIds.add(second.handoffId);
            finish(new ExchangeResult<>(ExchangeResult.Outcome.UNRESOLVED, cause, Optional.empty(), false, List.of(), List.of()));
        }

        void finish(ExchangeResult<R> result) {
            for (Leg leg : legs()) {
                inFlight.remove(leg.account, leg.handoffId);
            }
            out.complete(result);
        }

        private List<UUID> received(Leg receiver, Leg giver) {
            return IntStream.range(0, merge(giver.lines).size()).mapToObj(i -> inboxId(receiver, i)).toList();
        }

        private static List<UUID> returnedRows(Leg leg) {
            int rows = leg.taken == null ? 0 : leg.taken.lines().size();
            return IntStream.range(0, rows).mapToObj(i -> returnInboxId(leg.handoffId, i)).toList();
        }
    }
}

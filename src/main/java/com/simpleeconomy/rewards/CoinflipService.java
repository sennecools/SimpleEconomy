package com.simpleeconomy.rewards;

import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.api.TransactionType;
import com.simpleeconomy.config.CoinflipSettings;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.economy.LedgerRequest;
import com.simpleeconomy.economy.PostResult;
import com.simpleeconomy.economy.Posting;
import com.simpleeconomy.economy.SystemAccounts;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;
import com.simpleeconomy.storage.Tx;
import com.simpleeconomy.storage.TxWork;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

public final class CoinflipService {

    private static final Logger LOG = LoggerFactory.getLogger(CoinflipService.class);
    private static final String COLUMNS = "challenge_id, creator_id, target_id, acceptor_id, stake, creator_side, state, "
            + "outcome, winner_id, fee, created_at, expires_at, resolved_at";

    private final DbExecutor db;
    private final EconomyService economy;
    private final Supplier<EconomyConfig> config;
    private final Clock clock;
    private final RandomGenerator random;
    private final Consumer<CoinflipEvent> events;
    private final Set<UUID> expiring = ConcurrentHashMap.newKeySet();
    private final Set<UUID> refundWarned = ConcurrentHashMap.newKeySet();
    private volatile Map<UUID, CoinflipChallenge> open = Map.of();

    public CoinflipService(DbExecutor db, EconomyService economy, Supplier<EconomyConfig> config, Clock clock,
                           RandomGenerator random, Consumer<CoinflipEvent> events) {
        this.db = Objects.requireNonNull(db, "db");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.config = Objects.requireNonNull(config, "config");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.random = Objects.requireNonNull(random, "random");
        this.events = Objects.requireNonNull(events, "events");
    }

    public void start() throws StorageException {
        long now = clock.millis();
        List<UUID> overdue = db.readBlocking("coinflip.start.overdue", connection -> {
            List<UUID> ids = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT challenge_id FROM coinflip_challenges WHERE state = 'OPEN' AND expires_at <= ?")) {
                select.setLong(1, now);
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        ids.add(UUID.fromString(rows.getString(1)));
                    }
                }
            }
            return ids;
        });
        for (UUID id : overdue) {
            CoinflipResult result = db.writeBlocking("coinflip.expire", tx -> expire(tx, id));
            warnIfRefundFailed(id, result);
        }
        open = db.readBlocking("coinflip.start.load", connection -> {
            Map<UUID, CoinflipChallenge> loaded = new HashMap<>();
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT " + COLUMNS + " FROM coinflip_challenges WHERE state = 'OPEN'");
                 ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    CoinflipChallenge challenge = read(rows);
                    loaded.put(challenge.challengeId(), challenge);
                }
            }
            return Map.copyOf(loaded);
        });
    }

    public CompletableFuture<CoinflipResult> create(UUID creator, Optional<UUID> target, long stake, CoinSide side) {
        Objects.requireNonNull(creator, "creator");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(side, "side");
        CoinflipSettings settings = config.get().coinflip();
        if (!settings.enabled()) {
            return done(CoinflipResult.Status.DISABLED);
        }
        if (stake < settings.minStake() || stake > settings.maxStake() || stake > Long.MAX_VALUE / 2) {
            return done(CoinflipResult.Status.INVALID_STAKE);
        }
        if (SystemAccounts.isSystem(creator) || target.filter(t -> t.equals(creator) || SystemAccounts.isSystem(t)).isPresent()) {
            return done(CoinflipResult.Status.NOT_ALLOWED);
        }
        return submit("coinflip.create", tx -> create(tx, creator, target, stake, side, settings), false);
    }

    public CompletableFuture<CoinflipResult> accept(UUID acceptor, UUID challengeId) {
        Objects.requireNonNull(acceptor, "acceptor");
        Objects.requireNonNull(challengeId, "challengeId");
        CoinflipSettings settings = config.get().coinflip();
        if (!settings.enabled()) {
            return done(CoinflipResult.Status.DISABLED);
        }
        if (SystemAccounts.isSystem(acceptor)) {
            return done(CoinflipResult.Status.NOT_ALLOWED);
        }
        return submit("coinflip.accept", tx -> accept(tx, acceptor, challengeId, settings), true);
    }

    public CompletableFuture<CoinflipResult> cancel(UUID creator, UUID challengeId) {
        Objects.requireNonNull(creator, "creator");
        Objects.requireNonNull(challengeId, "challengeId");
        return submit("coinflip.cancel", tx -> cancel(tx, creator, challengeId), true);
    }

    /** Closes a targeted challenge for its target and refunds the creator. */
    public CompletableFuture<CoinflipResult> decline(UUID target, UUID challengeId) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(challengeId, "challengeId");
        return submit("coinflip.decline", tx -> decline(tx, target, challengeId), true);
    }

    public CompletableFuture<Integer> expireDue() {
        long now = clock.millis();
        List<CompletableFuture<Boolean>> expirations = new ArrayList<>();
        for (CoinflipChallenge challenge : open.values()) {
            UUID id = challenge.challengeId();
            if (challenge.expiresAt() > now || !expiring.add(id)) {
                continue;
            }
            expirations.add(submit("coinflip.expire", tx -> expire(tx, id), true).handle((result, error) -> {
                expiring.remove(id);
                if (error != null) {
                    LOG.error("Coinflip {} expiry failed", id, error);
                    return false;
                }
                warnIfRefundFailed(id, result);
                return result.status() == CoinflipResult.Status.SUCCESS;
            }));
        }
        return CompletableFuture.allOf(expirations.toArray(CompletableFuture[]::new))
                .thenApply(ignored -> (int) expirations.stream().filter(CompletableFuture::join).count());
    }

    public List<CoinflipChallenge> openChallenges() {
        long now = clock.millis();
        return open.values().stream()
                .filter(challenge -> challenge.expiresAt() > now)
                .sorted(Comparator.comparingLong(CoinflipChallenge::createdAt).thenComparing(CoinflipChallenge::challengeId))
                .toList();
    }

    /** The open challenge made for exactly this player; public challenges are no invitation. */
    public Optional<CoinflipChallenge> openInvitation(UUID target, UUID challengeId) {
        return Optional.ofNullable(open.get(challengeId))
                .filter(challenge -> challenge.expiresAt() > clock.millis())
                .filter(challenge -> challenge.target().filter(target::equals).isPresent());
    }

    private CompletableFuture<CoinflipResult> submit(String operation, TxWork<CoinflipResult> work, boolean publishEvent) {
        CompletableFuture<CoinflipResult> written = db.write(operation, work).thenApply(result -> {
            if (publishEvent && result.status() == CoinflipResult.Status.SUCCESS) {
                result.challenge().ifPresent(this::publish);
            }
            return result;
        });
        return StorageFailures.recover(written, kind -> CoinflipResult.of(switch (kind) {
            case BUSY -> CoinflipResult.Status.BUSY;
            case UNAVAILABLE -> CoinflipResult.Status.UNAVAILABLE;
            case FAILED -> CoinflipResult.Status.FAILED;
        }));
    }

    private CoinflipResult create(Tx tx, UUID creator, Optional<UUID> target, long stake, CoinSide side,
                                  CoinflipSettings settings) throws SQLException {
        Connection connection = tx.connection();
        if (target.isPresent() && !playerExists(connection, target.get())) {
            return CoinflipResult.of(CoinflipResult.Status.NOT_FOUND);
        }
        try (PreparedStatement count = connection.prepareStatement(
                "SELECT COUNT(*) FROM coinflip_challenges WHERE creator_id = ? AND state = 'OPEN'")) {
            count.setString(1, creator.toString());
            try (ResultSet row = count.executeQuery()) {
                row.next();
                if (row.getInt(1) >= settings.maxOpenChallengesPerPlayer()) {
                    return CoinflipResult.of(CoinflipResult.Status.TOO_MANY_OPEN);
                }
            }
        }
        UUID id = UUID.randomUUID();
        long now = tx.now();
        PostResult escrow = post(tx, TransactionType.COINFLIP_ESCROW, "coinflip:" + id + ":escrow:creator",
                "Coinflip stake", List.of(new Posting(creator, -stake), new Posting(SystemAccounts.ESCROW, stake)));
        if (escrow instanceof PostResult.Rejected rejected) {
            return rejectedBy(tx, rejected, TransactionType.COINFLIP_ESCROW, stake);
        }
        CoinflipChallenge challenge = new CoinflipChallenge(id, creator, target, Optional.empty(), stake, side,
                CoinflipState.OPEN, Optional.empty(), Optional.empty(), 0, now,
                Math.addExact(now, Math.multiplyExact(settings.challengeTimeoutSeconds(), 1000L)), OptionalLong.empty());
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO coinflip_challenges (challenge_id, creator_id, target_id, stake, creator_side, state,
                  created_at, expires_at) VALUES (?, ?, ?, ?, ?, 'OPEN', ?, ?)""")) {
            insert.setString(1, id.toString());
            insert.setString(2, creator.toString());
            setUuid(insert, 3, target);
            insert.setLong(4, stake);
            insert.setString(5, side.name());
            insert.setLong(6, challenge.createdAt());
            insert.setLong(7, challenge.expiresAt());
            insert.executeUpdate();
        }
        tx.afterCommit(() -> publishOpen(challenge, true));
        return success(challenge, escrow, TransactionType.COINFLIP_ESCROW, stake);
    }

    private CoinflipResult accept(Tx tx, UUID acceptor, UUID challengeId, CoinflipSettings settings) throws SQLException {
        Optional<CoinflipChallenge> found = load(tx.connection(), challengeId);
        if (found.isEmpty()) {
            return CoinflipResult.of(CoinflipResult.Status.NOT_FOUND);
        }
        CoinflipChallenge challenge = found.get();
        long now = tx.now();
        if (challenge.creator().equals(acceptor) || challenge.target().filter(t -> !t.equals(acceptor)).isPresent()) {
            return CoinflipResult.of(CoinflipResult.Status.NOT_ALLOWED);
        }
        if (challenge.state() != CoinflipState.OPEN || challenge.expiresAt() <= now) {
            return CoinflipResult.of(CoinflipResult.Status.NOT_OPEN);
        }
        long stake = challenge.stake();
        PostResult escrow = post(tx, TransactionType.COINFLIP_ESCROW, "coinflip:" + challengeId + ":escrow:acceptor",
                "Coinflip stake", List.of(new Posting(acceptor, -stake), new Posting(SystemAccounts.ESCROW, stake)));
        if (escrow instanceof PostResult.Rejected rejected) {
            return rejectedBy(tx, rejected, TransactionType.COINFLIP_ESCROW, stake);
        }
        long pot = Money.multiply(stake, 2);
        long fee = Money.basisPoints(pot, settings.houseFeeBps(), RoundingMode.FLOOR);
        long prize = Money.subtract(pot, fee);
        if (!canReceive(tx, challenge.creator(), prize) || !canReceive(tx, acceptor, prize)) {
            tx.setRollbackOnly();
            return new CoinflipResult(CoinflipResult.Status.FAILED, Optional.empty(), Optional.of(
                    TransactionResult.rejected(TransactionResult.Status.LIMIT_EXCEEDED, TransactionType.COINFLIP_PAYOUT, prize)));
        }
        CoinSide outcome = random.nextBoolean() ? CoinSide.HEADS : CoinSide.TAILS;
        UUID winner = outcome == challenge.creatorSide() ? challenge.creator() : acceptor;
        try (PreparedStatement update = tx.connection().prepareStatement("""
                UPDATE coinflip_challenges SET state = 'SETTLED', acceptor_id = ?, outcome = ?, winner_id = ?, fee = ?,
                  resolved_at = ? WHERE challenge_id = ? AND state = 'OPEN' AND expires_at > ?""")) {
            update.setString(1, acceptor.toString());
            update.setString(2, outcome.name());
            update.setString(3, winner.toString());
            update.setLong(4, fee);
            update.setLong(5, now);
            update.setString(6, challengeId.toString());
            update.setLong(7, now);
            if (update.executeUpdate() == 0) {
                tx.setRollbackOnly();
                return CoinflipResult.of(CoinflipResult.Status.NOT_OPEN);
            }
        }
        List<Posting> postings = new ArrayList<>(3);
        postings.add(new Posting(SystemAccounts.ESCROW, -pot));
        if (prize > 0) {
            postings.add(new Posting(winner, prize));
        }
        if (fee > 0) {
            postings.add(new Posting(SystemAccounts.SINK, fee));
        }
        PostResult payout = post(tx, TransactionType.COINFLIP_PAYOUT, "coinflip:" + challengeId + ":payout",
                "Coinflip winnings", postings);
        if (payout instanceof PostResult.Rejected rejected) {
            throw new IllegalStateException("coinflip " + challengeId + " payout rejected after the draw: " + rejected);
        }
        CoinflipChallenge settled = new CoinflipChallenge(challengeId, challenge.creator(), challenge.target(),
                Optional.of(acceptor), stake, challenge.creatorSide(), CoinflipState.SETTLED, Optional.of(outcome),
                Optional.of(winner), fee, challenge.createdAt(), challenge.expiresAt(), OptionalLong.of(now));
        tx.afterCommit(() -> publishOpen(settled, false));
        return success(settled, payout, TransactionType.COINFLIP_PAYOUT, prize);
    }

    private CoinflipResult cancel(Tx tx, UUID creator, UUID challengeId) throws SQLException {
        Optional<CoinflipChallenge> found = load(tx.connection(), challengeId);
        if (found.isEmpty()) {
            return CoinflipResult.of(CoinflipResult.Status.NOT_FOUND);
        }
        if (!found.get().creator().equals(creator)) {
            return CoinflipResult.of(CoinflipResult.Status.NOT_ALLOWED);
        }
        return close(tx, found.get(), CoinflipState.CANCELLED);
    }

    private CoinflipResult decline(Tx tx, UUID target, UUID challengeId) throws SQLException {
        Optional<CoinflipChallenge> found = load(tx.connection(), challengeId);
        if (found.isEmpty()) {
            return CoinflipResult.of(CoinflipResult.Status.NOT_FOUND);
        }
        if (found.get().target().filter(target::equals).isEmpty()) {
            return CoinflipResult.of(CoinflipResult.Status.NOT_ALLOWED);
        }
        if (found.get().expiresAt() <= tx.now()) {
            return CoinflipResult.of(CoinflipResult.Status.NOT_OPEN);
        }
        return close(tx, found.get(), CoinflipState.CANCELLED);
    }

    private CoinflipResult expire(Tx tx, UUID challengeId) throws SQLException {
        Optional<CoinflipChallenge> found = load(tx.connection(), challengeId);
        if (found.isEmpty() || found.get().expiresAt() > tx.now()) {
            return CoinflipResult.of(CoinflipResult.Status.NOT_OPEN);
        }
        return close(tx, found.get(), CoinflipState.EXPIRED);
    }

    private CoinflipResult close(Tx tx, CoinflipChallenge challenge, CoinflipState state) throws SQLException {
        if (challenge.state() != CoinflipState.OPEN) {
            return CoinflipResult.of(CoinflipResult.Status.NOT_OPEN);
        }
        long now = tx.now();
        try (PreparedStatement update = tx.connection().prepareStatement(
                "UPDATE coinflip_challenges SET state = ?, resolved_at = ? WHERE challenge_id = ? AND state = 'OPEN'")) {
            update.setString(1, state.name());
            update.setLong(2, now);
            update.setString(3, challenge.challengeId().toString());
            if (update.executeUpdate() == 0) {
                tx.setRollbackOnly();
                return CoinflipResult.of(CoinflipResult.Status.NOT_OPEN);
            }
        }
        long stake = challenge.stake();
        PostResult refund = post(tx, TransactionType.COINFLIP_REFUND, "coinflip:" + challenge.challengeId() + ":refund",
                "Coinflip refund", List.of(new Posting(SystemAccounts.ESCROW, -stake), new Posting(challenge.creator(), stake)));
        if (refund instanceof PostResult.Rejected rejected) {
            return rejectedBy(tx, rejected, TransactionType.COINFLIP_REFUND, stake);
        }
        CoinflipChallenge closed = new CoinflipChallenge(challenge.challengeId(), challenge.creator(), challenge.target(),
                Optional.empty(), stake, challenge.creatorSide(), state, Optional.empty(), Optional.empty(), 0,
                challenge.createdAt(), challenge.expiresAt(), OptionalLong.of(now));
        tx.afterCommit(() -> publishOpen(closed, false));
        return success(closed, refund, TransactionType.COINFLIP_REFUND, stake);
    }

    private PostResult post(Tx tx, TransactionType type, String key, String reason, List<Posting> postings)
            throws SQLException {
        return economy.ledger().post(tx, new LedgerRequest(type, key, reason, Optional.empty(), postings));
    }

    private CoinflipResult success(CoinflipChallenge challenge, PostResult posted, TransactionType type, long amount) {
        return new CoinflipResult(CoinflipResult.Status.SUCCESS, Optional.of(challenge),
                Optional.of(economy.ledger().toResult(posted, type, amount)));
    }

    private CoinflipResult rejectedBy(Tx tx, PostResult.Rejected rejected, TransactionType type, long amount) {
        tx.setRollbackOnly();
        CoinflipResult.Status status = switch (rejected.status()) {
            case INSUFFICIENT_FUNDS, ACCOUNT_NOT_FOUND -> CoinflipResult.Status.INSUFFICIENT_FUNDS;
            case BUSY -> CoinflipResult.Status.BUSY;
            case UNAVAILABLE -> CoinflipResult.Status.UNAVAILABLE;
            default -> CoinflipResult.Status.FAILED;
        };
        return new CoinflipResult(status, Optional.empty(), Optional.of(economy.ledger().toResult(rejected, type, amount)));
    }

    private void publishOpen(CoinflipChallenge challenge, boolean isOpen) {
        Map<UUID, CoinflipChallenge> next = new HashMap<>(open);
        if (isOpen) {
            next.put(challenge.challengeId(), challenge);
        } else {
            next.remove(challenge.challengeId());
        }
        open = Map.copyOf(next);
    }

    private void publish(CoinflipChallenge challenge) {
        CoinflipEvent event = challenge.state() == CoinflipState.SETTLED
                ? new CoinflipEvent.Settled(challenge)
                : new CoinflipEvent.Refunded(challenge);
        try {
            events.accept(event);
        } catch (RuntimeException e) {
            LOG.error("Coinflip event listener failed for {}", challenge.challengeId(), e);
        }
    }

    private void warnIfRefundFailed(UUID id, CoinflipResult result) {
        if (result.ledger().isPresent() && result.status() != CoinflipResult.Status.SUCCESS) {
            if (refundWarned.add(id)) {
                LOG.warn("Coinflip {} expired but its refund was rejected ({}); it stays escrowed and is retried",
                        id, result.ledger().get().status());
            }
        } else {
            refundWarned.remove(id);
        }
    }

    private boolean canReceive(Tx tx, UUID account, long amount) throws SQLException {
        long balance = economy.ledger().balance(tx, account);
        return balance <= Long.MAX_VALUE - amount;
    }

    private static CompletableFuture<CoinflipResult> done(CoinflipResult.Status status) {
        return CompletableFuture.completedFuture(CoinflipResult.of(status));
    }

    private static boolean playerExists(Connection connection, UUID account) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT 1 FROM accounts WHERE account_id = ? AND kind = 'PLAYER'")) {
            select.setString(1, account.toString());
            try (ResultSet row = select.executeQuery()) {
                return row.next();
            }
        }
    }

    private static Optional<CoinflipChallenge> load(Connection connection, UUID challengeId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT " + COLUMNS + " FROM coinflip_challenges WHERE challenge_id = ?")) {
            select.setString(1, challengeId.toString());
            try (ResultSet row = select.executeQuery()) {
                return row.next() ? Optional.of(read(row)) : Optional.empty();
            }
        }
    }

    private static CoinflipChallenge read(ResultSet row) throws SQLException {
        long resolvedAt = row.getLong(13);
        OptionalLong resolved = row.wasNull() ? OptionalLong.empty() : OptionalLong.of(resolvedAt);
        return new CoinflipChallenge(UUID.fromString(row.getString(1)), UUID.fromString(row.getString(2)),
                uuid(row.getString(3)), uuid(row.getString(4)), row.getLong(5), CoinSide.valueOf(row.getString(6)),
                CoinflipState.valueOf(row.getString(7)), Optional.ofNullable(row.getString(8)).map(CoinSide::valueOf),
                uuid(row.getString(9)), row.getLong(10), row.getLong(11), row.getLong(12), resolved);
    }

    private static Optional<UUID> uuid(String value) {
        return Optional.ofNullable(value).map(UUID::fromString);
    }

    private static void setUuid(PreparedStatement statement, int index, Optional<UUID> value) throws SQLException {
        if (value.isPresent()) {
            statement.setString(index, value.get().toString());
        } else {
            statement.setNull(index, Types.VARCHAR);
        }
    }
}

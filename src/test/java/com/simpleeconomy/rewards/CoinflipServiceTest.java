package com.simpleeconomy.rewards;

import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.config.AccountSettings;
import com.simpleeconomy.config.CoinflipSettings;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.economy.SystemAccounts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoinflipServiceTest {

    private static final long STAKE = 5_000;
    private static final long FUNDS = 100_000;

    @TempDir
    Path dir;
    private RewardsTestKit kit;
    private final FixedCoin coin = new FixedCoin();
    private final List<CoinflipEvent> events = new ArrayList<>();
    private final List<String> stateWhenEventFired = new ArrayList<>();
    private CoinflipService coinflip;
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final UUID carol = UUID.randomUUID();

    @BeforeEach
    void open() throws Exception {
        kit = new RewardsTestKit(dir, Instant.parse("2026-12-15T10:00:00Z"));
        kit.fund(alice, FUNDS);
        kit.fund(bob, FUNDS);
        kit.fund(carol, FUNDS);
        coinflip = newService(coin);
        coinflip.start();
    }

    @AfterEach
    void close() throws Exception {
        kit.assertLedgerConsistent();
        kit.close();
    }

    @Test
    void createEscrowsStakeAndListsChallenge() throws Exception {
        CoinflipResult created = coinflip.create(alice, Optional.empty(), STAKE, CoinSide.HEADS).join();
        assertEquals(CoinflipResult.Status.SUCCESS, created.status());
        CoinflipChallenge challenge = created.challenge().orElseThrow();
        assertEquals(CoinflipState.OPEN, challenge.state());
        assertEquals(Instant.parse("2026-12-15T10:02:00Z").toEpochMilli(), challenge.expiresAt());
        assertEquals(FUNDS - STAKE, kit.balance(alice));
        assertEquals(STAKE, kit.systemBalance(SystemAccounts.ESCROW));
        assertEquals(List.of(challenge), coinflip.openChallenges());
        assertEquals(1, kit.count("SELECT COUNT(*) FROM ledger_tx WHERE idempotency_key = ?",
                "coinflip:" + challenge.challengeId() + ":escrow:creator"));
        assertTrue(events.isEmpty());
    }

    @Test
    void acceptSettlesDurablyBeforeTheSettledEventAndPaysWinnerMinusFee() throws Exception {
        kit.configure(c -> withCoinflip(c, new CoinflipSettings(true, 1_000, 10_000_000, 500, 120, 3, 60)));
        UUID id = coinflip.create(alice, Optional.empty(), STAKE, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        coin.heads = false;

        CoinflipResult accepted = coinflip.accept(bob, id).join();
        assertEquals(CoinflipResult.Status.SUCCESS, accepted.status());
        CoinflipChallenge settled = accepted.challenge().orElseThrow();
        assertEquals(CoinflipState.SETTLED, settled.state());
        assertEquals(Optional.of(CoinSide.TAILS), settled.outcome());
        assertEquals(Optional.of(bob), settled.winner());
        assertEquals(Optional.of(bob), settled.acceptor());
        assertEquals(500, settled.fee());
        assertEquals(FUNDS - STAKE, kit.balance(alice));
        assertEquals(FUNDS + STAKE - 500, kit.balance(bob));
        assertEquals(0, kit.systemBalance(SystemAccounts.ESCROW));
        assertEquals(500, kit.systemBalance(SystemAccounts.SINK));
        assertEquals(List.of(new CoinflipEvent.Settled(settled)), events);
        assertEquals(List.of("SETTLED"), stateWhenEventFired);
        assertTrue(coinflip.openChallenges().isEmpty());
        assertEquals(1, kit.count("SELECT COUNT(*) FROM ledger_tx WHERE idempotency_key = ?", "coinflip:" + id + ":payout"));
    }

    @Test
    void creatorWinsOnMatchingSide() {
        UUID id = coinflip.create(alice, Optional.empty(), STAKE, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        coin.heads = true;
        CoinflipChallenge settled = coinflip.accept(bob, id).join().challenge().orElseThrow();
        assertEquals(Optional.of(alice), settled.winner());
        assertEquals(FUNDS + STAKE, kit.balance(alice));
        assertEquals(FUNDS - STAKE, kit.balance(bob));
    }

    @Test
    void secondAcceptIsRejectedAndPaysNothing() {
        UUID id = coinflip.create(alice, Optional.empty(), STAKE, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        assertEquals(CoinflipResult.Status.SUCCESS, coinflip.accept(bob, id).join().status());
        long aliceAfter = kit.balance(alice);
        assertEquals(CoinflipResult.Status.NOT_OPEN, coinflip.accept(carol, id).join().status());
        assertEquals(CoinflipResult.Status.NOT_OPEN, coinflip.cancel(alice, id).join().status());
        assertEquals(FUNDS, kit.balance(carol));
        assertEquals(aliceAfter, kit.balance(alice));
        assertEquals(1, events.size());
    }

    @Test
    void enforcesWhoMayAccept() {
        UUID open = coinflip.create(alice, Optional.empty(), STAKE, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        assertEquals(CoinflipResult.Status.NOT_ALLOWED, coinflip.accept(alice, open).join().status());
        UUID targeted = coinflip.create(alice, Optional.of(bob), STAKE, CoinSide.TAILS).join().challenge().orElseThrow().challengeId();
        assertEquals(CoinflipResult.Status.NOT_ALLOWED, coinflip.accept(carol, targeted).join().status());
        assertEquals(CoinflipResult.Status.SUCCESS, coinflip.accept(bob, targeted).join().status());
        assertEquals(CoinflipResult.Status.NOT_FOUND, coinflip.accept(bob, UUID.randomUUID()).join().status());
        assertEquals(CoinflipResult.Status.NOT_ALLOWED,
                coinflip.create(alice, Optional.of(alice), STAKE, CoinSide.HEADS).join().status());
        assertEquals(CoinflipResult.Status.NOT_FOUND,
                coinflip.create(alice, Optional.of(UUID.randomUUID()), STAKE, CoinSide.HEADS).join().status());
    }

    @Test
    void rejectsBadStakesFundsLimitsAndDisabledMode() throws Exception {
        assertEquals(CoinflipResult.Status.INVALID_STAKE, coinflip.create(alice, Optional.empty(), 999, CoinSide.HEADS).join().status());
        assertEquals(CoinflipResult.Status.INVALID_STAKE,
                coinflip.create(alice, Optional.empty(), 10_000_001, CoinSide.HEADS).join().status());
        assertEquals(CoinflipResult.Status.INSUFFICIENT_FUNDS,
                coinflip.create(alice, Optional.empty(), FUNDS + 1, CoinSide.HEADS).join().status());
        assertEquals(CoinflipResult.Status.INSUFFICIENT_FUNDS,
                coinflip.create(UUID.randomUUID(), Optional.empty(), STAKE, CoinSide.HEADS).join().status());
        assertEquals(0, kit.count("SELECT COUNT(*) FROM coinflip_challenges"));

        for (int i = 0; i < 3; i++) {
            assertEquals(CoinflipResult.Status.SUCCESS, coinflip.create(alice, Optional.empty(), 1_000, CoinSide.HEADS).join().status());
        }
        assertEquals(CoinflipResult.Status.TOO_MANY_OPEN, coinflip.create(alice, Optional.empty(), 1_000, CoinSide.HEADS).join().status());

        UUID big = coinflip.create(bob, Optional.empty(), FUNDS, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        kit.take(carol, 1);
        CoinflipResult poor = coinflip.accept(carol, big).join();
        assertEquals(CoinflipResult.Status.INSUFFICIENT_FUNDS, poor.status());
        assertEquals("OPEN", kit.text("SELECT state FROM coinflip_challenges WHERE challenge_id = ?", big));

        kit.configure(c -> withCoinflip(c, new CoinflipSettings(false, 1_000, 10_000_000, 0, 120, 3, 60)));
        assertEquals(CoinflipResult.Status.DISABLED, coinflip.create(carol, Optional.empty(), STAKE, CoinSide.HEADS).join().status());
        assertEquals(CoinflipResult.Status.DISABLED, coinflip.accept(carol, big).join().status());
        assertEquals(CoinflipResult.Status.SUCCESS, coinflip.cancel(bob, big).join().status());
    }

    @Test
    void cancelRefundsExactlyOnce() throws Exception {
        UUID id = coinflip.create(alice, Optional.empty(), STAKE, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        assertEquals(CoinflipResult.Status.NOT_ALLOWED, coinflip.cancel(bob, id).join().status());
        CoinflipResult cancelled = coinflip.cancel(alice, id).join();
        assertEquals(CoinflipResult.Status.SUCCESS, cancelled.status());
        assertEquals(CoinflipState.CANCELLED, cancelled.challenge().orElseThrow().state());
        assertEquals(CoinflipResult.Status.NOT_OPEN, coinflip.cancel(alice, id).join().status());
        assertEquals(CoinflipResult.Status.NOT_OPEN, coinflip.accept(bob, id).join().status());
        assertEquals(FUNDS, kit.balance(alice));
        assertEquals(0, kit.systemBalance(SystemAccounts.ESCROW));
        assertEquals(1, events.size());
        assertInstanceOf(CoinflipEvent.Refunded.class, events.getFirst());
        assertEquals(List.of("CANCELLED"), stateWhenEventFired);
        assertEquals(1, kit.count("SELECT COUNT(*) FROM ledger_tx WHERE idempotency_key = ?", "coinflip:" + id + ":refund"));
    }

    @Test
    void onlyTheTargetDeclinesAndTheCreatorIsRefundedOnce() throws Exception {
        UUID id = coinflip.create(alice, Optional.of(bob), STAKE, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        assertEquals(CoinflipResult.Status.NOT_ALLOWED, coinflip.decline(carol, id).join().status());
        assertEquals(CoinflipResult.Status.NOT_ALLOWED, coinflip.decline(alice, id).join().status());
        assertEquals(CoinflipResult.Status.NOT_FOUND, coinflip.decline(bob, UUID.randomUUID()).join().status());
        assertEquals(FUNDS - STAKE, kit.balance(alice));

        CoinflipResult declined = coinflip.decline(bob, id).join();
        assertEquals(CoinflipResult.Status.SUCCESS, declined.status());
        assertEquals(CoinflipState.CANCELLED, declined.challenge().orElseThrow().state());
        assertEquals(CoinflipResult.Status.NOT_OPEN, coinflip.decline(bob, id).join().status());
        assertEquals(CoinflipResult.Status.NOT_OPEN, coinflip.accept(bob, id).join().status());
        assertEquals(FUNDS, kit.balance(alice));
        assertEquals(FUNDS, kit.balance(bob));
        assertEquals(0, kit.systemBalance(SystemAccounts.ESCROW));
        assertEquals(List.of("CANCELLED"), stateWhenEventFired);
        assertEquals(1, kit.count("SELECT COUNT(*) FROM ledger_tx WHERE idempotency_key = ?", "coinflip:" + id + ":refund"));
    }

    @Test
    void aPublicOrOverdueChallengeCannotBeDeclined() throws Exception {
        UUID open = coinflip.create(alice, Optional.empty(), STAKE, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        UUID invite = coinflip.create(alice, Optional.of(bob), STAKE, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        assertEquals(CoinflipResult.Status.NOT_ALLOWED, coinflip.decline(bob, open).join().status());
        kit.clock.advance(Duration.ofSeconds(120));
        assertEquals(CoinflipResult.Status.NOT_OPEN, coinflip.decline(bob, invite).join().status());
        assertEquals(2, coinflip.expireDue().join());
        assertEquals(FUNDS, kit.balance(alice));
    }

    @Test
    void anInvitationIsOnlyFoundByItsTargetWhileOpenAndLookingSpendsNothing() throws Exception {
        UUID open = coinflip.create(alice, Optional.empty(), STAKE, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        UUID invite = coinflip.create(alice, Optional.of(bob), STAKE, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        assertEquals(invite, coinflip.openInvitation(bob, invite).orElseThrow().challengeId());
        assertEquals(FUNDS, kit.balance(bob));
        assertTrue(coinflip.openInvitation(carol, invite).isEmpty());
        assertTrue(coinflip.openInvitation(alice, invite).isEmpty());
        assertTrue(coinflip.openInvitation(bob, open).isEmpty());
        kit.clock.advance(Duration.ofSeconds(120));
        assertTrue(coinflip.openInvitation(bob, invite).isEmpty());
    }

    @Test
    void expiryRefundsOnceAndBlocksLateAccepts() throws Exception {
        UUID id = coinflip.create(alice, Optional.empty(), STAKE, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        kit.clock.advance(Duration.ofSeconds(119));
        assertEquals(0, coinflip.expireDue().join());
        kit.clock.advance(Duration.ofSeconds(1));
        assertTrue(coinflip.openChallenges().isEmpty());
        assertEquals(CoinflipResult.Status.NOT_OPEN, coinflip.accept(bob, id).join().status());
        assertEquals(1, coinflip.expireDue().join());
        assertEquals(0, coinflip.expireDue().join());
        assertEquals("EXPIRED", kit.text("SELECT state FROM coinflip_challenges WHERE challenge_id = ?", id));
        assertEquals(FUNDS, kit.balance(alice));
        assertEquals(FUNDS, kit.balance(bob));
        assertEquals(List.of("EXPIRED"), stateWhenEventFired);
    }

    @Test
    void startupExpiresOverdueAndReloadsLiveChallenges() throws Exception {
        UUID stale = coinflip.create(alice, Optional.empty(), STAKE, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        kit.clock.advance(Duration.ofSeconds(100));
        CoinflipChallenge live = coinflip.create(bob, Optional.of(carol), STAKE, CoinSide.TAILS).join().challenge().orElseThrow();
        kit.clock.advance(Duration.ofSeconds(30));

        CoinflipService restarted = newService(coin);
        restarted.start();
        assertEquals("EXPIRED", kit.text("SELECT state FROM coinflip_challenges WHERE challenge_id = ?", stale));
        assertEquals(FUNDS, kit.balance(alice));
        assertEquals(List.of(live), restarted.openChallenges());
        assertEquals(CoinflipResult.Status.SUCCESS, restarted.accept(carol, live.challengeId()).join().status());

        CoinflipService again = newService(coin);
        again.start();
        assertTrue(again.openChallenges().isEmpty());
        assertEquals(1, kit.count("SELECT COUNT(*) FROM ledger_tx WHERE type = 'COINFLIP_REFUND'"));
    }

    @Test
    void secureRandomSettlesFairlyEnough() {
        CoinflipService secure = newService(new SecureRandom());
        int creatorWins = 0;
        for (int i = 0; i < 40; i++) {
            UUID id = secure.create(alice, Optional.empty(), 1_000, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
            CoinflipChallenge settled = secure.accept(bob, id).join().challenge().orElseThrow();
            assertEquals(settled.outcome().get() == CoinSide.HEADS ? Optional.of(alice) : Optional.of(bob), settled.winner());
            creatorWins += settled.winner().get().equals(alice) ? 1 : 0;
        }
        assertEquals(2 * FUNDS, kit.balance(alice) + kit.balance(bob));
        assertEquals(FUNDS + (2L * creatorWins - 40) * 1_000, kit.balance(alice));
    }

    @Test
    void payoutAboveConfiguredMaxBalanceSettlesWithASingleDraw() {
        for (boolean heads : new boolean[] {true, false}) {
            kit.configure(c -> withMaxBalance(c, 120_000));
            UUID id = coinflip.create(alice, Optional.empty(), 50_000, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
            kit.configure(c -> withMaxBalance(c, 60_000));
            coin.heads = heads;
            int drawsBefore = coin.draws;
            CoinflipResult accepted = coinflip.accept(bob, id).join();
            assertEquals(CoinflipResult.Status.SUCCESS, accepted.status(), "heads=" + heads);
            assertEquals(drawsBefore + 1, coin.draws);
            UUID winner = accepted.challenge().orElseThrow().winner().orElseThrow();
            assertEquals(heads ? alice : bob, winner);
            assertTrue(kit.balance(winner) > 60_000);
            assertEquals(CoinflipResult.Status.NOT_OPEN, coinflip.accept(bob, id).join().status());
            assertEquals(drawsBefore + 1, coin.draws);
        }
        assertEquals(2 * FUNDS, kit.balance(alice) + kit.balance(bob));
    }

    @Test
    void cancelAndExpiryRefundAboveConfiguredMaxBalance() throws Exception {
        UUID cancelled = coinflip.create(alice, Optional.empty(), 50_000, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        UUID expired = coinflip.create(bob, Optional.empty(), 50_000, CoinSide.TAILS).join().challenge().orElseThrow().challengeId();
        kit.configure(c -> withMaxBalance(c, 60_000));
        assertEquals(CoinflipResult.Status.SUCCESS, coinflip.cancel(alice, cancelled).join().status());
        assertEquals(FUNDS, kit.balance(alice));
        kit.clock.advance(Duration.ofSeconds(120));
        assertEquals(1, coinflip.expireDue().join());
        assertEquals("EXPIRED", kit.text("SELECT state FROM coinflip_challenges WHERE challenge_id = ?", expired));
        assertEquals(FUNDS, kit.balance(bob));
        assertEquals(0, kit.systemBalance(SystemAccounts.ESCROW));
    }

    @Test
    void payoutThatCannotFitALongFailsBeforeTheDraw() throws Exception {
        UUID id = coinflip.create(alice, Optional.empty(), STAKE, CoinSide.HEADS).join().challenge().orElseThrow().challengeId();
        for (UUID overflowing : List.of(alice, bob)) {
            long original = kit.balance(overflowing);
            setRawBalance(overflowing, Long.MAX_VALUE - STAKE + 1);
            int drawsBefore = coin.draws;
            CoinflipResult result = coinflip.accept(bob, id).join();
            assertEquals(CoinflipResult.Status.FAILED, result.status());
            assertEquals(TransactionResult.Status.LIMIT_EXCEEDED, result.ledger().orElseThrow().status());
            assertEquals(drawsBefore, coin.draws);
            setRawBalance(overflowing, original);
            assertEquals("OPEN", kit.text("SELECT state FROM coinflip_challenges WHERE challenge_id = ?", id));
            assertEquals(0, kit.count("SELECT COUNT(*) FROM ledger_tx WHERE idempotency_key = ?",
                    "coinflip:" + id + ":escrow:acceptor"));
        }
        assertEquals(CoinflipResult.Status.SUCCESS, coinflip.accept(bob, id).join().status());
        assertEquals(1, coin.draws);
    }

    private void setRawBalance(UUID account, long balance) throws Exception {
        kit.db.writeBlocking("test.raw-balance", tx -> {
            try (PreparedStatement update = tx.connection().prepareStatement(
                    "UPDATE accounts SET balance = ? WHERE account_id = ?")) {
                update.setLong(1, balance);
                update.setString(2, account.toString());
                return update.executeUpdate();
            }
        });
    }

    private static EconomyConfig withMaxBalance(EconomyConfig c, long maxBalance) {
        AccountSettings a = c.accounts();
        return new EconomyConfig(c.configVersion(), c.currency(),
                new AccountSettings(Math.min(a.startingBalance(), maxBalance), maxBalance, a.minPayAmount(),
                        a.baltopSize(), a.historyPageSize()),
                c.market(), c.daily(), c.coinflip(), c.interest(), c.storage(), c.trade(), c.games());
    }

    private CoinflipService newService(RandomGenerator random) {
        return new CoinflipService(kit.db, kit.economy, kit.config::get, kit.clock, random, event -> {
            events.add(event);
            stateWhenEventFired.add(committedState(switch (event) {
                case CoinflipEvent.Settled settled -> settled.challenge().challengeId();
                case CoinflipEvent.Refunded refunded -> refunded.challenge().challengeId();
            }));
        });
    }

    private String committedState(UUID id) {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("economy.sqlite"));
             PreparedStatement select = connection.prepareStatement("SELECT state FROM coinflip_challenges WHERE challenge_id = ?")) {
            select.setString(1, id.toString());
            try (ResultSet row = select.executeQuery()) {
                return row.next() ? row.getString(1) : "MISSING";
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static EconomyConfig withCoinflip(EconomyConfig c, CoinflipSettings coinflip) {
        return new EconomyConfig(c.configVersion(), c.currency(), c.accounts(), c.market(), c.daily(), coinflip,
                c.interest(), c.storage(), c.trade(), c.games());
    }

    private static final class FixedCoin implements RandomGenerator {
        boolean heads = true;
        int draws;

        @Override
        public boolean nextBoolean() {
            draws++;
            return heads;
        }

        @Override
        public long nextLong() {
            throw new UnsupportedOperationException("coinflip must draw a boolean");
        }
    }
}

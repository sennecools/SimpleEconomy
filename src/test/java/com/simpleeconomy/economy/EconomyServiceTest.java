package com.simpleeconomy.economy;

import com.simpleeconomy.api.AccountSnapshot;
import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.api.TransactionResult.Status;
import com.simpleeconomy.api.TransactionType;
import com.simpleeconomy.config.AccountSettings;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EconomyServiceTest {

    private static final UUID ALICE = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
    private static final UUID BOB = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");
    private static final UUID CAROL = UUID.fromString("cccccccc-0000-0000-0000-000000000003");
    private static final Instant MONDAY = Instant.parse("2026-12-14T10:00:00Z");

    @TempDir
    Path dir;

    private final MutableClock clock = new MutableClock(MONDAY);
    private final AtomicReference<EconomyConfig> config = new AtomicReference<>(withAccounts(10_000, 1_000_000, 100));
    private DbExecutor db;
    private EconomyService economy;

    @BeforeEach
    void open() throws StorageException {
        db = DbExecutor.open(dir.resolve("economy.sqlite"), config.get().storage(), Runnable::run, clock);
        economy = new EconomyService(db, config::get, clock);
        economy.start();
    }

    @AfterEach
    void verifyAndClose() throws StorageException {
        assertEquals(List.of(), db.readBlocking("verify", LedgerVerifier::verify));
        db.close();
    }

    @Test
    void writesAreUnavailableBeforeStart() {
        EconomyService notStarted = new EconomyService(db, config::get, clock);
        assertEquals(Status.UNAVAILABLE, join(notStarted.deposit(ALICE, 5, "test", "k1")).status());
        assertEquals(Status.UNAVAILABLE, join(notStarted.ensureAccount(ALICE, "Alice")).status());
    }

    @Test
    void startSeedsSystemAccountsAndIsRestartable() throws StorageException {
        assertEquals(0, economy.cache().systemBalance(SystemAccounts.MINT));
        assertEquals("2", db.readBlocking("meta", c -> text(c.prepareStatement(
                "SELECT value FROM meta WHERE key = 'currency_decimals'"))));
        join(economy.ensureAccount(ALICE, "Alice"));

        EconomyService restarted = new EconomyService(db, config::get, clock);
        restarted.start();
        assertEquals(10_000, restarted.getBalance(ALICE));
        assertEquals(-10_000, restarted.cache().systemBalance(SystemAccounts.MINT));
        assertEquals(Optional.of("Alice"), restarted.cache().byName("alice").flatMap(AccountSnapshot::lastKnownName));
    }

    @Test
    void startRejectsChangedCurrencyDecimals() {
        EconomyConfig base = config.get();
        Money.Currency threeDecimals = new Money.Currency("coin", "coins", "", true, 3, true, true);
        EconomyConfig changed = new EconomyConfig(base.configVersion(), threeDecimals, base.accounts(), base.market(),
                base.daily(), base.coinflip(), base.interest(), base.storage(), base.trade(), base.games());
        EconomyService mismatched = new EconomyService(db, () -> changed, clock);
        assertThrows(StorageException.class, mismatched::start);
    }

    @Test
    void ensureAccountGrantsStartingBalanceOnce() {
        AccountResult first = join(economy.ensureAccount(ALICE, "Alice"));
        assertEquals(Status.SUCCESS, first.status());
        assertEquals(10_000, first.account().orElseThrow().balance());
        AccountResult second = join(economy.ensureAccount(ALICE, "Alice"));
        assertEquals(10_000, second.account().orElseThrow().balance());
        assertEquals(10_000, economy.getBalance(ALICE));
        assertEquals(1L, count("SELECT COUNT(*) FROM ledger_tx WHERE type = 'STARTING_GRANT'"));
    }

    @Test
    void zeroStartingBalanceMarksGrantedWithoutPosting() {
        config.set(withAccounts(0, 1_000_000, 100));
        join(economy.ensureAccount(ALICE, "Alice"));
        config.set(withAccounts(10_000, 1_000_000, 100));
        join(economy.ensureAccount(ALICE, "Alice"));
        assertEquals(0, economy.getBalance(ALICE));
        assertEquals(0L, count("SELECT COUNT(*) FROM ledger_tx"));
    }

    @Test
    void offlineAccountCreatedByDepositStillGetsGrantAtFirstLogin() {
        assertEquals(Status.SUCCESS, join(economy.deposit(ALICE, 500, "gift", "gift-1")).status());
        assertEquals(Optional.empty(), economy.cache().get(ALICE).orElseThrow().lastKnownName());
        join(economy.ensureAccount(ALICE, "Alice"));
        assertEquals(10_500, economy.getBalance(ALICE));
    }

    @Test
    void renamesAndNameReuseKeepByNameUnique() {
        join(economy.ensureAccount(ALICE, "Steve"));
        assertEquals(ALICE, economy.cache().byName("STEVE").orElseThrow().accountId());
        join(economy.ensureAccount(BOB, "steve"));
        assertEquals(BOB, economy.cache().byName("Steve").orElseThrow().accountId());
        assertEquals(Optional.empty(), economy.cache().get(ALICE).orElseThrow().lastKnownName());
        join(economy.ensureAccount(ALICE, "Alice"));
        assertEquals(ALICE, economy.cache().byName("alice").orElseThrow().accountId());
        assertEquals(Status.INVALID_REQUEST, join(economy.ensureAccount(CAROL, "  ")).status());
        assertEquals(Status.INVALID_REQUEST, join(economy.ensureAccount(SystemAccounts.MINT, "Mint")).status());
    }

    @Test
    void apiValidatesInContractOrder() {
        assertThrows(NullPointerException.class, () -> economy.deposit(ALICE, 0, null, "k"));
        assertEquals(Status.INVALID_AMOUNT, join(economy.deposit(ALICE, 0, " ", "bad key")).status());
        assertEquals(Status.INVALID_REQUEST, join(economy.deposit(ALICE, 5, " ", "k")).status());
        assertEquals(Status.INVALID_REQUEST, join(economy.deposit(ALICE, 5, "r", "bad key")).status());
        assertEquals(Status.INVALID_REQUEST, join(economy.deposit(ALICE, 5, "r", "k".repeat(129))).status());
        assertEquals(Status.INVALID_REQUEST, join(economy.deposit(ALICE, 5, "r".repeat(257), "k")).status());
        assertEquals(Status.INVALID_REQUEST, join(economy.transfer(ALICE, ALICE, 5, "r", "k")).status());
        assertEquals(Status.INVALID_REQUEST, join(economy.withdraw(SystemAccounts.ESCROW, 5, "r", "k")).status());
        assertEquals(0L, count("SELECT COUNT(*) FROM ledger_tx"));
    }

    @Test
    void apiDepositWithdrawTransferPostToMintSinkAndAccounts() {
        TransactionResult deposit = join(economy.deposit(ALICE, 700, "quest", "quest:1"));
        assertEquals(Status.SUCCESS, deposit.status());
        assertEquals(Map.of(ALICE, 700L), deposit.balancesAfter());
        assertEquals(Status.SUCCESS, join(economy.withdraw(ALICE, 200, "fee", "fee:1")).status());
        assertEquals(200, economy.cache().systemBalance(SystemAccounts.SINK));

        TransactionResult transfer = join(economy.transfer(ALICE, BOB, 300, "trade", "trade:1"));
        assertEquals(Status.SUCCESS, transfer.status());
        assertEquals(Map.of(ALICE, 200L, BOB, 300L), transfer.balancesAfter());
        assertEquals("api:trade:1", text("SELECT idempotency_key FROM ledger_tx WHERE type = 'TRANSFER'"));

        assertEquals(Status.ACCOUNT_NOT_FOUND, join(economy.withdraw(CAROL, 1, "r", "w:2")).status());
        assertEquals(Status.INSUFFICIENT_FUNDS, join(economy.transfer(BOB, ALICE, 301, "r", "t:2")).status());
        assertEquals(300, economy.getBalance(BOB));
        assertEquals(0, economy.getBalance(SystemAccounts.MINT));
        assertEquals("7 coins", economy.format(700));
    }

    @Test
    void idempotentReplayReturnsOriginalAndConflictsOnDifferentRequest() {
        TransactionResult original = join(economy.deposit(ALICE, 500, "first", "dep"));
        TransactionResult replay = join(economy.deposit(ALICE, 500, "different reason", "dep"));
        assertTrue(replay.replayed());
        assertEquals(original.transactionId(), replay.transactionId());
        assertEquals(500, economy.getBalance(ALICE));
        assertEquals(Status.IDEMPOTENCY_CONFLICT, join(economy.deposit(ALICE, 501, "first", "dep")).status());
        assertEquals(Status.IDEMPOTENCY_CONFLICT, join(economy.withdraw(ALICE, 500, "first", "dep")).status());
        assertEquals(1L, count("SELECT COUNT(*) FROM ledger_tx"));
    }

    @Test
    void maxBalanceAndOverflowAreLimitExceeded() {
        config.set(withAccounts(0, 1_000, 100));
        assertEquals(Status.LIMIT_EXCEEDED, join(economy.deposit(ALICE, 1_001, "r", "a")).status());
        assertEquals(Status.SUCCESS, join(economy.deposit(ALICE, 1_000, "r", "b")).status());
        assertEquals(Status.LIMIT_EXCEEDED, join(economy.deposit(ALICE, 1, "r", "c")).status());
        assertEquals(Status.LIMIT_EXCEEDED, join(economy.adminSet(Optional.empty(), ALICE, 1_001, UUID.randomUUID())).status());
        assertEquals(1_000, economy.getBalance(ALICE));
    }

    @Test
    void payEnforcesMinimumAndExistingRecipient() {
        join(economy.ensureAccount(ALICE, "Alice"));
        assertEquals(Status.INVALID_AMOUNT, join(economy.pay(ALICE, BOB, 99, UUID.randomUUID())).status());
        assertEquals(Status.ACCOUNT_NOT_FOUND, join(economy.pay(ALICE, BOB, 100, UUID.randomUUID())).status());
        join(economy.ensureAccount(BOB, "Bob"));
        UUID request = UUID.randomUUID();
        TransactionResult paid = join(economy.pay(ALICE, BOB, 2_500, request));
        assertEquals(Status.SUCCESS, paid.status());
        assertTrue(join(economy.pay(ALICE, BOB, 2_500, request)).replayed());
        assertEquals(7_500, economy.getBalance(ALICE));
        assertEquals(12_500, economy.getBalance(BOB));
        assertEquals(ALICE.toString(), text("SELECT actor_id FROM ledger_tx WHERE type = 'TRANSFER'"));
        assertEquals(Status.INSUFFICIENT_FUNDS, join(economy.pay(ALICE, BOB, 7_501, UUID.randomUUID())).status());
    }

    @Test
    void adminAddRemoveSetPostAgainstMintAndSink() {
        UUID admin = UUID.randomUUID();
        assertEquals(Status.SUCCESS, join(economy.adminAdd(Optional.of(admin), ALICE, 1_000, UUID.randomUUID())).status());
        assertEquals(Status.INSUFFICIENT_FUNDS, join(economy.adminRemove(Optional.of(admin), ALICE, 1_001, UUID.randomUUID())).status());
        assertEquals(Status.ACCOUNT_NOT_FOUND, join(economy.adminRemove(Optional.empty(), BOB, 1, UUID.randomUUID())).status());
        assertEquals(Status.SUCCESS, join(economy.adminRemove(Optional.empty(), ALICE, 400, UUID.randomUUID())).status());
        assertEquals(400, economy.cache().systemBalance(SystemAccounts.SINK));

        TransactionResult raise = join(economy.adminSet(Optional.of(admin), ALICE, 5_000, UUID.randomUUID()));
        assertEquals(Map.of(ALICE, 5_000L), raise.balancesAfter());
        UUID lowerRequest = UUID.randomUUID();
        assertEquals(Status.SUCCESS, join(economy.adminSet(Optional.empty(), ALICE, 1_000, lowerRequest)).status());
        assertEquals(4_400, economy.cache().systemBalance(SystemAccounts.SINK));
        TransactionResult replay = join(economy.adminSet(Optional.empty(), ALICE, 1_000, lowerRequest));
        assertTrue(replay.replayed());
        assertEquals(Status.IDEMPOTENCY_CONFLICT, join(economy.adminSet(Optional.empty(), ALICE, 2_000, lowerRequest)).status());

        TransactionResult noop = join(economy.adminSet(Optional.empty(), ALICE, 1_000, UUID.randomUUID()));
        assertEquals(Status.SUCCESS, noop.status());
        assertEquals(Map.of(ALICE, 1_000L), noop.balancesAfter());
        assertEquals(1L, count("SELECT COUNT(*) FROM ledger_tx t WHERE type = 'ADMIN_SET' "
                + "AND NOT EXISTS (SELECT 1 FROM ledger_entry e WHERE e.tx_seq = t.tx_seq)"));
        assertEquals(Status.ACCOUNT_NOT_FOUND, join(economy.adminSet(Optional.empty(), BOB, 5, UUID.randomUUID())).status());
        assertEquals(Status.INVALID_REQUEST, join(economy.adminAdd(Optional.empty(), SystemAccounts.SINK, 5, UUID.randomUUID())).status());
        assertEquals(1_000, economy.getBalance(ALICE));
    }

    @Test
    void noOpAdminSetReplayDistinguishesTargetAndBalance() {
        join(economy.adminAdd(Optional.empty(), ALICE, 500, UUID.randomUUID()));
        join(economy.adminAdd(Optional.empty(), BOB, 500, UUID.randomUUID()));
        UUID request = UUID.randomUUID();
        TransactionResult noop = join(economy.adminSet(Optional.empty(), ALICE, 500, request));
        assertEquals(Status.SUCCESS, noop.status());

        TransactionResult replay = join(economy.adminSet(Optional.empty(), ALICE, 500, request));
        assertTrue(replay.replayed());
        assertEquals(noop.transactionId(), replay.transactionId());
        assertEquals(Map.of(ALICE, 500L), replay.balancesAfter());
        assertEquals(Status.IDEMPOTENCY_CONFLICT, join(economy.adminSet(Optional.empty(), BOB, 500, request)).status());
        assertEquals(Status.IDEMPOTENCY_CONFLICT, join(economy.adminSet(Optional.empty(), ALICE, 501, request)).status());
        assertEquals(Status.IDEMPOTENCY_CONFLICT, join(economy.adminAdd(Optional.empty(), ALICE, 500, request)).status());
        assertEquals(500, economy.getBalance(ALICE));
        assertEquals(500, economy.getBalance(BOB));
        assertEquals(Ledger.adminSetHash(ALICE, 500), text("SELECT request_hash FROM ledger_tx WHERE idempotency_key = 'admin:"
                + request + "'"));
    }

    @Test
    void adminSetReplaysAfterLaterWritesAndConfigChanges() {
        join(economy.adminAdd(Optional.empty(), ALICE, 100, UUID.randomUUID()));
        UUID request = UUID.randomUUID();
        TransactionResult original = join(economy.adminSet(Optional.empty(), ALICE, 900, request));
        join(economy.adminAdd(Optional.empty(), ALICE, 50, UUID.randomUUID()));
        config.set(withAccounts(0, 800, 100));

        TransactionResult replay = join(economy.adminSet(Optional.empty(), ALICE, 900, request));
        assertTrue(replay.replayed());
        assertEquals(original.transactionId(), replay.transactionId());
        assertEquals(Map.of(ALICE, 900L), replay.balancesAfter());
        assertEquals(950, economy.getBalance(ALICE));
        assertEquals(Status.IDEMPOTENCY_CONFLICT, join(economy.adminSet(Optional.empty(), ALICE, 950, request)).status());
        assertEquals(Status.LIMIT_EXCEEDED, join(economy.adminSet(Optional.empty(), ALICE, 900, UUID.randomUUID())).status());
        assertEquals(3L, count("SELECT COUNT(*) FROM ledger_tx"));
    }

    @Test
    void escrowReturnsAndCoinflipPayoutsIgnoreBalanceCap() throws StorageException {
        config.set(withAccounts(0, 1_000, 100));
        join(economy.adminAdd(Optional.empty(), ALICE, 1_000, UUID.randomUUID()));
        join(economy.adminAdd(Optional.empty(), BOB, 1_000, UUID.randomUUID()));
        assertCommitted(post(TransactionType.COINFLIP_ESCROW, "c:1:creator", new Posting(ALICE, -300), new Posting(SystemAccounts.ESCROW, 300)));
        assertCommitted(post(TransactionType.COINFLIP_ESCROW, "c:1:acceptor", new Posting(BOB, -300), new Posting(SystemAccounts.ESCROW, 300)));
        assertCommitted(post(TransactionType.COINFLIP_ESCROW, "c:2:creator", new Posting(BOB, -200), new Posting(SystemAccounts.ESCROW, 200)));
        assertCommitted(post(TransactionType.BUY_ORDER_ESCROW, "o:1", new Posting(BOB, -100), new Posting(SystemAccounts.ESCROW, 100)));
        join(economy.adminAdd(Optional.empty(), ALICE, 300, UUID.randomUUID()));
        join(economy.adminAdd(Optional.empty(), BOB, 600, UUID.randomUUID()));

        assertCommitted(post(TransactionType.COINFLIP_PAYOUT, "c:1:payout", new Posting(SystemAccounts.ESCROW, -600),
                new Posting(ALICE, 590), new Posting(SystemAccounts.SINK, 10)));
        assertCommitted(post(TransactionType.COINFLIP_REFUND, "c:2:refund", new Posting(SystemAccounts.ESCROW, -200), new Posting(BOB, 200)));
        assertCommitted(post(TransactionType.BUY_ORDER_REFUND, "o:1:refund", new Posting(SystemAccounts.ESCROW, -100), new Posting(BOB, 100)));
        assertEquals(1_590, economy.getBalance(ALICE));
        assertEquals(1_300, economy.getBalance(BOB));
        assertEquals(0, economy.cache().systemBalance(SystemAccounts.ESCROW));
    }

    @Test
    void capExemptionRequiresEscrowAsOnlyDebitAndAnExemptType() throws StorageException {
        config.set(withAccounts(0, 1_000, 100));
        join(economy.adminAdd(Optional.empty(), ALICE, 1_000, UUID.randomUUID()));
        join(economy.adminAdd(Optional.empty(), BOB, 500, UUID.randomUUID()));
        assertEquals(new PostResult.Rejected(Status.LIMIT_EXCEEDED, Optional.of(ALICE)),
                post(TransactionType.COINFLIP_PAYOUT, "mint:payout", new Posting(SystemAccounts.MINT, -5), new Posting(ALICE, 5)));
        assertEquals(new PostResult.Rejected(Status.LIMIT_EXCEEDED, Optional.of(ALICE)),
                post(TransactionType.COINFLIP_REFUND, "player:refund", new Posting(BOB, -5), new Posting(ALICE, 5)));
        assertCommitted(post(TransactionType.BUY_ORDER_ESCROW, "o:2", new Posting(BOB, -50), new Posting(SystemAccounts.ESCROW, 50)));
        assertEquals(new PostResult.Rejected(Status.LIMIT_EXCEEDED, Optional.of(ALICE)),
                post(TransactionType.BUY_ORDER_FILL, "o:2:fill", new Posting(SystemAccounts.ESCROW, -50), new Posting(ALICE, 50)));
        assertCommitted(post(TransactionType.BUY_ORDER_REFUND, "o:2:refund", new Posting(SystemAccounts.ESCROW, -50), new Posting(BOB, 50)));
        assertEquals(Status.LIMIT_EXCEEDED, join(economy.transfer(BOB, ALICE, 1, "r", "t")).status());
        assertEquals(1_000, economy.getBalance(ALICE));
    }

    @Test
    void balancesAboveCapCanStillBeDebited() {
        join(economy.adminAdd(Optional.empty(), ALICE, 5_000, UUID.randomUUID()));
        join(economy.adminAdd(Optional.empty(), BOB, 100, UUID.randomUUID()));
        config.set(withAccounts(0, 1_000, 100));
        assertEquals(Status.SUCCESS, join(economy.withdraw(ALICE, 100, "r", "w")).status());
        assertEquals(Status.SUCCESS, join(economy.pay(ALICE, BOB, 100, UUID.randomUUID())).status());
        assertEquals(Status.SUCCESS, join(economy.adminRemove(Optional.empty(), ALICE, 100, UUID.randomUUID())).status());
        assertEquals(Status.LIMIT_EXCEEDED, join(economy.deposit(ALICE, 1, "r", "d")).status());
        assertEquals(4_700, economy.getBalance(ALICE));
    }

    @Test
    void exemptPayoutStillRejectsLongOverflowWithoutWriting() throws StorageException {
        config.set(withAccounts(0, Long.MAX_VALUE, 100));
        PostResult overflow = db.writeBlocking("overflow", tx -> {
            economy.ledger().post(tx, request(TransactionType.ADMIN_ADD, "max:alice",
                    new Posting(SystemAccounts.MINT, -Long.MAX_VALUE), new Posting(ALICE, Long.MAX_VALUE)));
            economy.ledger().post(tx, request(TransactionType.ADMIN_ADD, "max:bob",
                    new Posting(SystemAccounts.MINT, -1), new Posting(BOB, 1)));
            economy.ledger().post(tx, request(TransactionType.COINFLIP_ESCROW, "max:escrow",
                    new Posting(BOB, -1), new Posting(SystemAccounts.ESCROW, 1)));
            long escrowBefore = economy.ledger().balance(tx, SystemAccounts.ESCROW);
            PostResult result = economy.ledger().post(tx, request(TransactionType.COINFLIP_PAYOUT, "max:payout",
                    new Posting(SystemAccounts.ESCROW, -1), new Posting(ALICE, 1)));
            assertEquals(escrowBefore, economy.ledger().balance(tx, SystemAccounts.ESCROW));
            assertEquals(Long.MAX_VALUE, economy.ledger().balance(tx, ALICE));
            tx.setRollbackOnly();
            return result;
        });
        assertEquals(new PostResult.Rejected(Status.LIMIT_EXCEEDED, Optional.of(ALICE)), overflow);
        assertEquals(0L, count("SELECT COUNT(*) FROM ledger_tx"));
    }

    @Test
    void leaderboardOrdersByBalanceThenAccountIdAndExcludesSystem() {
        join(economy.deposit(CAROL, 300, "r", "c"));
        join(economy.deposit(BOB, 500, "r", "b"));
        join(economy.deposit(ALICE, 500, "r", "a"));
        List<UUID> ranked = economy.cache().top(10).stream().map(AccountSnapshot::accountId).toList();
        assertEquals(List.of(ALICE, BOB, CAROL), ranked);
        assertEquals(List.of(ALICE), economy.cache().top(1).stream().map(AccountSnapshot::accountId).toList());
        assertEquals(Optional.empty(), economy.getAccountSnapshot(SystemAccounts.MINT));
        assertEquals(-1_300, economy.cache().systemBalance(SystemAccounts.MINT));
    }

    @Test
    void historyIsNewestFirstWithCounterpartyThenLegacyAndZeroBasedPages() throws StorageException {
        config.set(withAccounts(0, 1_000_000, 1));
        join(economy.ensureAccount(ALICE, "Alice"));
        join(economy.ensureAccount(BOB, "Bob"));
        join(economy.adminAdd(Optional.empty(), ALICE, 1_000, UUID.randomUUID()));
        clock.advance(Duration.ofMinutes(1));
        join(economy.pay(ALICE, BOB, 250, UUID.randomUUID()));
        db.writeBlocking("legacy", tx -> {
            try (PreparedStatement insert = tx.connection().prepareStatement(
                    "INSERT INTO legacy_history (account_id, occurred_at, kind, amount, description) VALUES (?, ?, ?, ?, ?)")) {
                insert.setString(1, ALICE.toString());
                insert.setLong(2, 5);
                insert.setString(3, "SHOP_SALE");
                insert.setLong(4, 42);
                insert.setString(5, "old sale");
                insert.executeUpdate();
            }
            return null;
        });

        List<HistoryEntry> page = join(economy.history(ALICE, 0));
        assertEquals(1, page.size());
        assertEquals("TRANSFER", page.get(0).kind());
        assertEquals(-250, page.get(0).delta());
        assertEquals(750, page.get(0).balanceAfter().orElseThrow());
        assertEquals(Optional.of(BOB), page.get(0).counterparty());
        HistoryEntry admin = join(economy.history(ALICE, 1)).get(0);
        assertEquals("ADMIN_ADD", admin.kind());
        assertEquals(Optional.empty(), admin.counterparty());
        HistoryEntry legacy = join(economy.history(ALICE, 2)).get(0);
        assertEquals("SHOP_SALE", legacy.kind());
        assertEquals(Optional.empty(), legacy.transactionId());
        assertTrue(legacy.balanceAfter().isEmpty());
        assertEquals(List.of(), join(economy.history(ALICE, 3)));
        assertThrows(IllegalArgumentException.class, () -> economy.history(ALICE, -1));
    }

    @Test
    void weeklyMinimumTracksLowestBalancePerIsoWeek() {
        join(economy.deposit(ALICE, 1_000, "r", "d1"));
        join(economy.withdraw(ALICE, 600, "r", "w1"));
        join(economy.deposit(ALICE, 5_000, "r", "d2"));
        assertEquals(0L, count("SELECT min_balance FROM account_week_min WHERE iso_week = '2026-W51'"));
        clock.advance(Duration.ofDays(7));
        join(economy.withdraw(ALICE, 100, "r", "w2"));
        assertEquals(5_300L, count("SELECT min_balance FROM account_week_min WHERE iso_week = '2026-W52'"));
        assertEquals(0L, count("SELECT COUNT(*) FROM account_week_min WHERE account_id LIKE '00000000-%'"));
        assertEquals("2020-W53", Ledger.isoWeek(Instant.parse("2021-01-03T12:00:00Z").toEpochMilli()));
    }

    @Test
    void compositeTransactionIsAtomicAndCachePublishesOnlyOnCommit() throws StorageException {
        join(economy.deposit(ALICE, 1_000, "r", "seed"));
        TransactionResult rolledBack = db.writeBlocking("composite", tx -> {
            PostResult escrow = economy.ledger().post(tx, new LedgerRequest(TransactionType.COINFLIP_ESCROW,
                    "coinflip:x:escrow:creator", "stake", Optional.empty(),
                    List.of(new Posting(ALICE, -400), new Posting(SystemAccounts.ESCROW, 400))));
            assertTrue(escrow instanceof PostResult.Committed);
            PostResult second = economy.ledger().post(tx, new LedgerRequest(TransactionType.COINFLIP_ESCROW,
                    "coinflip:x:escrow:acceptor", "stake", Optional.empty(),
                    List.of(new Posting(BOB, -400), new Posting(SystemAccounts.ESCROW, 400))));
            assertEquals(new PostResult.Rejected(Status.ACCOUNT_NOT_FOUND, Optional.of(BOB)), second);
            tx.setRollbackOnly();
            return economy.ledger().toResult(second, TransactionType.COINFLIP_ESCROW, 400);
        });
        assertEquals(Status.ACCOUNT_NOT_FOUND, rolledBack.status());
        assertEquals(1_000, economy.getBalance(ALICE));
        assertEquals(0, economy.cache().systemBalance(SystemAccounts.ESCROW));
        assertEquals(1L, count("SELECT COUNT(*) FROM ledger_tx"));

        db.writeBlocking("multi", tx -> {
            economy.ledger().post(tx, new LedgerRequest(TransactionType.ADMIN_ADD, "multi:1", "r", Optional.empty(),
                    List.of(new Posting(SystemAccounts.MINT, -50), new Posting(ALICE, 50))));
            economy.ledger().post(tx, new LedgerRequest(TransactionType.ADMIN_REMOVE, "multi:2", "r", Optional.empty(),
                    List.of(new Posting(ALICE, -30), new Posting(SystemAccounts.SINK, 30))));
            assertEquals(1_020, economy.ledger().balance(tx, ALICE));
            assertEquals(1_000, economy.getBalance(ALICE));
            return null;
        });
        assertEquals(1_020, economy.getBalance(ALICE));
    }

    @Test
    void ledgerRejectsMalformedRequestsAsProgrammingErrors() {
        assertThrows(IllegalArgumentException.class, () -> db.writeBlocking("bad", tx -> economy.ledger().post(tx,
                new LedgerRequest(TransactionType.DEPOSIT, "bad:1", "r", Optional.empty(),
                        List.of(new Posting(ALICE, 5))))));
        assertThrows(IllegalArgumentException.class, () -> db.writeBlocking("bad", tx -> economy.ledger().post(tx,
                new LedgerRequest(TransactionType.DEPOSIT, "bad:2", "r", Optional.empty(), List.of()))));
        assertThrows(IllegalStateException.class, () -> db.writeBlocking("bad", tx -> economy.ledger().post(tx,
                new LedgerRequest(TransactionType.COINFLIP_PAYOUT, "bad:3", "r", Optional.empty(),
                        List.of(new Posting(SystemAccounts.ESCROW, -5), new Posting(ALICE, 5))))));
    }

    @Test
    void postingsAreMergedPerAccountBeforeHashing() throws StorageException {
        LedgerRequest split = new LedgerRequest(TransactionType.ADMIN_ADD, "merge:1", "r", Optional.empty(),
                List.of(new Posting(SystemAccounts.MINT, -3), new Posting(ALICE, 1), new Posting(SystemAccounts.MINT, -2),
                        new Posting(ALICE, 4), new Posting(BOB, 0)));
        LedgerRequest merged = new LedgerRequest(TransactionType.ADMIN_ADD, "merge:1", "other", Optional.empty(),
                List.of(new Posting(ALICE, 5), new Posting(SystemAccounts.MINT, -5)));
        PostResult first = db.writeBlocking("split", tx -> economy.ledger().post(tx, split));
        PostResult replay = db.writeBlocking("merged", tx -> economy.ledger().post(tx, merged));
        assertEquals(((PostResult.Committed) first).transactionId(), ((PostResult.Committed) replay).transactionId());
        assertTrue(((PostResult.Committed) replay).replayed());
        assertEquals(2L, count("SELECT COUNT(*) FROM ledger_entry"));
        assertTrue(economy.cache().get(BOB).isEmpty());
    }

    @Test
    void refreshCacheReloadsCommittedRowsWrittenOutsideTheLedger() throws StorageException {
        join(economy.ensureAccount(ALICE, "Alice"));
        db.writeBlocking("rename", tx -> {
            try (PreparedStatement update = tx.connection().prepareStatement("UPDATE accounts SET name = 'Alicia' WHERE account_id = ?")) {
                update.setString(1, ALICE.toString());
                update.executeUpdate();
            }
            return null;
        });
        assertTrue(economy.cache().byName("Alicia").isEmpty());
        join(economy.refreshCache());
        assertEquals(ALICE, economy.cache().byName("alicia").orElseThrow().accountId());
    }

    @Test
    void verifierReportsEachBrokenInvariant() throws StorageException {
        join(economy.deposit(ALICE, 10, "r", "k"));
        String rogue = UUID.randomUUID().toString();
        List<String> problems = db.writeBlocking("tamper", tx -> {
            tx.connection().createStatement().executeUpdate("INSERT INTO accounts (account_id, kind, balance, created_at, "
                    + "updated_at) VALUES ('" + rogue + "', 'PLAYER', 7, 0, 0)");
            tx.connection().createStatement().executeUpdate("UPDATE accounts SET balance = 3 WHERE account_id = '"
                    + SystemAccounts.ESCROW + "'");
            List<String> found = LedgerVerifier.verify(tx.connection());
            tx.setRollbackOnly();
            return found;
        });
        assertEquals(4, problems.size(), problems.toString());
        assertTrue(problems.get(0).startsWith("sum of account balances is 10"));
        assertThrows(StorageException.class, () -> db.writeBlocking("unbalanced", tx -> {
            tx.connection().createStatement().executeUpdate("INSERT INTO ledger_tx (tx_id, type, idempotency_key, "
                    + "request_hash, reason, created_at) VALUES ('t', 'DEPOSIT', 'x', 'h', 'r', 0)");
            if (LedgerVerifier.verify(tx.connection()).size() == 1) {
                throw new SQLException("detected");
            }
            return null;
        }));
    }

    @Test
    void ledgerRowsAreAppendOnly() {
        join(economy.deposit(ALICE, 10, "r", "k"));
        assertThrows(StorageException.class, () -> db.writeBlocking("tamper", tx -> {
            tx.connection().createStatement().executeUpdate("DELETE FROM ledger_entry");
            return null;
        }));
    }

    private PostResult post(TransactionType type, String key, Posting... postings) throws StorageException {
        return db.writeBlocking("post", tx -> {
            PostResult result = economy.ledger().post(tx, request(type, key, postings));
            if (result instanceof PostResult.Rejected) {
                tx.setRollbackOnly();
            }
            return result;
        });
    }

    private static LedgerRequest request(TransactionType type, String key, Posting... postings) {
        return new LedgerRequest(type, key, "test", Optional.empty(), List.of(postings));
    }

    private static void assertCommitted(PostResult result) {
        assertTrue(result instanceof PostResult.Committed, result.toString());
    }

    private long count(String sql) {
        try {
            return db.readBlocking("count", c -> {
                try (PreparedStatement statement = c.prepareStatement(sql); ResultSet rows = statement.executeQuery()) {
                    rows.next();
                    return rows.getLong(1);
                }
            });
        } catch (StorageException e) {
            throw new AssertionError(e);
        }
    }

    private String text(String sql) {
        try {
            return db.readBlocking("text", c -> text(c.prepareStatement(sql)));
        } catch (StorageException e) {
            throw new AssertionError(e);
        }
    }

    private static String text(PreparedStatement statement) throws SQLException {
        try (statement; ResultSet rows = statement.executeQuery()) {
            rows.next();
            return rows.getString(1);
        }
    }

    private static <T> T join(CompletableFuture<T> future) {
        assertFalse(future.isCompletedExceptionally(), "future failed");
        return future.join();
    }

    private static EconomyConfig withAccounts(long startingBalance, long maxBalance, long minPay) {
        int historyPageSize = 1;
        EconomyConfig base = EconomyConfig.defaults();
        return new EconomyConfig(base.configVersion(), base.currency(),
                new AccountSettings(startingBalance, maxBalance, minPay, 10, historyPageSize), base.market(), base.daily(),
                base.coinflip(), base.interest(), base.storage(), base.trade(), base.games());
    }

    private static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}

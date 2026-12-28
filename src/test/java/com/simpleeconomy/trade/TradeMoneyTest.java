package com.simpleeconomy.trade;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.config.ConfigCodec;
import com.simpleeconomy.config.ConfigException;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.economy.LedgerVerifier;
import com.simpleeconomy.economy.SystemAccounts;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;
import com.simpleeconomy.trade.TradeMoney.Reason;
import com.simpleeconomy.trade.TradeMoney.Refusal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TradeMoneyTest {
    private static final UUID FIRST = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
    private static final UUID SECOND = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");
    private static final UUID EXCHANGE = UUID.fromString("cccccccc-0000-0000-0000-000000000003");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-28T12:00:00Z"), ZoneOffset.UTC);
    private static final long LIMIT = 100_000;
    private static final Optional<Refusal> ACCEPTED = Optional.empty();

    @TempDir
    Path dir;

    private volatile EconomyConfig config;
    private DbExecutor db;
    private EconomyService economy;

    @BeforeEach
    void open() throws Exception {
        config = withLimit(LIMIT);
        db = DbExecutor.open(dir.resolve("economy.sqlite"), config.storage(), Runnable::run, CLOCK);
        economy = new EconomyService(db, () -> config, CLOCK);
        economy.start();
    }

    @AfterEach
    void verifyAndClose() throws StorageException {
        try {
            assertEquals(List.of(), db.readBlocking("test.verify", LedgerVerifier::verify));
        } finally {
            db.close();
        }
    }

    @Test
    void bothSidesPayInOneNettedEntry() throws Exception {
        fund(1_000, 1_000);
        TradeMoney money = trade(300, 100, 0);
        assertEquals(ACCEPTED, check(money));
        assertBalances(1_000, 1_000, 0);

        assertEquals(ACCEPTED, settle(money));
        assertBalances(800, 1_200, 0);
        assertEquals(List.of("TRADE|trade:" + EXCHANGE + "|trade|null"), trades());
        assertEquals(2, number("SELECT COUNT(*) FROM ledger_entry e JOIN ledger_tx t ON t.tx_seq = e.tx_seq WHERE t.type = 'TRADE'"));
    }

    @Test
    void oneSidePaysEverythingItHas() throws Exception {
        fund(1_000, 0);
        assertEquals(ACCEPTED, settle(trade(1_000, 0, 0)));
        assertBalances(0, 1_000, 0);
    }

    @Test
    void equalAmountsWithoutTaxPostNothing() throws Exception {
        fund(500, 500);
        assertEquals(ACCEPTED, settle(trade(500, 500, 0)));
        assertEquals(ACCEPTED, settle(trade(0, 0, 0)));
        assertBalances(500, 500, 0);
        assertEquals(List.of(), trades());
    }

    @Test
    void equalAmountsWithoutTaxStillNeedTheFullAmount() throws Exception {
        fund(500, 499);
        assertRefused(trade(500, 500, 0), Reason.INSUFFICIENT_FUNDS, SECOND);
    }

    @Test
    void equalAmountsWithTaxStillPayTheTax() throws Exception {
        fund(1_000, 1_000);
        assertEquals(ACCEPTED, settle(trade(1_000, 1_000, 500)));
        assertBalances(950, 950, 100);
    }

    @Test
    void taxRoundsDownPerSide() throws Exception {
        TradeMoney money = trade(199, 39, 250);
        assertEquals(new TradeMoney(FIRST, SECOND, 199, 39, 4, 0), money);
        assertEquals(39, money.firstReceives());
        assertEquals(195, money.secondReceives());

        fund(1_000, 1_000);
        assertEquals(ACCEPTED, settle(money));
        assertBalances(840, 1_156, 4);
    }

    @Test
    void fullTaxSendsAllCoinsToTheSink() throws Exception {
        fund(300, 200);
        assertEquals(ACCEPTED, settle(trade(300, 200, 10_000)));
        assertBalances(0, 0, 500);
    }

    @Test
    void largestAmountsDoNotOverflow() {
        TradeMoney money = trade(Long.MAX_VALUE, Long.MAX_VALUE, 10_000);
        assertEquals(Long.MAX_VALUE, money.firstTax());
        assertEquals(0, money.firstReceives());
        assertEquals(Long.MAX_VALUE, trade(Long.MAX_VALUE, 0, 0).secondReceives());
    }

    @Test
    void hugeOfferIsRefusedForFunds() throws Exception {
        fund(1_000, 1_000);
        assertRefused(trade(Long.MAX_VALUE, Long.MAX_VALUE, 10_000), Reason.INSUFFICIENT_FUNDS, FIRST);
    }

    @Test
    void nobodyPaysWithIncomingCoins() throws Exception {
        fund(100, 1_000);
        assertRefused(trade(101, 1_000, 0), Reason.INSUFFICIENT_FUNDS, FIRST);
        assertRefused(TradeMoney.of(SECOND, FIRST, 1_000, 101, 0), Reason.INSUFFICIENT_FUNDS, FIRST);
    }

    @Test
    void playerWithoutAccountCannotPayButCanReceive() throws Exception {
        add(FIRST, 1_000);
        assertRefused(trade(0, 1, 0), Reason.INSUFFICIENT_FUNDS, SECOND);
        assertEquals(ACCEPTED, settle(trade(400, 0, 0)));
        assertBalances(600, 400, 0);
    }

    @Test
    void balanceLimitIsExactForTheSecondPlayer() throws Exception {
        fund(5_000, LIMIT - 1_000);
        assertRefused(trade(1_001, 0, 0), Reason.LIMIT_EXCEEDED, SECOND);
        assertEquals(ACCEPTED, settle(trade(1_000, 0, 0)));
        assertBalances(4_000, LIMIT, 0);
    }

    @Test
    void balanceLimitIsExactForTheFirstPlayer() throws Exception {
        fund(LIMIT - 1_000, 5_000);
        assertRefused(trade(0, 1_001, 0), Reason.LIMIT_EXCEEDED, FIRST);
        assertEquals(ACCEPTED, settle(trade(0, 1_000, 0)));
        assertBalances(LIMIT, 4_000, 0);
    }

    @Test
    void balanceLimitCountsTheNetChangeAfterTax() throws Exception {
        fund(5_000, LIMIT - 990);
        assertRefused(trade(3_001, 2_010, 0), Reason.LIMIT_EXCEEDED, SECOND);
        assertRefused(trade(1_001, 0, 99), Reason.LIMIT_EXCEEDED, SECOND);
        assertEquals(ACCEPTED, settle(trade(1_000, 0, 100)));
        assertBalances(4_000, LIMIT, 10);
    }

    @Test
    void accountAboveALoweredLimitCanStillPay() throws Exception {
        fund(5_000, 5_000);
        config = withLimit(1_000);
        assertRefused(trade(1, 0, 0), Reason.LIMIT_EXCEEDED, SECOND);
        assertEquals(ACCEPTED, settle(trade(5_000, 5_000, 1_000)));
        assertBalances(4_500, 4_500, 1_000);
    }

    @Test
    void settleTestsTheBalancesAgain() throws Exception {
        fund(1_000, 1_000);
        TradeMoney money = trade(1_000, 500, 0);
        assertEquals(ACCEPTED, check(money));
        assertEquals(TransactionResult.Status.SUCCESS,
                economy.adminRemove(Optional.empty(), FIRST, 1, UUID.randomUUID()).get(10, TimeUnit.SECONDS).status());
        assertRefused(money, Reason.INSUFFICIENT_FUNDS, FIRST);
    }

    @Test
    void limitLoweredJustBeforeThePostIsARefusal() throws Exception {
        fund(5_000, LIMIT);
        EconomyConfig before = withLimit(LIMIT * 2);
        TradeMoney money = trade(1_000, 0, 0);
        assertEquals(Optional.of(new Refusal(Reason.LIMIT_EXCEEDED, SECOND)),
                db.writeBlocking("test.settle", tx -> money.work(EXCHANGE, economy.ledger(), () -> before).settle(tx)));
        assertBalances(5_000, LIMIT, 0);
        assertEquals(List.of(), trades());
    }

    @Test
    void oneExchangeIdMovesCoinsOnlyOnce() throws Exception {
        fund(1_000, 1_000);
        assertEquals(ACCEPTED, settle(trade(100, 0, 0)));
        assertThrows(IllegalStateException.class, () -> settle(trade(100, 0, 0)));
        assertThrows(IllegalStateException.class, () -> settle(trade(200, 0, 0)));
        assertBalances(900, 1_100, 0);
        assertEquals(1, trades().size());
    }

    @Test
    void invalidTermsAreRejected() {
        assertInvalid(() -> trade(-1, 0, 0));
        assertInvalid(() -> trade(0, -1, 0));
        assertInvalid(() -> trade(1, 1, -1));
        assertInvalid(() -> trade(1, 1, 10_001));
        assertInvalid(() -> new TradeMoney(FIRST, SECOND, 10, 0, 11, 0));
        assertInvalid(() -> new TradeMoney(FIRST, SECOND, 0, 10, 0, -1));
        assertInvalid(() -> TradeMoney.of(FIRST, FIRST, 1, 1, 0));
        assertInvalid(() -> TradeMoney.of(FIRST, SystemAccounts.SINK, 1, 0, 0));
        assertInvalid(() -> TradeMoney.of(SystemAccounts.MINT, SECOND, 1, 0, 0));
    }

    private static TradeMoney trade(long firstCoins, long secondCoins, int taxBps) {
        return TradeMoney.of(FIRST, SECOND, firstCoins, secondCoins, taxBps);
    }

    private static void assertInvalid(Executable terms) {
        assertThrows(IllegalArgumentException.class, terms);
    }

    private static EconomyConfig withLimit(long maxBalance) throws ConfigException {
        JsonObject root = JsonParser.parseString(ConfigCodec.write(EconomyConfig.defaults())).getAsJsonObject();
        JsonObject accounts = root.getAsJsonObject("accounts");
        accounts.addProperty("startingBalance", "0");
        accounts.addProperty("maxBalance", new Money(Money.DEFAULT_CURRENCY).formatPlain(maxBalance));
        return ConfigCodec.parse(root.toString());
    }

    private void fund(long first, long second) throws Exception {
        add(FIRST, first);
        add(SECOND, second);
    }

    private void add(UUID player, long amount) throws Exception {
        if (amount > 0) {
            assertEquals(TransactionResult.Status.SUCCESS,
                    economy.adminAdd(Optional.empty(), player, amount, UUID.randomUUID()).get(10, TimeUnit.SECONDS).status());
        }
    }

    private Optional<Refusal> check(TradeMoney money) throws StorageException {
        return db.writeBlocking("test.check", tx -> money.work(EXCHANGE, economy.ledger(), () -> config).check(tx));
    }

    private Optional<Refusal> settle(TradeMoney money) throws StorageException {
        return db.writeBlocking("test.settle", tx -> money.work(EXCHANGE, economy.ledger(), () -> config).settle(tx));
    }

    private void assertRefused(TradeMoney money, Reason reason, UUID player) throws StorageException {
        List<Long> before = balances();
        Optional<Refusal> refusal = Optional.of(new Refusal(reason, player));
        assertEquals(refusal, check(money));
        assertEquals(refusal, settle(money));
        assertEquals(before, balances());
        assertEquals(List.of(), trades());
    }

    private void assertBalances(long first, long second, long sink) throws StorageException {
        assertEquals(List.of(first, second, sink), balances());
    }

    private List<Long> balances() throws StorageException {
        return db.writeBlocking("test.balances", tx -> List.of(economy.ledger().balance(tx, FIRST),
                economy.ledger().balance(tx, SECOND), economy.ledger().balance(tx, SystemAccounts.SINK)));
    }

    private List<String> trades() throws StorageException {
        return rows("SELECT type || '|' || idempotency_key || '|' || reason || '|' || COALESCE(actor_id, 'null') "
                + "FROM ledger_tx WHERE type = 'TRADE'");
    }

    private long number(String sql) throws StorageException {
        return Long.parseLong(rows(sql).get(0));
    }

    private List<String> rows(String sql) throws StorageException {
        return db.readBlocking("test.rows", c -> {
            List<String> rows = new ArrayList<>();
            try (PreparedStatement statement = c.prepareStatement(sql); ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    rows.add(result.getString(1));
                }
            }
            return rows;
        });
    }
}

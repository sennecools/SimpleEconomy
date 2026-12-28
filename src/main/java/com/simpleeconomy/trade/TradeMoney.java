package com.simpleeconomy.trade;

import com.simpleeconomy.api.TransactionResult.Status;
import com.simpleeconomy.api.TransactionType;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.economy.Ledger;
import com.simpleeconomy.economy.LedgerRequest;
import com.simpleeconomy.economy.PostResult;
import com.simpleeconomy.economy.Posting;
import com.simpleeconomy.economy.SystemAccounts;
import com.simpleeconomy.inventory.ExchangeWork;
import com.simpleeconomy.storage.Tx;

import java.math.RoundingMode;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** The coins each side gives and the tax on them, fixed when the terms are frozen. */
public record TradeMoney(UUID first, UUID second, long firstCoins, long secondCoins, long firstTax, long secondTax) {

    public enum Reason { INSUFFICIENT_FUNDS, LIMIT_EXCEEDED }

    /** The player is the one whose balance is too low or whose account would be too full. */
    public record Refusal(Reason reason, UUID player) {
        public Refusal {
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(player, "player");
        }
    }

    public TradeMoney {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        if (first.equals(second)) {
            throw new IllegalArgumentException("a player cannot trade with themselves: " + first);
        }
        if (SystemAccounts.isSystem(first) || SystemAccounts.isSystem(second)) {
            throw new IllegalArgumentException("a system account cannot trade");
        }
        requireTax(firstCoins, firstTax);
        requireTax(secondCoins, secondTax);
    }

    public static TradeMoney of(UUID first, UUID second, long firstCoins, long secondCoins, int taxBps) {
        if (taxBps < 0 || taxBps > Money.BASIS_POINTS_PER_UNIT) {
            throw new IllegalArgumentException("taxBps must be within 0.." + Money.BASIS_POINTS_PER_UNIT + ": " + taxBps);
        }
        return new TradeMoney(first, second, firstCoins, secondCoins, tax(firstCoins, taxBps), tax(secondCoins, taxBps));
    }

    public long firstReceives() {
        return secondCoins - secondTax;
    }

    public long secondReceives() {
        return firstCoins - firstTax;
    }

    /** The config supplier is called on the database thread. */
    public ExchangeWork<Refusal> work(UUID exchangeId, Ledger ledger, Supplier<EconomyConfig> config) {
        return new Work(this, exchangeId, ledger, config);
    }

    private static long tax(long coins, int taxBps) {
        return Money.basisPoints(Money.requireNonNegative(coins), taxBps, RoundingMode.FLOOR);
    }

    private static void requireTax(long coins, long tax) {
        Money.requireNonNegative(coins);
        if (tax < 0 || tax > coins) {
            throw new IllegalArgumentException("tax must be within 0.." + coins + ": " + tax);
        }
    }

    private record Work(TradeMoney money, UUID exchangeId, Ledger ledger, Supplier<EconomyConfig> config)
            implements ExchangeWork<Refusal> {

        private Work {
            Objects.requireNonNull(exchangeId, "exchangeId");
            Objects.requireNonNull(ledger, "ledger");
            Objects.requireNonNull(config, "config");
        }

        @Override
        public Optional<Refusal> check(Tx tx) throws SQLException {
            long firstBalance = ledger.balance(tx, money.first);
            long secondBalance = ledger.balance(tx, money.second);
            // Full amounts, not the net change: nobody may pay with coins that only come from this trade.
            if (firstBalance < money.firstCoins) {
                return refuse(Reason.INSUFFICIENT_FUNDS, money.first);
            }
            if (secondBalance < money.secondCoins) {
                return refuse(Reason.INSUFFICIENT_FUNDS, money.second);
            }
            long maxBalance = config.get().accounts().maxBalance();
            if (overLimit(firstBalance, firstDelta(), maxBalance)) {
                return refuse(Reason.LIMIT_EXCEEDED, money.first);
            }
            if (overLimit(secondBalance, secondDelta(), maxBalance)) {
                return refuse(Reason.LIMIT_EXCEEDED, money.second);
            }
            return Optional.empty();
        }

        @Override
        public Optional<Refusal> settle(Tx tx) throws SQLException {
            Optional<Refusal> refusal = check(tx);
            if (refusal.isPresent()) {
                return refusal;
            }
            long tax = Money.add(money.firstTax, money.secondTax);
            if (firstDelta() == 0 && secondDelta() == 0 && tax == 0) {
                return Optional.empty();
            }
            String key = "trade:" + exchangeId;
            PostResult result = ledger.post(tx, new LedgerRequest(TransactionType.TRADE, key, "trade", Optional.empty(),
                    List.of(new Posting(money.first, firstDelta()), new Posting(money.second, secondDelta()),
                            new Posting(SystemAccounts.SINK, tax))));
            return switch (result) {
                case PostResult.Committed committed -> {
                    // A replay moved no coins now, so the items must not change hands either.
                    if (committed.replayed()) {
                        throw new IllegalStateException(key + " was already posted");
                    }
                    yield Optional.empty();
                }
                case PostResult.Rejected rejected -> {
                    // A config reload can lower the limit between the check above and the post.
                    if (rejected.status() == Status.LIMIT_EXCEEDED && rejected.account().isPresent()) {
                        yield refuse(Reason.LIMIT_EXCEEDED, rejected.account().get());
                    }
                    throw new IllegalStateException(key + " was rejected: " + rejected);
                }
            };
        }

        private long firstDelta() {
            return money.firstReceives() - money.firstCoins;
        }

        private long secondDelta() {
            return money.secondReceives() - money.secondCoins;
        }

        private static boolean overLimit(long balance, long delta, long maxBalance) {
            return delta > 0 && balance > maxBalance - delta;
        }

        private static Optional<Refusal> refuse(Reason reason, UUID player) {
            return Optional.of(new Refusal(reason, player));
        }
    }
}

package com.simpleeconomy.api;

import com.simpleeconomy.api.internal.ApiInstaller;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Frozen public API; amounts are long minor units, full contract in docs/contracts.md section 2. */
public interface SimpleEconomyAPI {

    /** Throws IllegalStateException when SimpleEconomy is not running. */
    static SimpleEconomyAPI get() {
        SimpleEconomyAPI api = ApiInstaller.current();
        if (api == null) {
            throw new IllegalStateException("SimpleEconomy is not running");
        }
        return api;
    }

    static Optional<SimpleEconomyAPI> getIfAvailable() {
        return Optional.ofNullable(ApiInstaller.current());
    }

    /** Committed balance in minor units; 0 for an unknown player. */
    long getBalance(UUID player);

    Optional<AccountSnapshot> getAccountSnapshot(UUID player);

    /** Formats minor units with the configured currency, e.g. "1,234.50 coins". */
    String format(long amount);

    CompletableFuture<TransactionResult> deposit(UUID player, long amount, String reason, String idempotencyKey);

    CompletableFuture<TransactionResult> withdraw(UUID player, long amount, String reason, String idempotencyKey);

    CompletableFuture<TransactionResult> transfer(UUID from, UUID to, long amount, String reason, String idempotencyKey);
}

package com.simpleeconomy.market;

import com.simpleeconomy.api.TransactionResult;

import java.util.Objects;
import java.util.UUID;

public record Buyback(UUID listingId, long quantity, long totalPaid, TransactionResult ledger) {

    public Buyback {
        Objects.requireNonNull(listingId, "listingId");
        Objects.requireNonNull(ledger, "ledger");
    }
}

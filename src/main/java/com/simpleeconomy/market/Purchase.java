package com.simpleeconomy.market;

import com.simpleeconomy.api.TransactionResult;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** inboxIds is empty for a replayed request; the items were delivered to the inbox by the original one. */
public record Purchase(UUID listingId, long quantity, long totalPrice, long tax, List<UUID> inboxIds,
        TransactionResult ledger) {

    public Purchase {
        Objects.requireNonNull(listingId, "listingId");
        inboxIds = List.copyOf(inboxIds);
        Objects.requireNonNull(ledger, "ledger");
    }
}

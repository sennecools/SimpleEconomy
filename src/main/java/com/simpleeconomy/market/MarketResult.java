package com.simpleeconomy.market;

import java.util.Objects;
import java.util.Optional;

/** On STALE_TERMS and OUT_OF_STOCK the value is the current record when it still exists. */
public record MarketResult<T>(MarketStatus status, Optional<T> value) {

    public MarketResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(value, "value");
        if (status == MarketStatus.SUCCESS && value.isEmpty()) {
            throw new IllegalArgumentException("SUCCESS carries a value");
        }
    }

    public static <T> MarketResult<T> success(T value) {
        return new MarketResult<>(MarketStatus.SUCCESS, Optional.of(value));
    }

    public static <T> MarketResult<T> of(MarketStatus status) {
        return new MarketResult<>(status, Optional.empty());
    }

    public static <T> MarketResult<T> of(MarketStatus status, Optional<T> value) {
        return new MarketResult<>(status, value);
    }
}

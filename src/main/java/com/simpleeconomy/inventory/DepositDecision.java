package com.simpleeconomy.inventory;

import java.util.Objects;
import java.util.Optional;

public record DepositDecision<R>(boolean accepted, Optional<R> value) {
    public DepositDecision {
        Objects.requireNonNull(value, "value");
    }
}

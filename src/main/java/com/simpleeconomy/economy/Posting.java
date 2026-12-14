package com.simpleeconomy.economy;

import java.util.Objects;
import java.util.UUID;

public record Posting(UUID account, long delta) {

    public Posting {
        Objects.requireNonNull(account, "account");
    }
}

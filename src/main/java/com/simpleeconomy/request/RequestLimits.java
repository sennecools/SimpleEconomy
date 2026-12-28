package com.simpleeconomy.request;

import java.time.Duration;
import java.util.Objects;

public record RequestLimits(boolean enabled, Duration expiry, Duration cooldown) {

    public RequestLimits {
        Objects.requireNonNull(expiry, "expiry");
        Objects.requireNonNull(cooldown, "cooldown");
    }
}

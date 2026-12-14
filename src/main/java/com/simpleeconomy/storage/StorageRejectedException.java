package com.simpleeconomy.storage;

import java.util.Objects;

public final class StorageRejectedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public enum Reason { BUSY, UNAVAILABLE }

    private final Reason reason;

    public StorageRejectedException(Reason reason, String message) {
        super(message);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public Reason reason() {
        return reason;
    }
}

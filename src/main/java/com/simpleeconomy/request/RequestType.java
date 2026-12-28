package com.simpleeconomy.request;

import java.util.Objects;
import java.util.function.Supplier;

public record RequestType(String id, String noticeKind, Supplier<RequestLimits> limits, boolean autoMatch) {

    public RequestType {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(noticeKind, "noticeKind");
        Objects.requireNonNull(limits, "limits");
    }

    public RequestType(String id, String noticeKind, Supplier<RequestLimits> limits) {
        this(id, noticeKind, limits, false);
    }
}

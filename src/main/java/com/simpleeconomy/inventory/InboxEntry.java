package com.simpleeconomy.inventory;

import java.util.Objects;
import java.util.UUID;

public record InboxEntry(UUID inboxId, UUID account, ItemKey item, long quantity, InboxSource source, String sourceRef,
        InboxState state, long createdAt) {
    public InboxEntry {
        Objects.requireNonNull(inboxId, "inboxId");
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(sourceRef, "sourceRef");
        Objects.requireNonNull(state, "state");
    }
}

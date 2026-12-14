package com.simpleeconomy.market;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record ShopRecord(UUID shopId, ShopKind kind, Optional<UUID> owner, String name, String description, int extraSlots,
        long createdAt, long updatedAt) {

    public ShopRecord {
        Objects.requireNonNull(shopId, "shopId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        if ((kind == ShopKind.PLAYER) != owner.isPresent()) {
            throw new IllegalArgumentException("a PLAYER shop has an owner, an ADMIN shop has none");
        }
    }
}

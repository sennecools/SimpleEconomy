package com.simpleeconomy.economy;

import java.util.List;
import java.util.UUID;

public final class SystemAccounts {

    public static final UUID MINT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    public static final UUID SINK = UUID.fromString("00000000-0000-0000-0000-000000000002");
    public static final UUID ESCROW = UUID.fromString("00000000-0000-0000-0000-000000000003");

    static final List<UUID> ALL = List.of(MINT, SINK, ESCROW);

    private SystemAccounts() {
    }

    public static boolean isSystem(UUID id) {
        return MINT.equals(id) || SINK.equals(id) || ESCROW.equals(id);
    }
}

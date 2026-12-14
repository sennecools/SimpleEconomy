package com.simpleeconomy.inventory;

import java.util.List;
import java.util.UUID;

public interface PlayerInventoryPort {
    UUID playerId();

    boolean isOnline();

    long count(ItemKey item);

    boolean takeAndPersist(UUID handoffId, List<TakeRequest> requests) throws PersistException;

    List<Long> giveAndPersist(UUID handoffId, List<ItemLine> lines) throws PersistException;

    List<HandoffMarker> markers();

    void clearMarker(UUID handoffId);
}

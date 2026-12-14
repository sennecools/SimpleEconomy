package com.simpleeconomy.market;

import com.simpleeconomy.inventory.HandoffDirection;
import com.simpleeconomy.inventory.HandoffMarker;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.inventory.ItemLine;
import com.simpleeconomy.inventory.PersistException;
import com.simpleeconomy.inventory.PlayerInventoryPort;
import com.simpleeconomy.inventory.TakeRequest;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** In-memory player inventory; {@link #duringTake} runs after items left the inventory and before Write B. */
final class FakeSeller implements PlayerInventoryPort {

    private final UUID playerId;
    private final Map<ItemKey, Long> items = new HashMap<>();
    private final List<HandoffMarker> markers = new ArrayList<>();
    volatile Runnable duringTake = () -> {};

    FakeSeller(UUID playerId) {
        this.playerId = playerId;
    }

    synchronized void give(ItemKey item, long quantity) {
        items.merge(item, quantity, Long::sum);
    }

    @Override
    public UUID playerId() {
        return playerId;
    }

    @Override
    public boolean isOnline() {
        return true;
    }

    @Override
    public synchronized long count(ItemKey item) {
        return items.getOrDefault(item, 0L);
    }

    @Override
    public synchronized boolean takeAndPersist(UUID handoffId, List<TakeRequest> requests) {
        for (TakeRequest request : requests) {
            if (count(request.item()) < request.quantity()) {
                return false;
            }
        }
        List<ItemLine> taken = new ArrayList<>();
        for (TakeRequest request : requests) {
            items.merge(request.item(), -request.quantity(), Long::sum);
            items.remove(request.item(), 0L);
            taken.add(new ItemLine(request.item(), request.quantity()));
        }
        markers.add(new HandoffMarker(handoffId, HandoffDirection.FROM_PLAYER, taken));
        Runnable hook = duringTake;
        duringTake = () -> {};
        hook.run();
        return true;
    }

    @Override
    public synchronized List<Long> giveAndPersist(UUID handoffId, List<ItemLine> lines) throws PersistException {
        List<Long> applied = new ArrayList<>();
        for (ItemLine line : lines) {
            items.merge(line.item(), line.quantity(), Long::sum);
            applied.add(line.quantity());
        }
        markers.add(new HandoffMarker(handoffId, HandoffDirection.TO_PLAYER, lines));
        return applied;
    }

    @Override
    public synchronized List<HandoffMarker> markers() {
        return List.copyOf(markers);
    }

    @Override
    public synchronized void clearMarker(UUID handoffId) {
        markers.removeIf(marker -> marker.handoffId().equals(handoffId));
    }
}

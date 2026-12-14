package com.simpleeconomy.inventory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

final class FakeInventoryPort implements PlayerInventoryPort {
    enum Crash { NONE, GIVE_BEFORE_PERSIST, GIVE_AFTER_PERSIST, TAKE_BEFORE_PERSIST, TAKE_AFTER_PERSIST, CLEAR_MARKER }

    static final class SimulatedCrash extends Error {
        private static final long serialVersionUID = 1L;

        SimulatedCrash(Crash point) {
            super("simulated crash at " + point);
        }
    }

    private final UUID playerId;
    private final Map<ItemKey, Long> live;
    private final List<HandoffMarker> liveMarkers;
    private Map<ItemKey, Long> persisted;
    private List<HandoffMarker> persistedMarkers;
    volatile boolean online = true;
    volatile long freeSpace = Long.MAX_VALUE;
    volatile boolean failPersist;
    volatile Crash crash = Crash.NONE;
    final CountDownLatch crashed = new CountDownLatch(1);

    FakeInventoryPort(UUID playerId) {
        this(playerId, new LinkedHashMap<>(), new ArrayList<>());
    }

    private FakeInventoryPort(UUID playerId, Map<ItemKey, Long> items, List<HandoffMarker> markers) {
        this.playerId = playerId;
        this.live = new LinkedHashMap<>(items);
        this.liveMarkers = new ArrayList<>(markers);
        this.persisted = new LinkedHashMap<>(items);
        this.persistedMarkers = new ArrayList<>(markers);
    }

    synchronized FakeInventoryPort restartFromDisk() {
        return new FakeInventoryPort(playerId, persisted, persistedMarkers);
    }

    synchronized void put(ItemKey item, long quantity) {
        live.merge(item, quantity, Long::sum);
        persist();
    }

    synchronized void addPersistedMarker(HandoffMarker marker) {
        liveMarkers.add(marker);
        persist();
    }

    @Override
    public UUID playerId() {
        return playerId;
    }

    @Override
    public boolean isOnline() {
        return online;
    }

    @Override
    public synchronized long count(ItemKey item) {
        return live.getOrDefault(item, 0L);
    }

    @Override
    public synchronized boolean takeAndPersist(UUID handoffId, List<TakeRequest> requests) throws PersistException {
        Map<ItemKey, Long> needed = new LinkedHashMap<>();
        requests.forEach(r -> needed.merge(r.item(), r.quantity(), Long::sum));
        for (Map.Entry<ItemKey, Long> e : needed.entrySet()) {
            if (count(e.getKey()) < e.getValue()) {
                return false;
            }
        }
        Map<ItemKey, Long> before = new LinkedHashMap<>(live);
        List<ItemLine> taken = new ArrayList<>();
        for (TakeRequest r : requests) {
            live.merge(r.item(), -r.quantity(), Long::sum);
            live.remove(r.item(), 0L);
            taken.add(new ItemLine(r.item(), r.quantity()));
        }
        liveMarkers.add(new HandoffMarker(handoffId, HandoffDirection.FROM_PLAYER, taken));
        crashIf(Crash.TAKE_BEFORE_PERSIST);
        if (failPersist) {
            live.clear();
            live.putAll(before);
            liveMarkers.removeIf(m -> m.handoffId().equals(handoffId));
            throw new PersistException("disk full");
        }
        persist();
        crashIf(Crash.TAKE_AFTER_PERSIST);
        return true;
    }

    @Override
    public synchronized List<Long> giveAndPersist(UUID handoffId, List<ItemLine> lines) throws PersistException {
        Map<ItemKey, Long> before = new LinkedHashMap<>(live);
        long space = freeSpace;
        List<Long> applied = new ArrayList<>();
        Map<ItemKey, Long> markerLines = new LinkedHashMap<>();
        for (ItemLine line : lines) {
            long a = Math.min(space, line.quantity());
            space -= a;
            applied.add(a);
            if (a > 0) {
                live.merge(line.item(), a, Long::sum);
                markerLines.merge(line.item(), a, Long::sum);
            }
        }
        if (markerLines.isEmpty()) {
            return applied;
        }
        liveMarkers.add(new HandoffMarker(handoffId, HandoffDirection.TO_PLAYER,
                markerLines.entrySet().stream().map(e -> new ItemLine(e.getKey(), e.getValue())).toList()));
        crashIf(Crash.GIVE_BEFORE_PERSIST);
        if (failPersist) {
            live.clear();
            live.putAll(before);
            liveMarkers.removeIf(m -> m.handoffId().equals(handoffId));
            throw new PersistException("disk full");
        }
        persist();
        freeSpace = space;
        crashIf(Crash.GIVE_AFTER_PERSIST);
        return applied;
    }

    @Override
    public synchronized List<HandoffMarker> markers() {
        return List.copyOf(liveMarkers);
    }

    @Override
    public synchronized void clearMarker(UUID handoffId) {
        crashIf(Crash.CLEAR_MARKER);
        liveMarkers.removeIf(m -> m.handoffId().equals(handoffId));
    }

    synchronized Map<ItemKey, Long> items() {
        return Map.copyOf(live);
    }

    private void persist() {
        persisted = new LinkedHashMap<>(live);
        persistedMarkers = new ArrayList<>(liveMarkers);
    }

    private void crashIf(Crash point) {
        if (crash == point) {
            crashed.countDown();
            throw new SimulatedCrash(point);
        }
    }
}

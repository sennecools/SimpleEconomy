package com.simpleeconomy.economy;

import com.simpleeconomy.api.AccountSnapshot;

import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class EconomyCache {

    private static final Comparator<AccountSnapshot> RANKING = Comparator
            .comparingLong(AccountSnapshot::balance).reversed()
            .thenComparing(snapshot -> snapshot.accountId().toString());

    private volatile State state = new State(Map.of(), Map.of(), Map.of());

    EconomyCache() {
    }

    public Optional<AccountSnapshot> get(UUID player) {
        Objects.requireNonNull(player, "player");
        return Optional.ofNullable(state.players.get(player));
    }

    public Optional<AccountSnapshot> byName(String name) {
        Objects.requireNonNull(name, "name");
        State current = state;
        UUID id = current.names.get(nameKey(name.strip()));
        return id == null ? Optional.empty() : Optional.ofNullable(current.players.get(id));
    }

    public List<AccountSnapshot> top(int limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("limit must not be negative: " + limit);
        }
        List<AccountSnapshot> ranked = state.ranked();
        return ranked.subList(0, Math.min(limit, ranked.size()));
    }

    public long systemBalance(UUID systemAccount) {
        if (!SystemAccounts.isSystem(systemAccount)) {
            throw new IllegalArgumentException("not a system account: " + systemAccount);
        }
        return state.system.getOrDefault(systemAccount, 0L);
    }

    void replace(Collection<AccountSnapshot> players, Map<UUID, Long> system) {
        Map<UUID, AccountSnapshot> byId = new HashMap<>();
        Map<String, UUID> names = new HashMap<>();
        for (AccountSnapshot snapshot : players) {
            byId.put(snapshot.accountId(), snapshot);
        }
        for (AccountSnapshot snapshot : players) {
            snapshot.lastKnownName().ifPresent(name -> names.merge(nameKey(name), snapshot.accountId(),
                    (kept, candidate) -> newer(byId.get(candidate), byId.get(kept)) ? candidate : kept));
        }
        state = new State(byId, names, new HashMap<>(system));
    }

    void apply(Collection<AccountSnapshot> players, Map<UUID, Long> system) {
        if (players.isEmpty() && system.isEmpty()) {
            return;
        }
        State current = state;
        Map<UUID, AccountSnapshot> byId = new HashMap<>(current.players);
        Map<String, UUID> names = new HashMap<>(current.names);
        Map<UUID, Long> balances = new HashMap<>(current.system);
        for (AccountSnapshot snapshot : players) {
            AccountSnapshot previous = byId.put(snapshot.accountId(), snapshot);
            if (previous != null) {
                previous.lastKnownName().ifPresent(name -> names.remove(nameKey(name), previous.accountId()));
            }
        }
        for (AccountSnapshot snapshot : players) {
            snapshot.lastKnownName().ifPresent(name -> names.put(nameKey(name), snapshot.accountId()));
        }
        balances.putAll(system);
        state = new State(byId, names, balances);
    }

    private static boolean newer(AccountSnapshot candidate, AccountSnapshot kept) {
        if (candidate.updatedAt() != kept.updatedAt()) {
            return candidate.updatedAt() > kept.updatedAt();
        }
        return candidate.accountId().toString().compareTo(kept.accountId().toString()) < 0;
    }

    private static String nameKey(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static final class State {
        final Map<UUID, AccountSnapshot> players;
        final Map<String, UUID> names;
        final Map<UUID, Long> system;
        private volatile List<AccountSnapshot> ranked;

        State(Map<UUID, AccountSnapshot> players, Map<String, UUID> names, Map<UUID, Long> system) {
            this.players = Collections.unmodifiableMap(players);
            this.names = Collections.unmodifiableMap(names);
            this.system = Collections.unmodifiableMap(system);
        }

        List<AccountSnapshot> ranked() {
            List<AccountSnapshot> result = ranked;
            if (result == null) {
                result = players.values().stream().sorted(RANKING).toList();
                ranked = result;
            }
            return result;
        }
    }
}

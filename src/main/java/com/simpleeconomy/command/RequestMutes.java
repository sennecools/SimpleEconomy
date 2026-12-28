package com.simpleeconomy.command;

import com.simpleeconomy.SimpleEconomy;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;
import com.simpleeconomy.ui.Feedback;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** The chat requests that players switched off, kept here for as long as Better-UI does not keep the choice. Main thread only. */
final class RequestMutes {

    static final String TURNED_ON = "You get these requests again.";
    static final String TURNED_OFF = "You no longer get these requests.";
    static final String NOT_CHANGED = "This setting could not be changed.";
    static final String NOT_SAVED = "This setting could not be saved, so it is back to what it was.";

    private static final String PREFIX = "request_mute:";

    /** The online players and what Better-UI knows about them. */
    interface Host {
        /** The fallback counts for a player who is offline and for a kind without a choice in Better-UI. */
        boolean wants(UUID player, String kind, boolean fallback);

        void choose(UUID player, String kind, boolean on);

        void tell(UUID player, boolean success, String message);
    }

    private final DbExecutor db;
    private final Host host;
    private final Set<String> stored;
    private final Set<String> muted;
    private final Map<String, Integer> writing = new HashMap<>();

    RequestMutes(EconomyRuntime runtime) throws StorageException {
        this(runtime.db(), host(runtime.server()));
    }

    RequestMutes(DbExecutor db, Host host) throws StorageException {
        this.db = Objects.requireNonNull(db, "db");
        this.host = Objects.requireNonNull(host, "host");
        stored = load(db);
        muted = new HashSet<>(stored);
    }

    boolean wants(UUID player, String kind) {
        return host.wants(player, kind, !muted.contains(key(player, kind)));
    }

    void set(ServerPlayer player, String kind, boolean on) {
        set(player.getUUID(), kind, on);
    }

    boolean wantsAll(UUID player, Set<String> kinds) {
        return kinds.stream().allMatch(kind -> wants(player, kind));
    }

    void set(UUID player, String kind, boolean on) {
        set(player, Set.of(kind), on);
    }

    /** Switches every kind that can be switched and tells the player once. */
    void set(UUID player, Set<String> kinds, boolean on) {
        kinds.forEach(kind -> host.choose(player, kind, on));
        Set<String> accepted = kinds.stream().filter(kind -> host.wants(player, kind, on) == on)
                .collect(Collectors.toUnmodifiableSet());
        if (accepted.size() == kinds.size()) {
            host.tell(player, true, on ? TURNED_ON : TURNED_OFF);
        } else {
            host.tell(player, false, NOT_CHANGED);
        }
        accepted.forEach(kind -> save(player, kind, !on && host.wants(player, kind, true)));
    }

    private void save(UUID player, String kind, boolean mute) {
        String key = key(player, kind);
        put(muted, key, mute);
        if (!writing.containsKey(key) && stored.contains(key) == mute) {
            return;
        }
        writing.merge(key, 1, Integer::sum);
        db.<Void>write("requests.mute", tx -> {
            try (PreparedStatement statement = tx.connection().prepareStatement(mute
                    ? "INSERT INTO meta (key, value) VALUES (?, '1') ON CONFLICT (key) DO NOTHING"
                    : "DELETE FROM meta WHERE key = ?")) {
                statement.setString(1, key);
                statement.executeUpdate();
            }
            return null;
        }).whenComplete((done, failure) -> {
            if (failure == null) {
                put(stored, key, mute);
            } else {
                SimpleEconomy.LOGGER.warn("Could not save a request setting", failure);
            }
            written(player, kind, key);
        });
    }

    // A refused write ends before the ones queued earlier, so only the last to end shows what is stored.
    private void written(UUID player, String kind, String key) {
        if (writing.computeIfPresent(key, (same, count) -> count == 1 ? null : count - 1) != null
                || muted.contains(key) == stored.contains(key)) {
            return;
        }
        boolean before = wants(player, kind);
        put(muted, key, stored.contains(key));
        if (wants(player, kind) != before) {
            host.tell(player, false, NOT_SAVED);
        }
    }

    private static String key(UUID player, String kind) {
        return PREFIX + player + ':' + kind;
    }

    private static void put(Set<String> keys, String key, boolean present) {
        if (present) {
            keys.add(key);
        } else {
            keys.remove(key);
        }
    }

    private static Set<String> load(DbExecutor db) throws StorageException {
        return db.readBlocking("requests.mutes", connection -> {
            Set<String> keys = new HashSet<>();
            try (PreparedStatement statement = connection.prepareStatement("SELECT key FROM meta WHERE key GLOB ?")) {
                statement.setString(1, PREFIX + '*');
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        keys.add(rows.getString(1));
                    }
                }
            }
            return keys;
        });
    }

    private static Host host(MinecraftServer server) {
        return new Host() {
            @Override
            public boolean wants(UUID id, String kind, boolean fallback) {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                return player == null ? fallback : NoticePreferences.wants(player, kind, fallback);
            }

            @Override
            public void choose(UUID id, String kind, boolean on) {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                if (player != null) {
                    NoticePreferences.set(player, kind, on);
                }
            }

            @Override
            public void tell(UUID id, boolean success, String message) {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                if (player == null || player.hasDisconnected()) {
                    return;
                }
                if (success) {
                    Feedback.success(player, Component.literal(message));
                } else {
                    Feedback.error(player, Component.literal(message));
                }
            }
        };
    }
}

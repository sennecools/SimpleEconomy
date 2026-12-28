package com.simpleeconomy.config;

import com.google.gson.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

public final class ConfigService {

    private static final Logger LOGGER = LoggerFactory.getLogger(ConfigService.class);
    private static final String V1_BACKUP = "config.v1.json.bak";

    private final Path file;
    private final List<Consumer<EconomyConfig>> listeners = new CopyOnWriteArrayList<>();
    private volatile EconomyConfig current;

    private ConfigService(Path file, EconomyConfig initial) {
        this.file = file;
        this.current = initial;
    }

    public static ConfigService load(Path file) throws ConfigException {
        Path target = file.toAbsolutePath();
        try {
            if (Files.notExists(target)) {
                EconomyConfig defaults = EconomyConfig.defaults();
                Files.createDirectories(target.getParent());
                writeAtomically(target, ConfigCodec.write(defaults));
                LOGGER.info("Created default config at {}", target);
                return new ConfigService(target, defaults);
            }
            JsonObject root = StrictJson.parseObject(Files.readString(target));
            EconomyConfig config = root.has("configVersion") ? ConfigCodec.decode(root) : migrate(target, root);
            return new ConfigService(target, config);
        } catch (IOException e) {
            throw new ConfigException("cannot access " + target + ": " + e, e);
        }
    }

    public EconomyConfig current() {
        return current;
    }

    public synchronized ReloadResult reload() {
        EconomyConfig loaded;
        try {
            loaded = ConfigCodec.parse(Files.readString(file));
        } catch (IOException e) {
            return rejected("cannot read " + file + ": " + e);
        } catch (ConfigException e) {
            return rejected(e.getMessage());
        }
        EconomyConfig running = current;
        if (loaded.currency().decimals() != running.currency().decimals()) {
            return rejected("currency.decimals: cannot change from " + running.currency().decimals() + " to "
                    + loaded.currency().decimals() + " while the server is running");
        }
        List<String> restartRequired = changedStorageKeys(running.storage(), loaded.storage());
        EconomyConfig applied = new EconomyConfig(loaded.configVersion(), loaded.currency(), loaded.accounts(),
                loaded.market(), loaded.daily(), loaded.coinflip(), loaded.interest(), running.storage(),
                loaded.trade(), loaded.games());
        current = applied;
        for (Consumer<EconomyConfig> listener : listeners) {
            try {
                listener.accept(applied);
            } catch (RuntimeException e) {
                LOGGER.error("Config reload listener failed", e);
            }
        }
        return new ReloadResult(true, List.of(), restartRequired);
    }

    public void addListener(Consumer<EconomyConfig> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    private static ReloadResult rejected(String error) {
        return new ReloadResult(false, List.of(error), List.of());
    }

    private static List<String> changedStorageKeys(StorageSettings running, StorageSettings loaded) {
        List<String> changed = new ArrayList<>();
        if (running.writerQueueCapacity() != loaded.writerQueueCapacity()) {
            changed.add("storage.writerQueueCapacity");
        }
        if (running.readerQueueCapacity() != loaded.readerQueueCapacity()) {
            changed.add("storage.readerQueueCapacity");
        }
        if (running.busyTimeoutMillis() != loaded.busyTimeoutMillis()) {
            changed.add("storage.busyTimeoutMillis");
        }
        if (running.slowOperationWarnMillis() != loaded.slowOperationWarnMillis()) {
            changed.add("storage.slowOperationWarnMillis");
        }
        if (running.shutdownTimeoutSeconds() != loaded.shutdownTimeoutSeconds()) {
            changed.add("storage.shutdownTimeoutSeconds");
        }
        if (running.backupsToKeep() != loaded.backupsToKeep()) {
            changed.add("storage.backupsToKeep");
        }
        return changed;
    }

    private static EconomyConfig migrate(Path file, JsonObject v1) throws ConfigException, IOException {
        V1ConfigMigration.Result result = V1ConfigMigration.migrate(v1);
        Path backup = file.resolveSibling(V1_BACKUP);
        if (Files.notExists(backup)) {
            Files.copy(file, backup);
        } else if (Files.mismatch(file, backup) != -1) {
            throw new ConfigException(backup + " already exists with different content; move it away to migrate");
        }
        writeAtomically(file, ConfigCodec.write(result.config()));
        result.warnings().forEach(warning -> LOGGER.warn("Config migration: {}", warning));
        LOGGER.info("Migrated v1 config to version {}; original kept at {}", EconomyConfig.CURRENT_VERSION, backup);
        return result.config();
    }

    private static void writeAtomically(Path file, String content) throws IOException {
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = StandardCharsets.UTF_8.encode(content);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}

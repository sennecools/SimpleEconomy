package com.simpleeconomy.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigServiceTest {

    @TempDir
    Path dir;

    private Path file;

    @BeforeEach
    void setUp() {
        file = dir.resolve("simpleeconomy/config.json");
    }

    @Test
    void createsDefaultsWhenMissing() throws Exception {
        ConfigService service = ConfigService.load(file);
        assertEquals(EconomyConfig.defaults(), service.current());
        assertEquals(EconomyConfig.defaults(), ConfigCodec.parse(Files.readString(file)));
        try (Stream<Path> files = Files.list(file.getParent())) {
            assertEquals(List.of(file), files.toList());
        }
    }

    @Test
    void invalidFileFailsLoadAndIsLeftUntouched() throws IOException {
        String broken = Snapshots.with("market.salesTaxBps", "-1");
        Files.createDirectories(file.getParent());
        Files.writeString(file, broken);
        assertThrows(ConfigException.class, () -> ConfigService.load(file));
        assertEquals(broken, Files.readString(file));
    }

    @Test
    void reloadSwapsTheSnapshotAndNotifies() throws Exception {
        ConfigService service = ConfigService.load(file);
        List<EconomyConfig> seen = new ArrayList<>();
        service.addListener(config -> {
            throw new IllegalStateException("broken listener");
        });
        service.addListener(config -> {
            assertSame(config, service.current());
            seen.add(config);
        });
        Files.writeString(file, Snapshots.with("market.salesTaxBps", "250"));

        ReloadResult result = service.reload();

        assertEquals(new ReloadResult(true, List.of(), List.of()), result);
        assertEquals(250, service.current().market().salesTaxBps());
        assertEquals(List.of(service.current()), seen);
    }

    @Test
    void rejectedReloadKeepsThePreviousSnapshot() throws Exception {
        ConfigService service = ConfigService.load(file);
        EconomyConfig before = service.current();
        List<EconomyConfig> seen = new ArrayList<>();
        service.addListener(seen::add);

        for (String content : List.of("{", "{}", Snapshots.with("market.salesTaxBps", "20000"),
                Snapshots.with("unknown", "true"), Snapshots.with("currency.decimals", "3"))) {
            Files.writeString(file, content);
            ReloadResult result = service.reload();
            assertFalse(result.applied(), content);
            assertEquals(1, result.errors().size(), content);
            assertEquals(List.of(), result.restartRequired());
            assertSame(before, service.current());
            assertEquals(content, Files.readString(file));
        }
        Files.delete(file);
        assertFalse(service.reload().applied());
        assertFalse(Files.exists(file));
        assertSame(before, service.current());
        assertTrue(seen.isEmpty());
    }

    @Test
    void storageChangesWaitForRestart() throws Exception {
        ConfigService service = ConfigService.load(file);
        String changed = Snapshots.with("storage.writerQueueCapacity", "2048");
        Files.writeString(file, changed);

        for (int i = 0; i < 2; i++) {
            ReloadResult result = service.reload();
            assertTrue(result.applied());
            assertEquals(List.of("storage.writerQueueCapacity"), result.restartRequired());
            assertEquals(1024, service.current().storage().writerQueueCapacity());
        }
        assertEquals(changed, Files.readString(file));
        assertEquals(2048, ConfigService.load(file).current().storage().writerQueueCapacity());
    }
}

package com.simpleeconomy.config;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TradeSettingsTest {

    private static final String CUSTOM = """
            {"enabled": false, "requestSeconds": 90, "cooldownSeconds": 5, "itemPlaces": 4, "taxBps": 250}
            """;
    private static final TradeSettings CUSTOM_SETTINGS = new TradeSettings(false, 90, 5, 4, 250);

    @TempDir
    Path dir;

    @Test
    void defaultsMatchTheContract() {
        assertEquals(new TradeSettings(true, 60, 30, 9, 0), TradeSettings.defaults());
        assertEquals(TradeSettings.defaults(), EconomyConfig.defaults().trade());
    }

    @Test
    void writesAllFiveKeysWithoutRaisingTheVersion() {
        JsonObject root = Snapshots.defaults();
        assertEquals(2, root.get("configVersion").getAsInt());
        assertEquals(JsonParser.parseString("""
                {"enabled": true, "requestSeconds": 60, "cooldownSeconds": 30, "itemPlaces": 9, "taxBps": 0}
                """), root.get("trade"));
    }

    @Test
    void missingSectionUsesDefaults() throws ConfigException {
        assertEquals(EconomyConfig.defaults(), ConfigCodec.parse(Snapshots.with("trade", null)));
    }

    @Test
    void customSectionRoundTrips() throws ConfigException {
        EconomyConfig config = ConfigCodec.parse(Snapshots.with("trade", CUSTOM));
        assertEquals(CUSTOM_SETTINGS, config.trade());
        assertEquals(config, ConfigCodec.parse(ConfigCodec.write(config)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"enabled", "requestSeconds", "cooldownSeconds", "itemPlaces", "taxBps"})
    void presentSectionNeedsEveryKey(String key) {
        assertRejected("trade." + key, null, "trade." + key + ": is missing");
    }

    @Test
    void unknownKeyFails() {
        assertRejected("trade.extra", "1", "trade.extra: unknown key");
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "true"})
    void sectionMustBeAnObject(String literal) {
        assertRejected("trade", literal, "trade: must be an object");
    }

    @ParameterizedTest
    @CsvSource({"enabled, 1", "enabled, null", "requestSeconds, 60.5", "cooldownSeconds, true",
            "itemPlaces, 3000000000", "taxBps, null"})
    void wrongTypesFail(String key, String literal) {
        assertRejected("trade." + key, literal, "trade." + key + ":");
    }

    @ParameterizedTest
    @CsvSource({"requestSeconds, 10, 600", "cooldownSeconds, 0, 3600", "itemPlaces, 1, 9", "taxBps, 0, 10000"})
    void limitsAreInclusive(String key, int min, int max) throws ConfigException {
        for (int value : new int[] {min, max}) {
            EconomyConfig config = ConfigCodec.parse(Snapshots.with("trade." + key, Integer.toString(value)));
            JsonObject written = JsonParser.parseString(ConfigCodec.write(config)).getAsJsonObject();
            assertEquals(value, written.getAsJsonObject("trade").get(key).getAsInt());
        }
        for (int value : new int[] {min - 1, max + 1}) {
            assertRejected("trade." + key, Integer.toString(value), "trade." + key + ":");
        }
    }

    @Test
    void constructorChecksLimits() {
        assertThrows(IllegalArgumentException.class, () -> new TradeSettings(true, 9, 30, 9, 0));
        assertThrows(IllegalArgumentException.class, () -> new TradeSettings(true, 60, -1, 9, 0));
        assertThrows(IllegalArgumentException.class, () -> new TradeSettings(true, 60, 30, 10, 0));
        assertThrows(IllegalArgumentException.class, () -> new TradeSettings(true, 60, 30, 9, 10_001));
    }

    @Test
    void oldFileLoadsWithoutBeingRewritten() throws Exception {
        Path file = dir.resolve("config.json");
        String old = Snapshots.with("trade", null);
        Files.writeString(file, old);
        assertEquals(TradeSettings.defaults(), ConfigService.load(file).current().trade());
        assertEquals(old, Files.readString(file));
    }

    @Test
    void reloadAppliesKeepsAndResetsTrade() throws Exception {
        Path file = dir.resolve("config.json");
        ConfigService service = ConfigService.load(file);
        List<TradeSettings> seen = new ArrayList<>();
        service.addListener(config -> seen.add(config.trade()));

        Files.writeString(file, Snapshots.with("trade", CUSTOM));
        assertEquals(new ReloadResult(true, List.of(), List.of()), service.reload());
        assertEquals(CUSTOM_SETTINGS, service.current().trade());
        assertTrue(service.reload().applied());
        assertEquals(CUSTOM_SETTINGS, service.current().trade());

        EconomyConfig before = service.current();
        for (String broken : List.of(Snapshots.with("trade.taxBps", null), Snapshots.with("trade.extra", "1"),
                Snapshots.with("trade.itemPlaces", "10"))) {
            Files.writeString(file, broken);
            assertFalse(service.reload().applied(), broken);
            assertSame(before, service.current());
        }

        Files.writeString(file, Snapshots.with("trade", null));
        assertTrue(service.reload().applied());
        assertEquals(TradeSettings.defaults(), service.current().trade());
        assertEquals(List.of(CUSTOM_SETTINGS, CUSTOM_SETTINGS, TradeSettings.defaults()), seen);
    }

    @Test
    void v1MigrationAddsDefaults() throws Exception {
        Path file = dir.resolve("config.json");
        Files.writeString(file, "{}");
        assertEquals(TradeSettings.defaults(), ConfigService.load(file).current().trade());
        assertEquals(TradeSettings.defaults(), ConfigCodec.parse(Files.readString(file)).trade());
    }

    private static void assertRejected(String path, String literal, String expected) {
        String json = Snapshots.with(path, literal);
        ConfigException error = assertThrows(ConfigException.class, () -> ConfigCodec.parse(json));
        assertTrue(error.getMessage().startsWith(expected), error.getMessage());
    }
}

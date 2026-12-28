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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GamesSettingsTest {

    private static final String DEFAULT_JSON = """
            {
              "pigRace": {"enabled": true, "minStake": "10", "maxStake": "100000", "houseFeeBps": 0,
                "joinSeconds": 40, "raceSeconds": 12, "announceEverySeconds": 120},
              "connectFour": {"enabled": true, "minStake": "10", "maxStake": "100000", "houseFeeBps": 0,
                "turnSeconds": 30, "warnSeconds": 10, "disconnectGraceSeconds": 30,
                "requestSeconds": 60, "cooldownSeconds": 30}
            }
            """;
    private static final String CUSTOM_JSON = """
            {
              "pigRace": {"enabled": false, "minStake": "1.5", "maxStake": "20", "houseFeeBps": 100,
                "joinSeconds": 50, "raceSeconds": 13, "announceEverySeconds": 7},
              "connectFour": {"enabled": false, "minStake": "2.5", "maxStake": "30", "houseFeeBps": 200,
                "turnSeconds": 45, "warnSeconds": 9, "disconnectGraceSeconds": 25,
                "requestSeconds": 75, "cooldownSeconds": 15}
            }
            """;
    private static final GamesSettings CUSTOM = new GamesSettings(
            new GamesSettings.PigRace(false, 150, 2_000, 100, 50, 13, 7),
            new GamesSettings.ConnectFour(false, 250, 3_000, 200, 45, 9, 25, 75, 15));

    @TempDir
    Path dir;

    @Test
    void defaultsMatchTheContract() {
        assertEquals(new GamesSettings(new GamesSettings.PigRace(true, 1_000, 10_000_000, 0, 40, 12, 120),
                new GamesSettings.ConnectFour(true, 1_000, 10_000_000, 0, 30, 10, 30, 60, 30)),
                EconomyConfig.defaults().games());
        assertEquals(JsonParser.parseString(DEFAULT_JSON), Snapshots.defaults().get("games"));
    }

    @Test
    void readsEveryKeyIntoItsOwnFieldAndRoundTrips() throws ConfigException {
        EconomyConfig config = ConfigCodec.parse(Snapshots.with("games", CUSTOM_JSON));
        assertEquals(CUSTOM, config.games());
        assertEquals(config, ConfigCodec.parse(ConfigCodec.write(config)));
    }

    @Test
    void missingSectionUsesDefaultsInTheDecimalsOfTheFile() throws ConfigException {
        assertEquals(EconomyConfig.defaults(), ConfigCodec.parse(Snapshots.with("games", null)));

        JsonObject json = Snapshots.defaults();
        json.remove("games");
        json.getAsJsonObject("currency").addProperty("decimals", 3);
        GamesSettings games = ConfigCodec.parse(json.toString()).games();
        assertEquals(10_000, games.pigRace().minStake());
        assertEquals(100_000_000, games.connectFour().maxStake());
    }

    @Test
    void loadingAnOlderFileDoesNotRewriteIt() throws Exception {
        Path file = dir.resolve("config.json");
        String old = Snapshots.with("games", null);
        Files.writeString(file, old);
        assertEquals(EconomyConfig.defaults().games(), ConfigService.load(file).current().games());
        assertEquals(old, Files.readString(file));
    }

    @Test
    void reloadPassesTheNewValuesOn() throws Exception {
        Path file = dir.resolve("config.json");
        ConfigService service = ConfigService.load(file);
        Files.writeString(file, Snapshots.with("games", CUSTOM_JSON));
        assertTrue(service.reload().applied());
        assertEquals(CUSTOM, service.current().games());
    }

    @ParameterizedTest
    @ValueSource(strings = {"pigRace", "connectFour",
            "pigRace.enabled", "pigRace.minStake", "pigRace.maxStake", "pigRace.houseFeeBps", "pigRace.joinSeconds",
            "pigRace.raceSeconds", "pigRace.announceEverySeconds",
            "connectFour.enabled", "connectFour.minStake", "connectFour.maxStake", "connectFour.houseFeeBps",
            "connectFour.turnSeconds", "connectFour.warnSeconds", "connectFour.disconnectGraceSeconds",
            "connectFour.requestSeconds", "connectFour.cooldownSeconds"})
    void everyKeyIsNeededOnceTheSectionIsThere(String key) {
        assertRejected("games." + key, null, "games." + key + ": is missing");
    }

    @ParameterizedTest
    @ValueSource(strings = {"games.extra", "games.pigRace.extra", "games.connectFour.extra"})
    void unknownKeysFail(String path) {
        assertRejected(path, "1", path + ": unknown key");
    }

    @ParameterizedTest
    @CsvSource({
            "pigRace.houseFeeBps, 0, 10000",
            "pigRace.joinSeconds, 10, 300",
            "pigRace.raceSeconds, 10, 15",
            "pigRace.announceEverySeconds, 0, 3600",
            "connectFour.houseFeeBps, 0, 10000",
            "connectFour.turnSeconds, 10, 300",
            "connectFour.warnSeconds, 0, 30",
            "connectFour.disconnectGraceSeconds, 0, 300",
            "connectFour.requestSeconds, 10, 600",
            "connectFour.cooldownSeconds, 0, 3600"})
    void acceptsTheLimitsAndNothingBeyond(String key, int min, int max) throws ConfigException {
        String path = "games." + key;
        ConfigCodec.parse(Snapshots.with(path, Integer.toString(min)));
        ConfigCodec.parse(Snapshots.with(path, Integer.toString(max)));
        assertRejected(path, Integer.toString(min - 1), path + ": must be within");
        assertRejected(path, Integer.toString(max + 1), path + ": must be within");
    }

    @ParameterizedTest
    @ValueSource(strings = {"games.pigRace", "games.connectFour"})
    void rejectsStakesThatCannotWork(String game) {
        assertRejected(game + ".minStake", "\"0\"", game + ".minStake: must be at least 1");
        assertRejected(game + ".minStake", "\"100000.01\"", game + ".minStake: must not exceed " + game + ".maxStake");
        assertRejected(game + ".minStake", "10", game + ".minStake: must be a decimal string");
        assertRejected(game + ".maxStake", "\"-5\"", game + ".maxStake: '-5' is not a non-negative amount");
    }

    @Test
    void theWarningFollowsAShorterTurn() {
        assertThrows(IllegalArgumentException.class,
                () -> new GamesSettings.ConnectFour(true, 1, 1, 0, 10, 11, 0, 10, 0));
        assertEquals(10, new GamesSettings.ConnectFour(true, 1, 1, 0, 10, 10, 0, 10, 0).warnSeconds());
    }

    @Test
    void sectionMustBeAnObject() {
        assertRejected("games", "true", "games: must be an object");
    }

    private static void assertRejected(String path, String literal, String expected) {
        String json = Snapshots.with(path, literal);
        ConfigException error = assertThrows(ConfigException.class, () -> ConfigCodec.parse(json));
        assertTrue(error.getMessage().startsWith(expected), error.getMessage());
    }
}

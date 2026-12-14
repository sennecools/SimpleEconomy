package com.simpleeconomy.config;

import com.simpleeconomy.core.Money;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class V1ConfigMigrationTest {

    private static final String V1 = """
            {"currencyName": "gems", "startingBalance": 12.5, "taxRate": 0.07, "dailyBaseReward": 10,
             "dailyRewardIncrement": 5, "maxStreak": 10, "weeklyInterestRate": 0.1, "maxInterestAmount": 500.0,
             "killRewardPercent": 0.2}
            """;

    @TempDir
    Path dir;

    private Path file;
    private Path backup;

    @BeforeEach
    void setUp() {
        file = dir.resolve("config.json");
        backup = dir.resolve("config.v1.json.bak");
    }

    @Test
    void convertsValuesBacksUpAndRewrites() throws Exception {
        Files.writeString(file, V1);

        EconomyConfig config = ConfigService.load(file).current();

        assertEquals(new Money.Currency("gems", "gems", "", true, 2, true, true), config.currency());
        assertEquals(1_250, config.accounts().startingBalance());
        assertEquals(700, config.market().salesTaxBps());
        assertEquals(List.of(1000L, 1500L, 2000L, 2500L, 3000L, 3500L, 4000L, 4500L, 5000L, 5500L, 5500L, 5500L,
                5500L, 5500L), config.daily().cycleRewards());
        assertEquals(Map.of(), config.daily().milestoneBonuses());
        assertEquals(new InterestSettings(true, 1000, 50_000, 0), config.interest());
        assertEquals(EconomyConfig.defaults().storage(), config.storage());
        assertEquals(V1, Files.readString(backup));
        assertEquals(config, ConfigCodec.parse(Files.readString(file)));
    }

    @Test
    void emptyV1ObjectUsesV1Defaults() throws Exception {
        Files.writeString(file, "{}");
        EconomyConfig config = ConfigService.load(file).current();
        assertEquals(Money.DEFAULT_CURRENCY, config.currency());
        assertEquals(EconomyConfig.defaults().daily().cycleRewards(), config.daily().cycleRewards());
        assertEquals(1000, config.interest().rateBps());
        assertEquals(50_000, config.interest().maxPayout());
    }

    @Test
    void longStreaksAreCutToTheLongestCycle() throws Exception {
        Files.writeString(file, "{\"maxStreak\": 60}");
        assertEquals(30, ConfigService.load(file).current().daily().cycleRewards().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"startingBalance\": 0.001}", "{\"startingBalance\": \"100\"}", "{\"startingBalance\": 1e300}",
            "{\"taxRate\": 0.00001}", "{\"taxRate\": 1.5}", "{\"dailyBaseReward\": 1.5}", "{\"currencyNme\": \"x\"}",
            "{\"currencyName\": \"abcdefghijklmnopqrstuvwxyzabcdefg\"}"})
    void unconvertibleFileFailsWithoutWritingAnything(String v1) throws IOException {
        Files.writeString(file, v1);
        assertThrows(ConfigException.class, () -> ConfigService.load(file));
        assertEquals(v1, Files.readString(file));
        assertFalse(Files.exists(backup));
    }

    @Test
    void neverOverwritesADifferentBackup() throws IOException {
        Files.writeString(file, V1);
        Files.writeString(backup, "older");
        assertThrows(ConfigException.class, () -> ConfigService.load(file));
        assertEquals("older", Files.readString(backup));
        assertEquals(V1, Files.readString(file));
    }
}

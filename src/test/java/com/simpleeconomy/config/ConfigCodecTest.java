package com.simpleeconomy.config;

import com.google.gson.JsonObject;
import com.simpleeconomy.core.Money;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigCodecTest {

    @Test
    void defaultsMatchTheContract() {
        EconomyConfig config = EconomyConfig.defaults();
        assertEquals(2, config.configVersion());
        assertEquals(Money.DEFAULT_CURRENCY, config.currency());
        assertEquals(new AccountSettings(10_000, 100_000_000_000L, 1, 10, 10), config.accounts());
        assertEquals(new MarketSettings(500, 9, 18, 100_000, 50_000, 86_400, 7, 100_000_000, 100_000, 32, true, 5),
                config.market());
        assertEquals(new DailySettings(ZoneId.of("UTC"),
                List.of(10_000L, 15_000L, 20_000L, 25_000L, 30_000L, 35_000L, 40_000L),
                Map.of(7, 50_000L, 14, 150_000L, 28, 500_000L), true, true),
                config.daily());
        assertEquals(new CoinflipSettings(true, 1_000, 10_000_000, 0, 120, 3, 60), config.coinflip());
        assertEquals(new InterestSettings(true, 100, 25_000, 0), config.interest());
        assertEquals(new StorageSettings(1024, 256, 5000, 250, 15, 5), config.storage());
    }

    @Test
    void writesMoneyAsDecimalStringsAndRoundTrips() throws ConfigException {
        JsonObject json = Snapshots.defaults();
        assertEquals("\"0.01\"", json.getAsJsonObject("accounts").get("minPayAmount").toString());
        assertEquals("\"250\"", json.getAsJsonObject("interest").get("maxPayout").toString());
        assertEquals(EconomyConfig.defaults(), ConfigCodec.parse(json.toString()));
    }

    @Test
    void remindOnJoinIsOptionalAndOnByDefault() throws ConfigException {
        assertTrue(ConfigCodec.parse(Snapshots.with("daily.remindOnJoin", null)).daily().remindOnJoin());
        assertFalse(ConfigCodec.parse(Snapshots.with("daily.remindOnJoin", "false")).daily().remindOnJoin());
    }

    @Test
    void parsesMoneyWithTheFilesOwnDecimals() throws ConfigException {
        JsonObject json = Snapshots.defaults();
        json.getAsJsonObject("currency").addProperty("decimals", 3);
        EconomyConfig config = ConfigCodec.parse(json.toString());
        assertEquals(100_000, config.accounts().startingBalance());
        assertEquals(10, config.accounts().minPayAmount());
    }

    @ParameterizedTest(name = "{0} = {1}")
    @MethodSource("invalidSnapshots")
    void rejectsInvalidSnapshot(String path, String literal, String expected) {
        String json = Snapshots.with(path, literal);
        ConfigException error = assertThrows(ConfigException.class, () -> ConfigCodec.parse(json));
        assertTrue(error.getMessage().startsWith(expected), error.getMessage());
    }

    static Stream<Arguments> invalidSnapshots() {
        List<Arguments> cases = new ArrayList<>();
        invalid(cases, "configVersion", "3", "configVersion:");
        invalid(cases, "configVersion", "\"2\"", "configVersion:");
        invalid(cases, "configVersion", null, "configVersion:");
        invalid(cases, "extra", "1", "extra: unknown key");
        invalid(cases, "market.extra", "1", "market.extra: unknown key");
        invalid(cases, "storage", null, "storage: is missing");
        invalid(cases, "market.baseSlots", null, "market.baseSlots: is missing");
        invalid(cases, "accounts", "[]", "accounts:");
        invalid(cases, "currency.decimals", "7", "currency:");
        invalid(cases, "currency.singular", "\"\"", "currency:");
        invalid(cases, "currency.symbol", "\"123456789\"", "currency:");
        invalid(cases, "currency.grouping", "\"true\"", "currency.grouping:");
        invalid(cases, "accounts.startingBalance", "100", "accounts.startingBalance:");
        invalid(cases, "accounts.startingBalance", "\"-1\"", "accounts.startingBalance:");
        invalid(cases, "accounts.startingBalance", "\"0.001\"", "accounts.startingBalance:");
        invalid(cases, "accounts.startingBalance", "\"2000000000\"", "accounts.startingBalance:");
        invalid(cases, "accounts.maxBalance", "\"99999999999999999999\"", "accounts.maxBalance:");
        invalid(cases, "accounts.minPayAmount", "\"0\"", "accounts.minPayAmount:");
        invalid(cases, "accounts.baltopSize", "0", "accounts.baltopSize:");
        invalid(cases, "accounts.historyPageSize", "101", "accounts.historyPageSize:");
        invalid(cases, "market.salesTaxBps", "10001", "market.salesTaxBps:");
        invalid(cases, "market.salesTaxBps", "1.5", "market.salesTaxBps:");
        invalid(cases, "market.baseSlots", "3000000000", "market.baseSlots:");
        invalid(cases, "market.maxListingStock", "1e30", "market.maxListingStock:");
        invalid(cases, "market.featuredDurationSeconds", "0", "market.featuredDurationSeconds:");
        invalid(cases, "daily.zone", "\"Mars/Olympus\"", "daily.zone:");
        invalid(cases, "daily.cycleRewards", "[\"1\"]", "daily.cycleRewards:");
        invalid(cases, "daily.cycleRewards", "[\"1\",\"1\",\"1\",\"1\",\"1\",\"1\",2]", "daily.cycleRewards[6]:");
        invalid(cases, "daily.milestoneBonuses", "{\"0\":\"1\"}", "daily.milestoneBonuses.0:");
        invalid(cases, "daily.milestoneBonuses", "{\"07\":\"1\"}", "daily.milestoneBonuses.07:");
        invalid(cases, "daily.resetOnMissedDay", "null", "daily.resetOnMissedDay:");
        invalid(cases, "daily.remindOnJoin", "1", "daily.remindOnJoin:");
        invalid(cases, "coinflip.minStake", "\"0\"", "coinflip.minStake:");
        invalid(cases, "coinflip.minStake", "\"200000\"", "coinflip.minStake:");
        invalid(cases, "coinflip.houseFeeBps", "-1", "coinflip.houseFeeBps:");
        invalid(cases, "interest.rateBps", "10001", "interest.rateBps:");
        invalid(cases, "storage.writerQueueCapacity", "15", "storage.writerQueueCapacity:");
        invalid(cases, "storage.readerQueueCapacity", "15", "storage.readerQueueCapacity:");
        return cases.stream();
    }

    private static void invalid(List<Arguments> cases, String path, String literal, String expected) {
        cases.add(Arguments.of(path, literal, expected));
    }

    @ParameterizedTest
    @MethodSource("malformedDocuments")
    void rejectsMalformedJson(String json) {
        ConfigException error = assertThrows(ConfigException.class, () -> ConfigCodec.parse(json));
        assertTrue(error.getMessage().startsWith("invalid JSON"), error.getMessage());
    }

    static Stream<String> malformedDocuments() {
        String valid = ConfigCodec.write(EconomyConfig.defaults());
        return Stream.of("", "[]", "{", valid + "{}", valid.replace("\"configVersion\": 2", "configVersion: 2"),
                "// note\n" + valid, valid.replace("\"baseSlots\": 9", "\"baseSlots\": 9, \"baseSlots\": 10"));
    }

    @Test
    void recordsCopyCollections() {
        List<Long> rewards = new ArrayList<>(EconomyConfig.defaults().daily().cycleRewards());
        DailySettings daily = new DailySettings(ZoneId.of("UTC"), rewards, Map.of(), true, true);
        rewards.set(0, 1L);
        assertEquals(10_000L, daily.cycleRewards().get(0));
        assertThrows(UnsupportedOperationException.class, () -> daily.cycleRewards().set(0, 1L));
        assertThrows(UnsupportedOperationException.class, () -> daily.milestoneBonuses().put(1, 1L));
    }
}

package com.simpleeconomy.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.simpleeconomy.core.Money;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

// Reproduces the effective v1 behaviour, including v1's defaults and clamping of negative values.
final class V1ConfigMigration {

    private static final Set<String> KEYS = Set.of("currencyName", "startingBalance", "taxRate", "dailyBaseReward",
            "dailyRewardIncrement", "maxStreak", "weeklyInterestRate", "maxInterestAmount", "killRewardPercent");

    record Result(EconomyConfig config, List<String> warnings) {
    }

    private V1ConfigMigration() {
    }

    static Result migrate(JsonObject v1) throws ConfigException {
        for (String key : v1.keySet()) {
            if (!KEYS.contains(key)) {
                throw new ConfigException(key + ": unknown key in a config without configVersion");
            }
        }
        try {
            return convert(v1);
        } catch (IllegalArgumentException | ArithmeticException e) {
            throw new ConfigException("cannot migrate the v1 config: " + e.getMessage(), e);
        }
    }

    private static Result convert(JsonObject v1) {
        List<String> warnings = new ArrayList<>();
        EconomyConfig defaults = EconomyConfig.defaults();
        Money.Currency currency = currency(v1);
        Money money = new Money(currency);

        AccountSettings accounts = new AccountSettings(
                amount(v1, "startingBalance", 100, money), defaults.accounts().maxBalance(),
                defaults.accounts().minPayAmount(), defaults.accounts().baltopSize(),
                defaults.accounts().historyPageSize());

        MarketSettings base = defaults.market();
        MarketSettings market = new MarketSettings(basisPoints(v1, "taxRate", 0.05), base.baseSlots(),
                base.maxExtraSlots(), base.extraSlotPrice(), base.featuredPrice(), base.featuredDurationSeconds(),
                base.maxFeaturedListings(), base.maxUnitPrice(), base.maxListingStock(), base.maxShopNameLength(),
                base.buyOrdersEnabled(), base.maxOpenBuyOrders());

        int rateBps = basisPoints(v1, "weeklyInterestRate", 0.10);
        InterestSettings interest = new InterestSettings(rateBps > 0, rateBps,
                amount(v1, "maxInterestAmount", 500, money), 0);

        if (number(v1, "killRewardPercent", 0).signum() > 0) {
            warnings.add("killRewardPercent has no v2 equivalent and was dropped");
        }

        return new Result(new EconomyConfig(EconomyConfig.CURRENT_VERSION, currency, accounts, market,
                daily(v1, money, warnings), defaults.coinflip(), interest, defaults.storage(),
                TradeSettings.defaults(), GamesSettings.defaults(money)), warnings);
    }

    private static Money.Currency currency(JsonObject v1) {
        String name = "coins";
        JsonElement element = v1.get("currencyName");
        if (element != null && !element.isJsonNull()) {
            if (!(element instanceof JsonPrimitive primitive) || !primitive.isString()) {
                throw Checks.invalid("currencyName", "must be a string");
            }
            if (!primitive.getAsString().isBlank()) {
                name = primitive.getAsString().strip();
            }
        }
        Money.Currency base = Money.DEFAULT_CURRENCY;
        String singular = name.equals(base.plural()) ? base.singular() : name;
        return new Money.Currency(singular, name, base.symbol(), base.symbolFirst(), base.decimals(),
                base.grouping(), base.hideZeroFraction());
    }

    private static DailySettings daily(JsonObject v1, Money money, List<String> warnings) {
        long first = money.ofWhole(wholeNumber(v1, "dailyBaseReward", 100));
        long increment = money.ofWhole(wholeNumber(v1, "dailyRewardIncrement", 50));
        int maxStreak = Math.max(1, number(v1, "maxStreak", 7).intValueExact());
        int days = maxStreak <= 7 ? 7 : maxStreak <= 14 ? 14 : 30;
        if (maxStreak > days) {
            warnings.add("maxStreak " + maxStreak + " exceeds the longest cycle; daily rewards now repeat every "
                    + days + " days");
        }
        List<Long> rewards = new ArrayList<>(days);
        for (int i = 0; i < days; i++) {
            rewards.add(Money.add(first, Money.multiply(increment, Math.min(i, maxStreak - 1))));
        }
        return new DailySettings(EconomyConfig.defaults().daily().zone(), rewards, Map.of(), true, true);
    }

    private static long amount(JsonObject v1, String key, double fallback, Money money) {
        try {
            return money.fromDecimal(number(v1, key, fallback));
        } catch (ArithmeticException e) {
            throw Checks.invalid(key, "has more than " + money.currency().decimals() + " decimals or is too large");
        }
    }

    private static int basisPoints(JsonObject v1, String key, double fallback) {
        try {
            return number(v1, key, fallback).movePointRight(4).intValueExact();
        } catch (ArithmeticException e) {
            throw Checks.invalid(key, "is not a whole number of basis points");
        }
    }

    private static long wholeNumber(JsonObject v1, String key, int fallback) {
        return number(v1, key, fallback).intValueExact();
    }

    private static BigDecimal number(JsonObject v1, String key, double fallback) {
        double value = fallback;
        JsonElement element = v1.get(key);
        if (element != null) {
            if (!(element instanceof JsonPrimitive primitive) || !primitive.isNumber()) {
                throw Checks.invalid(key, "must be a number");
            }
            value = primitive.getAsDouble();
        }
        if (!Double.isFinite(value)) {
            throw Checks.invalid(key, "is too large");
        }
        return BigDecimal.valueOf(Math.max(0, value));
    }
}

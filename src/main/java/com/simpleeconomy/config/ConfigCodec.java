package com.simpleeconomy.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.simpleeconomy.core.Money;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;

public final class ConfigCodec {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private ConfigCodec() {
    }

    public static EconomyConfig parse(String json) throws ConfigException {
        return decode(StrictJson.parseObject(json));
    }

    static EconomyConfig decode(JsonObject root) throws ConfigException {
        try {
            // Checked first so a newer file reports its version rather than its unknown keys.
            int version = new Node(root, "").integer("configVersion");
            if (version != EconomyConfig.CURRENT_VERSION) {
                throw Checks.invalid("configVersion", "unsupported version " + version);
            }
            Node node = new Node(root, "").only("configVersion", "currency", "accounts", "market", "daily",
                    "coinflip", "interest", "storage", "trade", "games");
            Money.Currency currency = currency(node.object("currency"));
            Money money = new Money(currency);
            return new EconomyConfig(version, currency,
                    accounts(node.object("accounts"), money),
                    market(node.object("market"), money),
                    daily(node.object("daily"), money),
                    coinflip(node.object("coinflip"), money),
                    interest(node.object("interest"), money),
                    storage(node.object("storage")),
                    // Optional so that config files from before /trade keep loading.
                    node.has("trade") ? trade(node.object("trade")) : TradeSettings.defaults(),
                    // Optional so that config files from before the games keep loading.
                    node.has("games") ? GamesCodec.read(node.object("games"), money) : GamesSettings.defaults(money));
        } catch (IllegalArgumentException e) {
            throw new ConfigException(e.getMessage(), e);
        }
    }

    public static String write(EconomyConfig config) {
        Money money = new Money(config.currency());
        JsonObject root = new JsonObject();
        root.addProperty("configVersion", config.configVersion());

        Money.Currency currency = config.currency();
        JsonObject currencyJson = child(root, "currency");
        currencyJson.addProperty("singular", currency.singular());
        currencyJson.addProperty("plural", currency.plural());
        currencyJson.addProperty("symbol", currency.symbol());
        currencyJson.addProperty("symbolFirst", currency.symbolFirst());
        currencyJson.addProperty("decimals", currency.decimals());
        currencyJson.addProperty("grouping", currency.grouping());
        currencyJson.addProperty("hideZeroFraction", currency.hideZeroFraction());

        AccountSettings accounts = config.accounts();
        JsonObject accountsJson = child(root, "accounts");
        accountsJson.addProperty("startingBalance", money.formatPlain(accounts.startingBalance()));
        accountsJson.addProperty("maxBalance", money.formatPlain(accounts.maxBalance()));
        accountsJson.addProperty("minPayAmount", money.formatPlain(accounts.minPayAmount()));
        accountsJson.addProperty("baltopSize", accounts.baltopSize());
        accountsJson.addProperty("historyPageSize", accounts.historyPageSize());

        MarketSettings market = config.market();
        JsonObject marketJson = child(root, "market");
        marketJson.addProperty("salesTaxBps", market.salesTaxBps());
        marketJson.addProperty("baseSlots", market.baseSlots());
        marketJson.addProperty("maxExtraSlots", market.maxExtraSlots());
        marketJson.addProperty("extraSlotPrice", money.formatPlain(market.extraSlotPrice()));
        marketJson.addProperty("featuredPrice", money.formatPlain(market.featuredPrice()));
        marketJson.addProperty("featuredDurationSeconds", market.featuredDurationSeconds());
        marketJson.addProperty("maxFeaturedListings", market.maxFeaturedListings());
        marketJson.addProperty("maxUnitPrice", money.formatPlain(market.maxUnitPrice()));
        marketJson.addProperty("maxListingStock", market.maxListingStock());
        marketJson.addProperty("maxShopNameLength", market.maxShopNameLength());
        marketJson.addProperty("buyOrdersEnabled", market.buyOrdersEnabled());
        marketJson.addProperty("maxOpenBuyOrders", market.maxOpenBuyOrders());

        DailySettings daily = config.daily();
        JsonObject dailyJson = child(root, "daily");
        dailyJson.addProperty("zone", daily.zone().getId());
        JsonArray rewards = new JsonArray();
        daily.cycleRewards().forEach(reward -> rewards.add(money.formatPlain(reward)));
        dailyJson.add("cycleRewards", rewards);
        JsonObject bonuses = child(dailyJson, "milestoneBonuses");
        new TreeMap<>(daily.milestoneBonuses())
                .forEach((day, bonus) -> bonuses.addProperty(Integer.toString(day), money.formatPlain(bonus)));
        dailyJson.addProperty("resetOnMissedDay", daily.resetOnMissedDay());
        dailyJson.addProperty("remindOnJoin", daily.remindOnJoin());

        CoinflipSettings coinflip = config.coinflip();
        JsonObject coinflipJson = child(root, "coinflip");
        coinflipJson.addProperty("enabled", coinflip.enabled());
        coinflipJson.addProperty("minStake", money.formatPlain(coinflip.minStake()));
        coinflipJson.addProperty("maxStake", money.formatPlain(coinflip.maxStake()));
        coinflipJson.addProperty("houseFeeBps", coinflip.houseFeeBps());
        coinflipJson.addProperty("challengeTimeoutSeconds", coinflip.challengeTimeoutSeconds());
        coinflipJson.addProperty("maxOpenChallengesPerPlayer", coinflip.maxOpenChallengesPerPlayer());
        coinflipJson.addProperty("animationTicks", coinflip.animationTicks());

        InterestSettings interest = config.interest();
        JsonObject interestJson = child(root, "interest");
        interestJson.addProperty("enabled", interest.enabled());
        interestJson.addProperty("rateBps", interest.rateBps());
        interestJson.addProperty("maxPayout", money.formatPlain(interest.maxPayout()));
        interestJson.addProperty("minimumBalance", money.formatPlain(interest.minimumBalance()));

        StorageSettings storage = config.storage();
        JsonObject storageJson = child(root, "storage");
        storageJson.addProperty("writerQueueCapacity", storage.writerQueueCapacity());
        storageJson.addProperty("readerQueueCapacity", storage.readerQueueCapacity());
        storageJson.addProperty("busyTimeoutMillis", storage.busyTimeoutMillis());
        storageJson.addProperty("slowOperationWarnMillis", storage.slowOperationWarnMillis());
        storageJson.addProperty("shutdownTimeoutSeconds", storage.shutdownTimeoutSeconds());
        storageJson.addProperty("backupsToKeep", storage.backupsToKeep());

        TradeSettings trade = config.trade();
        JsonObject tradeJson = child(root, "trade");
        tradeJson.addProperty("enabled", trade.enabled());
        tradeJson.addProperty("requestSeconds", trade.requestSeconds());
        tradeJson.addProperty("cooldownSeconds", trade.cooldownSeconds());
        tradeJson.addProperty("itemPlaces", trade.itemPlaces());
        tradeJson.addProperty("taxBps", trade.taxBps());

        root.add("games", GamesCodec.write(config.games(), money));

        return GSON.toJson(root) + "\n";
    }

    private static JsonObject child(JsonObject parent, String name) {
        JsonObject child = new JsonObject();
        parent.add(name, child);
        return child;
    }

    private static Money.Currency currency(Node node) {
        node.only("singular", "plural", "symbol", "symbolFirst", "decimals", "grouping", "hideZeroFraction");
        String singular = node.string("singular");
        String plural = node.string("plural");
        String symbol = node.string("symbol");
        boolean symbolFirst = node.bool("symbolFirst");
        int decimals = node.integer("decimals");
        boolean grouping = node.bool("grouping");
        boolean hideZeroFraction = node.bool("hideZeroFraction");
        try {
            return new Money.Currency(singular, plural, symbol, symbolFirst, decimals, grouping, hideZeroFraction);
        } catch (IllegalArgumentException e) {
            throw Checks.invalid("currency", e.getMessage());
        }
    }

    private static AccountSettings accounts(Node node, Money money) {
        node.only("startingBalance", "maxBalance", "minPayAmount", "baltopSize", "historyPageSize");
        return new AccountSettings(node.money("startingBalance", money), node.money("maxBalance", money),
                node.money("minPayAmount", money), node.integer("baltopSize"), node.integer("historyPageSize"));
    }

    private static MarketSettings market(Node node, Money money) {
        node.only("salesTaxBps", "baseSlots", "maxExtraSlots", "extraSlotPrice", "featuredPrice",
                "featuredDurationSeconds", "maxFeaturedListings", "maxUnitPrice", "maxListingStock",
                "maxShopNameLength", "buyOrdersEnabled", "maxOpenBuyOrders");
        return new MarketSettings(node.integer("salesTaxBps"), node.integer("baseSlots"),
                node.integer("maxExtraSlots"), node.money("extraSlotPrice", money),
                node.money("featuredPrice", money), node.longInteger("featuredDurationSeconds"),
                node.integer("maxFeaturedListings"), node.money("maxUnitPrice", money),
                node.longInteger("maxListingStock"), node.integer("maxShopNameLength"),
                node.bool("buyOrdersEnabled"), node.integer("maxOpenBuyOrders"));
    }

    private static DailySettings daily(Node node, Money money) {
        node.only("zone", "cycleRewards", "milestoneBonuses", "resetOnMissedDay", "remindOnJoin");
        String zoneId = node.string("zone");
        ZoneId zone;
        try {
            zone = ZoneId.of(zoneId);
        } catch (DateTimeException e) {
            throw Checks.invalid("daily.zone", "unknown time zone '" + zoneId + "'");
        }
        List<Long> rewards = new ArrayList<>();
        for (JsonElement element : node.array("cycleRewards")) {
            rewards.add(money("daily.cycleRewards[" + rewards.size() + "]", element, money));
        }
        Node bonusNode = node.object("milestoneBonuses");
        Map<Integer, Long> bonuses = new LinkedHashMap<>();
        for (String key : bonusNode.keys()) {
            bonuses.put(milestoneDay(key), bonusNode.money(key, money));
        }
        // Optional so that 2.0.0 config files without it keep loading.
        boolean remindOnJoin = !node.has("remindOnJoin") || node.bool("remindOnJoin");
        return new DailySettings(zone, rewards, bonuses, node.bool("resetOnMissedDay"), remindOnJoin);
    }

    private static int milestoneDay(String key) {
        if (!key.matches("[1-9]\\d{0,8}")) {
            throw Checks.invalid("daily.milestoneBonuses." + key, "key must be a day number of at least 1");
        }
        return Integer.parseInt(key);
    }

    private static CoinflipSettings coinflip(Node node, Money money) {
        node.only("enabled", "minStake", "maxStake", "houseFeeBps", "challengeTimeoutSeconds",
                "maxOpenChallengesPerPlayer", "animationTicks");
        return new CoinflipSettings(node.bool("enabled"), node.money("minStake", money),
                node.money("maxStake", money), node.integer("houseFeeBps"),
                node.longInteger("challengeTimeoutSeconds"), node.integer("maxOpenChallengesPerPlayer"),
                node.integer("animationTicks"));
    }

    private static InterestSettings interest(Node node, Money money) {
        node.only("enabled", "rateBps", "maxPayout", "minimumBalance");
        return new InterestSettings(node.bool("enabled"), node.integer("rateBps"), node.money("maxPayout", money),
                node.money("minimumBalance", money));
    }

    private static StorageSettings storage(Node node) {
        node.only("writerQueueCapacity", "readerQueueCapacity", "busyTimeoutMillis", "slowOperationWarnMillis",
                "shutdownTimeoutSeconds", "backupsToKeep");
        return new StorageSettings(node.integer("writerQueueCapacity"), node.integer("readerQueueCapacity"),
                node.integer("busyTimeoutMillis"), node.longInteger("slowOperationWarnMillis"),
                node.integer("shutdownTimeoutSeconds"), node.integer("backupsToKeep"));
    }

    private static TradeSettings trade(Node node) {
        node.only("enabled", "requestSeconds", "cooldownSeconds", "itemPlaces", "taxBps");
        return new TradeSettings(node.bool("enabled"), node.integer("requestSeconds"),
                node.integer("cooldownSeconds"), node.integer("itemPlaces"), node.integer("taxBps"));
    }

    private static long money(String path, JsonElement element, Money money) {
        if (!(element instanceof JsonPrimitive primitive) || !primitive.isString()) {
            throw Checks.invalid(path, "must be a decimal string such as \"250\"");
        }
        OptionalLong amount = money.parse(primitive.getAsString());
        if (amount.isEmpty()) {
            throw Checks.invalid(path, "'" + primitive.getAsString() + "' is not a non-negative amount with at most "
                    + money.currency().decimals() + " decimals");
        }
        return amount.getAsLong();
    }

    record Node(JsonObject json, String path) {

        Node only(String... names) {
            Set<String> allowed = Set.of(names);
            for (String key : json.keySet()) {
                if (!allowed.contains(key)) {
                    throw Checks.invalid(at(key), "unknown key");
                }
            }
            return this;
        }

        boolean has(String key) {
            return json.has(key);
        }

        Set<String> keys() {
            return json.keySet();
        }

        Node object(String key) {
            if (require(key) instanceof JsonObject object) {
                return new Node(object, at(key));
            }
            throw Checks.invalid(at(key), "must be an object");
        }

        JsonArray array(String key) {
            if (require(key) instanceof JsonArray array) {
                return array;
            }
            throw Checks.invalid(at(key), "must be an array");
        }

        String string(String key) {
            if (require(key) instanceof JsonPrimitive primitive && primitive.isString()) {
                return primitive.getAsString();
            }
            throw Checks.invalid(at(key), "must be a string");
        }

        boolean bool(String key) {
            if (require(key) instanceof JsonPrimitive primitive && primitive.isBoolean()) {
                return primitive.getAsBoolean();
            }
            throw Checks.invalid(at(key), "must be true or false");
        }

        int integer(String key) {
            long value = longInteger(key);
            if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                throw Checks.invalid(at(key), "is out of range");
            }
            return (int) value;
        }

        long longInteger(String key) {
            if (require(key) instanceof JsonPrimitive primitive && primitive.isNumber()) {
                try {
                    return primitive.getAsBigDecimal().longValueExact();
                } catch (ArithmeticException e) {
                    throw Checks.invalid(at(key), "must be a whole number in range");
                }
            }
            throw Checks.invalid(at(key), "must be a whole number");
        }

        long money(String key, Money money) {
            return ConfigCodec.money(at(key), require(key), money);
        }

        private JsonElement require(String key) {
            JsonElement element = json.get(key);
            if (element == null) {
                throw Checks.invalid(at(key), "is missing");
            }
            return element;
        }

        private String at(String key) {
            return path.isEmpty() ? key : path + "." + key;
        }
    }
}

package com.simpleeconomy.config;

import com.simpleeconomy.core.Money;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;

public record EconomyConfig(int configVersion, Money.Currency currency, AccountSettings accounts, MarketSettings market,
        DailySettings daily, CoinflipSettings coinflip, InterestSettings interest, StorageSettings storage,
        TradeSettings trade, GamesSettings games) {

    public static final int CURRENT_VERSION = 2;

    public EconomyConfig {
        if (configVersion != CURRENT_VERSION) {
            throw Checks.invalid("configVersion", "must be " + CURRENT_VERSION);
        }
        Checks.required("currency", currency);
        Checks.required("accounts", accounts);
        Checks.required("market", market);
        Checks.required("daily", daily);
        Checks.required("coinflip", coinflip);
        Checks.required("interest", interest);
        Checks.required("storage", storage);
        Checks.required("trade", trade);
        Checks.required("games", games);
    }

    public static EconomyConfig defaults() {
        Money money = new Money(Money.DEFAULT_CURRENCY);
        return new EconomyConfig(CURRENT_VERSION, money.currency(),
                new AccountSettings(money.ofWhole(100), money.ofWhole(1_000_000_000), 1, 10, 10),
                new MarketSettings(500, 9, 18, money.ofWhole(1_000), money.ofWhole(500), 86_400, 7,
                        money.ofWhole(1_000_000), 100_000, 32, true, 5),
                new DailySettings(ZoneId.of("UTC"),
                        List.of(money.ofWhole(100), money.ofWhole(150), money.ofWhole(200), money.ofWhole(250),
                                money.ofWhole(300), money.ofWhole(350), money.ofWhole(400)),
                        Map.of(7, money.ofWhole(500), 14, money.ofWhole(1_500), 28, money.ofWhole(5_000)),
                        true, true),
                new CoinflipSettings(true, money.ofWhole(10), money.ofWhole(100_000), 0, 120, 3, 60),
                new InterestSettings(true, 100, money.ofWhole(250), 0),
                new StorageSettings(1024, 256, 5_000, 250, 15, 5),
                TradeSettings.defaults(), GamesSettings.defaults(money));
    }
}

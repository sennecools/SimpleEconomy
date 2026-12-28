package com.simpleeconomy.trade;

import java.util.Objects;
import java.util.UUID;

/** The exact trade both players confirm; nothing in it changes any more. */
public record TradeTerms(TradeOffer firstOffer, TradeOffer secondOffer, TradeMoney money) {

    public TradeTerms {
        Objects.requireNonNull(firstOffer, "firstOffer");
        Objects.requireNonNull(secondOffer, "secondOffer");
        Objects.requireNonNull(money, "money");
        if (money.firstCoins() != firstOffer.coins() || money.secondCoins() != secondOffer.coins()) {
            throw new IllegalArgumentException("the coins differ from the offers");
        }
    }

    public static TradeTerms freeze(UUID first, TradeOffer firstOffer, UUID second, TradeOffer secondOffer, int taxBps) {
        return new TradeTerms(firstOffer, secondOffer,
                TradeMoney.of(first, second, firstOffer.coins(), secondOffer.coins(), taxBps));
    }

    public TradeOffer gives(UUID player) {
        return isFirst(player) ? firstOffer : secondOffer;
    }

    /** The other side's offer, with its coins before tax. */
    public TradeOffer gets(UUID player) {
        return isFirst(player) ? secondOffer : firstOffer;
    }

    public long coinsReceived(UUID player) {
        return isFirst(player) ? money.firstReceives() : money.secondReceives();
    }

    public long taxOnReceived(UUID player) {
        return isFirst(player) ? money.secondTax() : money.firstTax();
    }

    private boolean isFirst(UUID player) {
        if (player.equals(money.first())) {
            return true;
        }
        if (player.equals(money.second())) {
            return false;
        }
        throw new IllegalArgumentException("not in this trade: " + player);
    }
}

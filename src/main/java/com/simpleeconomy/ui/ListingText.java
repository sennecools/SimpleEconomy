package com.simpleeconomy.ui;

import com.simpleeconomy.core.Money;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.LongFunction;

/** The words for the terms of one listing. Stock counts items; a price of 0 means not chosen yet. */
record ListingText(LongFunction<String> money, long price, long bundleSize, OptionalLong stock, long maxItems) {
    static final String ONE_OFF_LINE = "Sold one at a time";
    private static final String UNAVAILABLE = "Unavailable: ";

    ListingText {
        Objects.requireNonNull(money, "money");
        Objects.requireNonNull(stock, "stock");
        Money.requireNonNegative(price);
        if (bundleSize < 1) {
            throw new IllegalArgumentException("bundleSize must be at least 1: " + bundleSize);
        }
    }

    /** The item's own lines, shortened if needed so that every fact of the server fits after them. */
    static <T> List<T> lore(List<T> own, List<T> facts, int maxLines) {
        List<T> lines = new ArrayList<>(own.subList(0, Math.min(own.size(), maxLines - facts.size())));
        lines.addAll(facts);
        return List.copyOf(lines);
    }

    static String itemCount(long items) {
        return count(BigInteger.valueOf(items), "item");
    }

    static String variantsLine(int variants) {
        return "Variants: " + variants;
    }

    OptionalLong purchasesLeft() {
        return stock.isPresent() ? OptionalLong.of(stock.getAsLong() / bundleSize) : OptionalLong.empty();
    }

    boolean soldOut() {
        return stock.isPresent() && stock.getAsLong() < bundleSize;
    }

    int iconCount(int maxStackSize) {
        return bundleSize <= maxStackSize ? (int) bundleSize : 1;
    }

    String priceLine() {
        return "Price: " + (single() ? terms() : terms() + ", " + perItem());
    }

    String perPurchaseLine() {
        return "Per purchase: " + itemCount(bundleSize);
    }

    String stockLine() {
        return "Stock: " + (stock.isPresent() ? Long.toString(stock.getAsLong()) : "Unlimited");
    }

    Optional<String> restLine() {
        return soldOut() && stock.getAsLong() > 0
                ? Optional.of("Sold out: " + stock.getAsLong() + " left, a purchase needs " + bundleSize)
                : Optional.empty();
    }

    String buybackLine(long buybackUnitPrice) {
        return "Buys at: " + money.apply(buybackUnitPrice) + (single() ? "" : " per item");
    }

    long[] amounts() {
        return single() ? new long[] {1, 16, 64} : new long[] {1, 2, 4};
    }

    String buyLabel(long purchases) {
        return "Buy " + items(purchases);
    }

    String totalLine(long purchases) {
        try {
            return "Total: " + money.apply(Money.multiply(price, purchases));
        } catch (ArithmeticException e) {
            return "Total: too large";
        }
    }

    Optional<String> unavailableLine(long purchases, long balance) {
        if (stock.isPresent() && purchases > stock.getAsLong() / bundleSize) {
            return Optional.of(UNAVAILABLE + (stock.getAsLong() == 0 ? "none" : "only " + stock.getAsLong()) + " in stock");
        }
        if (purchases > maxItems / bundleSize) {
            return Optional.of(UNAVAILABLE + "at most " + itemCount(maxItems) + " at once");
        }
        try {
            long missing = Money.subtract(Money.multiply(price, purchases), balance);
            return missing > 0 ? Optional.of(UNAVAILABLE + "you need " + money.apply(missing) + " more") : Optional.empty();
        } catch (ArithmeticException e) {
            return Optional.of(UNAVAILABLE + "the total is too large");
        }
    }

    long maxPurchases(long balance) {
        long inStock = Math.min(stock.orElse(maxItems), maxItems) / bundleSize;
        return Math.min(inStock, Math.max(0, balance) / price);
    }

    String amountPrompt() {
        return single() ? "Buy how many?" : "How many times " + itemCount(bundleSize) + "?";
    }

    String buyingLine(long purchases) {
        return "Buying: " + items(purchases) + (single() ? "" : " (" + purchaseCount(purchases) + ")");
    }

    String bundleLabel() {
        return "Items per purchase: " + bundleSize;
    }

    String bundlePrompt() {
        return price > 0 ? "Items for " + money.apply(price) : "Items per purchase";
    }

    String nowLine() {
        return "Now: " + terms();
    }

    String priceLabel() {
        return "Price per purchase: " + (price > 0 ? money.apply(price) : "not set");
    }

    String pricePrompt() {
        return "Price for " + itemCount(bundleSize);
    }

    String stockLabel() {
        return "Put in stock: " + (stock.isPresent() ? itemCount(stock.getAsLong()) : "Unlimited");
    }

    String offerSentence() {
        return "Buyers pay " + money.apply(price) + " and get " + itemCount(bundleSize) + ".";
    }

    String stockSentence() {
        if (stock.isEmpty()) {
            return "The stock is unlimited.";
        }
        long items = stock.getAsLong();
        if (soldOut()) {
            return "You put in " + itemCount(items) + ", a purchase needs " + bundleSize + ".";
        }
        long rest = items % bundleSize;
        return "You put in " + itemCount(items) + " = " + purchaseCount(items / bundleSize)
                + (rest > 0 ? ", " + itemCount(rest) + " left over." : ".");
    }

    private boolean single() {
        return bundleSize == 1;
    }

    private String items(long purchases) {
        return count(BigInteger.valueOf(bundleSize).multiply(BigInteger.valueOf(purchases)), "item");
    }

    private static String purchaseCount(long purchases) {
        return count(BigInteger.valueOf(purchases), "purchase");
    }

    private String terms() {
        return money.apply(price) + (single() ? " each" : " for " + itemCount(bundleSize));
    }

    private String perItem() {
        long whole = price / bundleSize;
        long rest = price % bundleSize;
        if (rest == 0) {
            return money.apply(whole) + " each";
        }
        long nearest = rest >= bundleSize - rest ? whole + 1 : whole;
        return nearest == 0 ? "under " + money.apply(1) + " each" : "about " + money.apply(nearest) + " each";
    }

    private static String count(BigInteger amount, String noun) {
        return amount + " " + noun + (amount.equals(BigInteger.ONE) ? "" : "s");
    }
}

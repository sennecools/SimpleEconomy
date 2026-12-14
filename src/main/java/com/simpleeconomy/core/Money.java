package com.simpleeconomy.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Exact money in long minor units with checked arithmetic; never uses floating point. */
public final class Money {

    public static final int MAX_DECIMALS = 6;
    public static final long BASIS_POINTS_PER_UNIT = 10_000L;
    public static final Currency DEFAULT_CURRENCY = new Currency("coin", "coins", "", true, 2, true, true);

    private static final int MAX_PARSE_LENGTH = 40;
    private static final Pattern AMOUNT = Pattern.compile("(\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.(\\d+))?");

    public record Currency(
            String singular,
            String plural,
            String symbol,
            boolean symbolFirst,
            int decimals,
            boolean grouping,
            boolean hideZeroFraction) {

        public Currency {
            requireLabel("singular", singular, 1, 32);
            requireLabel("plural", plural, 1, 32);
            requireLabel("symbol", symbol, 0, 8);
            if (decimals < 0 || decimals > MAX_DECIMALS) {
                throw new IllegalArgumentException("decimals must be within 0.." + MAX_DECIMALS + ": " + decimals);
            }
        }

        private static void requireLabel(String field, String value, int minLength, int maxLength) {
            Objects.requireNonNull(value, field);
            if (value.length() < minLength || value.length() > maxLength) {
                throw new IllegalArgumentException(field + " length must be within " + minLength + ".." + maxLength);
            }
            if (!value.strip().equals(value)) {
                throw new IllegalArgumentException(field + " must not have leading or trailing whitespace");
            }
            if (value.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException(field + " must not contain control characters");
            }
        }
    }

    private final Currency currency;
    private final long scale;

    public Money(Currency currency) {
        this.currency = Objects.requireNonNull(currency, "currency");
        this.scale = BigDecimal.ONE.scaleByPowerOfTen(currency.decimals()).longValueExact();
    }

    public Currency currency() {
        return currency;
    }

    /** Minor units per whole unit, 10^decimals. */
    public long scale() {
        return scale;
    }

    public long ofWhole(long units) {
        return Math.multiplyExact(units, scale);
    }

    public String format(long amount) {
        String number = number(amount, currency.grouping());
        boolean negative = amount < 0;
        String magnitude = negative ? number.substring(1) : number;
        String sign = negative ? "-" : "";
        if (!currency.symbol().isEmpty()) {
            return currency.symbolFirst()
                    ? sign + currency.symbol() + magnitude
                    : sign + magnitude + " " + currency.symbol();
        }
        return sign + magnitude + " " + (amount == scale ? currency.singular() : currency.plural());
    }

    /** Number only, no grouping or currency, accepted back by parse() when non-negative. */
    public String formatPlain(long amount) {
        return number(amount, false);
    }

    /** Parses a non-negative amount such as "1,234.5"; empty on syntax error, excess decimals or overflow. */
    public OptionalLong parse(String text) {
        if (text == null) {
            return OptionalLong.empty();
        }
        String trimmed = text.strip();
        if (trimmed.isEmpty() || trimmed.length() > MAX_PARSE_LENGTH) {
            return OptionalLong.empty();
        }
        Matcher matcher = AMOUNT.matcher(trimmed);
        if (!matcher.matches()) {
            return OptionalLong.empty();
        }
        String whole = matcher.group(1).replace(",", "");
        String fraction = matcher.group(2);
        if (fraction != null && fraction.length() > currency.decimals()) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(fromDecimal(new BigDecimal(fraction == null ? whole : whole + "." + fraction)));
        } catch (ArithmeticException overflow) {
            return OptionalLong.empty();
        }
    }

    public BigDecimal toDecimal(long amount) {
        return BigDecimal.valueOf(amount, currency.decimals());
    }

    /** Exact conversion; throws ArithmeticException on excess precision or overflow. */
    public long fromDecimal(BigDecimal value) {
        return value.scaleByPowerOfTen(currency.decimals()).longValueExact();
    }

    /** Rounds to minor units with {@code mode}; throws ArithmeticException on overflow. */
    public long fromDecimal(BigDecimal value, RoundingMode mode) {
        return value.setScale(currency.decimals(), mode).scaleByPowerOfTen(currency.decimals()).longValueExact();
    }

    public static long add(long a, long b) {
        return Math.addExact(a, b);
    }

    public static long subtract(long a, long b) {
        return Math.subtractExact(a, b);
    }

    public static long multiply(long amount, long factor) {
        return Math.multiplyExact(amount, factor);
    }

    /** amount * basisPoints / 10_000 rounded with {@code mode}; throws ArithmeticException on overflow. */
    public static long basisPoints(long amount, long basisPoints, RoundingMode mode) {
        Objects.requireNonNull(mode, "mode");
        if (basisPoints < 0) {
            throw new IllegalArgumentException("basisPoints must not be negative: " + basisPoints);
        }
        return BigDecimal.valueOf(amount)
                .multiply(BigDecimal.valueOf(basisPoints))
                .divide(BigDecimal.valueOf(BASIS_POINTS_PER_UNIT), 0, mode)
                .longValueExact();
    }

    public static long requirePositive(long amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive: " + amount);
        }
        return amount;
    }

    public static long requireNonNegative(long amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("amount must not be negative: " + amount);
        }
        return amount;
    }

    private String number(long amount, boolean grouping) {
        String digits = Long.toUnsignedString(amount < 0 ? -amount : amount);
        int decimals = currency.decimals();
        if (digits.length() <= decimals) {
            digits = "0".repeat(decimals - digits.length() + 1) + digits;
        }
        String whole = digits.substring(0, digits.length() - decimals);
        String fraction = digits.substring(digits.length() - decimals);
        StringBuilder out = new StringBuilder(digits.length() + 8);
        if (amount < 0) {
            out.append('-');
        }
        out.append(grouping ? group(whole) : whole);
        if (decimals > 0 && !(currency.hideZeroFraction() && fraction.chars().allMatch(c -> c == '0'))) {
            out.append('.').append(fraction);
        }
        return out.toString();
    }

    private static String group(String whole) {
        StringBuilder out = new StringBuilder(whole.length() + whole.length() / 3);
        int lead = whole.length() % 3 == 0 ? 3 : whole.length() % 3;
        out.append(whole, 0, lead);
        for (int i = lead; i < whole.length(); i += 3) {
            out.append(',').append(whole, i, i + 3);
        }
        return out.toString();
    }
}

package com.simpleeconomy.migration;

import com.simpleeconomy.core.Money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;

/** v1 {@code double} → minor units: {@code BigDecimal.valueOf} exact, else HALF_EVEN with a discrepancy line. */
final class LegacyAmounts {

    private final Money money;
    private final List<String> discrepancies;

    LegacyAmounts(Money money, List<String> discrepancies) {
        this.money = Objects.requireNonNull(money, "money");
        this.discrepancies = Objects.requireNonNull(discrepancies, "discrepancies");
    }

    OptionalLong convert(double value, String what) {
        return convert(value, 1, what);
    }

    /** Converts {@code value / divisor}; empty (with a discrepancy) for NaN, infinity or overflow. */
    OptionalLong convert(double value, long divisor, String what) {
        if (divisor < 1) {
            throw new IllegalArgumentException("divisor must be positive: " + divisor);
        }
        if (!Double.isFinite(value)) {
            discrepancies.add(what + ": value " + value + " is not a finite number; skipped");
            return OptionalLong.empty();
        }
        BigDecimal decimal = BigDecimal.valueOf(value);
        BigDecimal quotient;
        if (divisor == 1) {
            quotient = decimal;
        } else {
            try {
                quotient = decimal.divide(BigDecimal.valueOf(divisor));
            } catch (ArithmeticException nonTerminating) {
                quotient = decimal.divide(BigDecimal.valueOf(divisor), money.currency().decimals(), RoundingMode.HALF_EVEN);
                return rounded(quotient, describe(decimal, divisor), what);
            }
        }
        try {
            return OptionalLong.of(money.fromDecimal(quotient));
        } catch (ArithmeticException inexact) {
            return rounded(quotient, describe(decimal, divisor), what);
        }
    }

    private OptionalLong rounded(BigDecimal quotient, String source, String what) {
        try {
            long minor = money.fromDecimal(quotient, RoundingMode.HALF_EVEN);
            discrepancies.add(what + ": " + source + " is not exact in " + money.currency().decimals()
                    + " decimals; rounded HALF_EVEN to " + money.formatPlain(minor));
            return OptionalLong.of(minor);
        } catch (ArithmeticException overflow) {
            discrepancies.add(what + ": " + source + " does not fit in minor units; skipped");
            return OptionalLong.empty();
        }
    }

    private static String describe(BigDecimal value, long divisor) {
        return divisor == 1 ? value.toPlainString() : value.toPlainString() + " / " + divisor;
    }
}

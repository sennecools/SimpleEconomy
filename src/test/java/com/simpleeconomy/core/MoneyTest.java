package com.simpleeconomy.core;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MoneyTest {

    private final Money coins = new Money(Money.DEFAULT_CURRENCY);

    @Test
    void formatsDefaultCurrency() {
        assertEquals("1 coin", coins.format(100));
        assertEquals("0 coins", coins.format(0));
        assertEquals("0.05 coins", coins.format(5));
        assertEquals("1.50 coins", coins.format(150));
        assertEquals("1,234,567.89 coins", coins.format(123_456_789));
        assertEquals("-12.30 coins", coins.format(-1_230));
        assertEquals("-92,233,720,368,547,758.08 coins", coins.format(Long.MIN_VALUE));
        assertEquals("92,233,720,368,547,758.07 coins", coins.format(Long.MAX_VALUE));
    }

    @Test
    void formatsSymbolsAndOptions() {
        Money dollars = new Money(new Money.Currency("dollar", "dollars", "$", true, 2, true, false));
        assertEquals("$1,000.00", dollars.format(100_000));
        assertEquals("-$0.01", dollars.format(-1));
        Money gems = new Money(new Money.Currency("gem", "gems", "G", false, 0, false, true));
        assertEquals("12345 G", gems.format(12_345));
        assertEquals("1 gem", new Money(new Money.Currency("gem", "gems", "", false, 0, true, true)).format(1));
        assertEquals("1234.5", new Money(new Money.Currency("c", "c", "", true, 1, true, true)).formatPlain(12_345));
    }

    @Test
    void parsesExactly() {
        assertEquals(OptionalLong.of(150), coins.parse("1.5"));
        assertEquals(OptionalLong.of(150), coins.parse(" 1.50 "));
        assertEquals(OptionalLong.of(100_000_000), coins.parse("1,000,000"));
        assertEquals(OptionalLong.of(0), coins.parse("0"));
        assertEquals(OptionalLong.of(Long.MAX_VALUE), coins.parse("92233720368547758.07"));
        assertEquals(OptionalLong.of(123_456), coins.parse(coins.formatPlain(123_456)));
    }

    @Test
    void rejectsInvalidInput() {
        for (String bad : new String[]{null, "", " ", "-1", "+1", "1.234", "1e3", "1,23", "12,3456", ".5", "5.", "NaN",
                "92233720368547758.08", "1 000", "0x10", "1" + "0".repeat(40)}) {
            assertEquals(OptionalLong.empty(), coins.parse(bad), String.valueOf(bad));
        }
        Money whole = new Money(new Money.Currency("gem", "gems", "", false, 0, true, true));
        assertEquals(OptionalLong.empty(), whole.parse("1.0"));
    }

    @Test
    void convertsDecimalsExactly() {
        assertEquals(new BigDecimal("12.34"), coins.toDecimal(1_234));
        assertEquals(1_234, coins.fromDecimal(new BigDecimal("12.34")));
        assertEquals(1_200, coins.fromDecimal(new BigDecimal("12")));
        assertThrows(ArithmeticException.class, () -> coins.fromDecimal(new BigDecimal("12.345")));
        assertEquals(1_235, coins.fromDecimal(new BigDecimal("12.345"), RoundingMode.HALF_UP));
        assertEquals(1_234, coins.fromDecimal(new BigDecimal("12.345"), RoundingMode.HALF_EVEN));
        assertEquals(1_234, coins.fromDecimal(new BigDecimal("12.345"), RoundingMode.DOWN));
        assertThrows(ArithmeticException.class, () -> coins.fromDecimal(new BigDecimal("1e30")));
        assertEquals(500, coins.ofWhole(5));
        assertThrows(ArithmeticException.class, () -> coins.ofWhole(Long.MAX_VALUE / 10));
    }

    @Test
    void checkedArithmetic() {
        assertEquals(5, Money.add(2, 3));
        assertEquals(-1, Money.subtract(2, 3));
        assertEquals(6, Money.multiply(2, 3));
        assertThrows(ArithmeticException.class, () -> Money.add(Long.MAX_VALUE, 1));
        assertThrows(ArithmeticException.class, () -> Money.subtract(Long.MIN_VALUE, 1));
        assertThrows(ArithmeticException.class, () -> Money.multiply(Long.MAX_VALUE, 2));
        assertEquals(5, Money.requirePositive(5));
        assertThrows(IllegalArgumentException.class, () -> Money.requirePositive(0));
        assertEquals(0, Money.requireNonNegative(0));
        assertThrows(IllegalArgumentException.class, () -> Money.requireNonNegative(-1));
    }

    @Test
    void basisPointsRoundExactly() {
        assertEquals(1, Money.basisPoints(199, 100, RoundingMode.FLOOR));
        assertEquals(2, Money.basisPoints(199, 100, RoundingMode.CEILING));
        assertEquals(25_000, Money.basisPoints(2_500_000, 100, RoundingMode.FLOOR));
        assertEquals(Long.MAX_VALUE, Money.basisPoints(Long.MAX_VALUE, 10_000, RoundingMode.UNNECESSARY));
        assertEquals(Long.MAX_VALUE / 2, Money.basisPoints(Long.MAX_VALUE, 5_000, RoundingMode.FLOOR));
        assertThrows(ArithmeticException.class, () -> Money.basisPoints(Long.MAX_VALUE, 10_001, RoundingMode.FLOOR));
        assertThrows(IllegalArgumentException.class, () -> Money.basisPoints(1, -1, RoundingMode.FLOOR));
    }

    @Test
    void validatesCurrency() {
        assertThrows(IllegalArgumentException.class, () -> new Money.Currency("", "coins", "", true, 2, true, true));
        assertThrows(IllegalArgumentException.class, () -> new Money.Currency(" coin", "coins", "", true, 2, true, true));
        assertThrows(IllegalArgumentException.class, () -> new Money.Currency("coin", "coins", "$$$$$$$$$", true, 2, true, true));
        assertThrows(IllegalArgumentException.class, () -> new Money.Currency("coin", "coins", "", true, 7, true, true));
        assertThrows(IllegalArgumentException.class, () -> new Money.Currency("coin", "coins", "", true, -1, true, true));
        assertThrows(IllegalArgumentException.class, () -> new Money.Currency("co\nin", "coins", "", true, 2, true, true));
        assertThrows(NullPointerException.class, () -> new Money.Currency("coin", null, "", true, 2, true, true));
        assertEquals(1_000_000, new Money(new Money.Currency("c", "c", "", true, 6, true, true)).scale());
    }
}

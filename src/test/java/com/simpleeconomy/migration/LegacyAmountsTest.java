package com.simpleeconomy.migration;

import com.simpleeconomy.core.Money;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyAmountsTest {

    private final List<String> discrepancies = new ArrayList<>();
    private final LegacyAmounts amounts = new LegacyAmounts(new Money(Money.DEFAULT_CURRENCY), discrepancies);

    @Test
    void exactValuesConvertWithoutDiscrepancy() {
        assertEquals(OptionalLong.of(12_345), amounts.convert(123.45, "a"));
        assertEquals(OptionalLong.of(0), amounts.convert(0.0, "b"));
        assertEquals(OptionalLong.of(-999), amounts.convert(-9.99, "c"));
        assertEquals(OptionalLong.of(250), amounts.convert(10.0, 4, "d"));
        assertTrue(discrepancies.isEmpty(), discrepancies.toString());
    }

    @Test
    void floatingPointNoiseRoundsHalfEvenAndIsReported() {
        assertEquals(OptionalLong.of(30), amounts.convert(0.1 + 0.2, "noise"));
        assertEquals(OptionalLong.of(100), amounts.convert(1.005, "tie"));
        assertEquals(OptionalLong.of(102), amounts.convert(1.015, "tie up"));
        assertEquals(3, discrepancies.size());
        assertTrue(discrepancies.getFirst().startsWith("noise: 0.30000000000000004 is not exact"), discrepancies.getFirst());
    }

    @Test
    void nonTerminatingDivisionRoundsOnce() {
        assertEquals(OptionalLong.of(333), amounts.convert(10.0, 3, "third"));
        assertEquals(OptionalLong.of(67), amounts.convert(2.0, 3, "two thirds"));
        assertEquals(2, discrepancies.size());
        assertTrue(discrepancies.getFirst().contains("10.0 / 3"), discrepancies.getFirst());
    }

    @Test
    void invalidValuesAreSkipped() {
        assertTrue(amounts.convert(Double.NaN, "nan").isEmpty());
        assertTrue(amounts.convert(Double.POSITIVE_INFINITY, "inf").isEmpty());
        assertTrue(amounts.convert(1e30, "huge").isEmpty());
        assertEquals(3, discrepancies.size());
        assertTrue(discrepancies.get(2).contains("does not fit"), discrepancies.get(2));
    }
}

package com.simpleeconomy.games;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PotSplitTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("specTable")
    void followsTheSpecTable(String name, List<Long> winners, long losing, int feeBps, long fee, List<Long> payouts) {
        assertEquals(new PotSplit(fee, payouts), PotSplit.of(winners, losing, feeBps));
    }

    static Stream<Arguments> specTable() {
        return Stream.of(
                Arguments.of("sketch", List.of(100L, 50L), 450L, 0, 0L, List.of(400L, 200L)),
                Arguments.of("fee 5%", List.of(100L, 50L), 450L, 500, 30L, List.of(380L, 190L)),
                Arguments.of("largest remainder", List.of(2L, 1L), 5L, 0, 0L, List.of(5L, 3L)),
                Arguments.of("equal remainders", List.of(1L, 1L, 1L), 7L, 0, 0L, List.of(4L, 3L, 3L)),
                Arguments.of("fee cap", List.of(1000L), 10L, 1000, 10L, List.of(1000L)));
    }

    @Test
    void randomPotsAddUpAndStayFair() {
        SplittableRandom random = new SplittableRandom(20261228);
        for (int pot = 0; pot < 100_000; pot++) {
            long limit = 1L << random.nextInt(1, 56);
            List<Long> winners = new ArrayList<>(random.longs(random.nextInt(1, 9), 1, limit + 1).boxed().toList());
            long losing = random.nextLong(limit + 1);
            int feeBps = random.nextInt(10_001);
            PotSplit split = assertSound(winners, losing, feeBps);

            List<Integer> order = new ArrayList<>(IntStream.range(0, winners.size()).boxed().toList());
            Collections.shuffle(order, new Random(pot));
            PotSplit shuffled = assertSound(order.stream().map(winners::get).toList(), losing, feeBps);
            assertEquals(split.fee(), shuffled.fee());
            List<BigInteger> remainders = remainders(winners, losing, split.fee());
            for (int i = 0; i < order.size(); i++) {
                int winner = order.get(i);
                boolean tied = Collections.frequency(remainders, remainders.get(winner)) > 1;
                assertTrue(tied || split.payouts().get(winner).equals(shuffled.payouts().get(i)),
                        "order changed a payout without a tie");
            }
        }
    }

    @Test
    void equalStakesGetTheSpareUnitsInEntryOrder() {
        assertEquals(List.of(3L, 5L, 2L), PotSplit.of(List.of(1L, 2L, 1L), 6L, 0).payouts());
    }

    @Test
    void oneWinnerTakesThePotMinusTheFee() {
        assertEquals(new PotSplit(0, List.of(600L)), PotSplit.of(List.of(150L), 450L, 0));
        assertEquals(new PotSplit(450, List.of(150L)), PotSplit.of(List.of(150L), 450L, 10_000));
    }

    @Test
    void aHundredWinnersShareEverything() {
        List<Long> winners = Stream.iterate(1L, stake -> stake + 1).limit(100).toList();
        assertSound(winners, 777, 0);
        assertSound(winners, 777, 10_000);
        assertEquals(winners, PotSplit.of(winners, 777, 10_000).payouts());
    }

    @Test
    void amountsNearTheLongLimitStayExact() {
        long half = Long.MAX_VALUE / 2;
        assertEquals(new PotSplit(0, List.of(Long.MAX_VALUE)), PotSplit.of(List.of(half), half + 1, 0));
        for (int feeBps : new int[]{0, 1, 500, 9_999, 10_000}) {
            assertSound(List.of(half, 1L, half / 3), half / 2, feeBps);
        }
        assertThrows(ArithmeticException.class, () -> PotSplit.of(List.of(Long.MAX_VALUE), 1, 0));
        assertThrows(ArithmeticException.class, () -> PotSplit.of(List.of(Long.MAX_VALUE, 1L), 0, 0));
    }

    @Test
    void refusesWhatIsNotAPot() {
        assertThrows(IllegalArgumentException.class, () -> PotSplit.of(List.of(), 10, 0));
        assertThrows(IllegalArgumentException.class, () -> PotSplit.of(List.of(5L, 0L), 10, 0));
        assertThrows(IllegalArgumentException.class, () -> PotSplit.of(List.of(5L), -1, 0));
        assertThrows(IllegalArgumentException.class, () -> PotSplit.of(List.of(5L), 10, -1));
        assertThrows(IllegalArgumentException.class, () -> PotSplit.of(List.of(5L), 10, 10_001));
    }

    private static List<BigInteger> remainders(List<Long> winners, long losing, long fee) {
        long winning = winners.stream().mapToLong(Long::longValue).sum();
        BigInteger net = BigInteger.valueOf(winning + losing - fee);
        return winners.stream().map(stake -> net.multiply(BigInteger.valueOf(stake)).mod(BigInteger.valueOf(winning)))
                .toList();
    }

    private static PotSplit assertSound(List<Long> winners, long losing, int feeBps) {
        PotSplit split = PotSplit.of(winners, losing, feeBps);
        long pot = winners.stream().mapToLong(Long::longValue).sum() + losing;
        assertEquals(pot, split.payouts().stream().mapToLong(Long::longValue).sum() + split.fee());
        assertEquals(winners.size(), split.payouts().size());
        for (int i = 0; i < winners.size(); i++) {
            assertTrue(split.payouts().get(i) >= winners.get(i), "winner lost coins");
            for (int j = 0; j < winners.size(); j++) {
                assertTrue(winners.get(i) <= winners.get(j) || split.payouts().get(i) >= split.payouts().get(j),
                        "larger stake got less");
            }
        }
        return split;
    }
}

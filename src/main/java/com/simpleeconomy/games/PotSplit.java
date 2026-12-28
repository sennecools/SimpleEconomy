package com.simpleeconomy.games;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

public record PotSplit(long fee, List<Long> payouts) {

    private static final int MAX_BPS = 10_000;

    public PotSplit {
        payouts = List.copyOf(payouts);
    }

    public static PotSplit of(List<Long> winnerStakes, long losingStakes, int feeBps) {
        if (winnerStakes.isEmpty() || winnerStakes.stream().anyMatch(stake -> stake <= 0)) {
            throw new IllegalArgumentException("Every winner needs a stake above zero");
        }
        if (losingStakes < 0) {
            throw new IllegalArgumentException("Losing stakes are negative");
        }
        if (feeBps < 0 || feeBps > MAX_BPS) {
            throw new IllegalArgumentException("Fee is outside 0.." + MAX_BPS);
        }
        long winning = winnerStakes.stream().reduce(0L, Math::addExact);
        long pot = Math.addExact(winning, losingStakes);
        long fee = Math.min(feeOf(pot, feeBps), losingStakes);
        return new PotSplit(fee, share(winnerStakes, winning, pot - fee));
    }

    private static long feeOf(long pot, int feeBps) {
        return BigInteger.valueOf(pot).multiply(BigInteger.valueOf(feeBps))
                .divide(BigInteger.valueOf(MAX_BPS)).longValueExact();
    }

    private static List<Long> share(List<Long> stakes, long winning, long net) {
        BigInteger divisor = BigInteger.valueOf(winning);
        List<Long> payouts = new ArrayList<>(stakes.size());
        long[] remainders = new long[stakes.size()];
        long left = net;
        for (int i = 0; i < stakes.size(); i++) {
            BigInteger[] parts = BigInteger.valueOf(net).multiply(BigInteger.valueOf(stakes.get(i)))
                    .divideAndRemainder(divisor);
            long payout = parts[0].longValueExact();
            payouts.add(payout);
            remainders[i] = parts[1].longValueExact();
            left -= payout;
        }
        // The sort is stable, so equal remainders stay in entry order.
        IntStream.range(0, remainders.length).boxed()
                .sorted(Comparator.comparingLong((Integer i) -> remainders[i]).reversed())
                .limit(left)
                .forEach(i -> payouts.set(i, payouts.get(i) + 1));
        return payouts;
    }
}

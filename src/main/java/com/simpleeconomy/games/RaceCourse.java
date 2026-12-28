package com.simpleeconomy.games;

import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

public final class RaceCourse {

    public static final int PIGS = 4;
    public static final int TRACK = 1000;

    private static final int END_MIN = 880;
    private static final int END_MAX = 985;
    private static final int STRIDE_TICKS = 30;
    private static final double PACE_MIN = 0.2;
    private static final double PACE_MAX = 1.8;

    private final int[][] paths;

    private RaceCourse(int[][] paths) {
        this.paths = paths;
    }

    public static RaceCourse make(RandomGenerator random, int ticks) {
        if (ticks < 1) {
            throw new IllegalArgumentException("A race needs at least one tick");
        }
        // One stream per pig, so each path depends on its own stream and never on the pig's number.
        List<SplittableRandom> streams = LongStream.generate(random::nextLong).distinct().limit(PIGS)
                .mapToObj(SplittableRandom::new).toList();
        int[] ends = ends(streams);
        return new RaceCourse(IntStream.range(0, PIGS)
                .mapToObj(pig -> path(streams.get(pig), ends[pig], ticks))
                .toArray(int[][]::new));
    }

    public int ticks() {
        return paths[0].length - 1;
    }

    public List<Integer> positions(int tick) {
        return Arrays.stream(paths).map(path -> path[tick]).toList();
    }

    private static int[] ends(List<SplittableRandom> streams) {
        int[] ends;
        do {
            ends = streams.stream().mapToInt(stream -> stream.nextInt(END_MIN, END_MAX + 1)).toArray();
        } while (Arrays.stream(ends).distinct().count() < PIGS);
        return ends;
    }

    private static int[] path(SplittableRandom stream, int end, int ticks) {
        double[] paces = stream.doubles(ticks / STRIDE_TICKS + 2L, PACE_MIN, PACE_MAX).toArray();
        double[] distance = new double[ticks + 1];
        for (int tick = 1; tick <= ticks; tick++) {
            int stride = tick / STRIDE_TICKS;
            double part = (double) (tick % STRIDE_TICKS) / STRIDE_TICKS;
            distance[tick] = distance[tick - 1] + paces[stride] * (1 - part) + paces[stride + 1] * part;
        }
        return Arrays.stream(distance).mapToInt(d -> (int) Math.round(end * (d / distance[ticks]))).toArray();
    }
}

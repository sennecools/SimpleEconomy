package com.simpleeconomy.games;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RaceCourseTest {

    @ParameterizedTest
    @ValueSource(ints = {200, 240, 300})
    void runsForwardAndEndsCloseTogether(int ticks) {
        for (int seed = 0; seed < 10_000; seed++) {
            RaceCourse course = RaceCourse.make(new SplittableRandom(seed), ticks);
            assertEquals(ticks, course.ticks());
            List<Integer> before = course.positions(0);
            assertEquals(List.of(0, 0, 0, 0), before);
            for (int tick = 1; tick <= ticks; tick++) {
                List<Integer> now = course.positions(tick);
                for (int pig = 0; pig < RaceCourse.PIGS; pig++) {
                    assertTrue(now.get(pig) >= before.get(pig), "a pig ran backwards");
                }
                before = now;
            }
            assertTrue(before.stream().allMatch(end -> end >= 880 && end <= 985), "end outside 880..985");
            assertEquals(RaceCourse.PIGS, new HashSet<>(before).size(), "two pigs share an end");
        }
    }

    @Test
    void noSignatureKnowsAWinner() {
        List<Method> open = Arrays.stream(RaceCourse.class.getDeclaredMethods())
                .filter(method -> !Modifier.isPrivate(method.getModifiers()) && !method.isSynthetic()).toList();
        assertEquals(3, open.size());
        for (Method method : open) {
            Class<?>[] expected = switch (method.getName()) {
                case "make" -> new Class<?>[]{RandomGenerator.class, int.class};
                case "positions" -> new Class<?>[]{int.class};
                case "ticks" -> new Class<?>[0];
                default -> throw new AssertionError("Unexpected method " + method);
            };
            assertArrayEquals(expected, method.getParameterTypes());
        }
    }

    @Test
    void swappingTwoStreamsSwapsTheirPaths() {
        for (int seed = 0; seed < 1_000; seed++) {
            List<Long> streams = new SplittableRandom(seed).longs(RaceCourse.PIGS).boxed().toList();
            RaceCourse course = RaceCourse.make(scripted(streams), 240);
            for (int a = 0; a < RaceCourse.PIGS; a++) {
                for (int b = a + 1; b < RaceCourse.PIGS; b++) {
                    RaceCourse swapped = RaceCourse.make(scripted(swap(streams, a, b)), 240);
                    for (int tick = 0; tick <= 240; tick++) {
                        assertEquals(swap(course.positions(tick), a, b), swapped.positions(tick));
                    }
                }
            }
        }
    }

    @Test
    void everyPigAndTheLeaderAtTheLastFrameWinAQuarter() {
        SplittableRandom random = new SplittableRandom(20261228);
        int draws = 100_000;
        int[] wins = new int[RaceCourse.PIGS];
        int leaderWins = 0;
        for (int draw = 0; draw < draws; draw++) {
            int winner = random.nextInt(RaceCourse.PIGS);
            List<Integer> last = RaceCourse.make(random, 240).positions(240);
            wins[winner]++;
            if (last.indexOf(Collections.max(last)) == winner) {
                leaderWins++;
            }
        }
        for (int count : wins) {
            assertEquals(0.25, (double) count / draws, 0.005);
        }
        assertEquals(0.25, (double) leaderWins / draws, 0.005);
    }

    @Test
    void refusesARaceWithoutTicks() {
        assertThrows(IllegalArgumentException.class, () -> RaceCourse.make(new SplittableRandom(1), 0));
    }

    private static RandomGenerator scripted(List<Long> values) {
        Iterator<Long> next = values.iterator();
        return next::next;
    }

    private static <T> List<T> swap(List<T> values, int a, int b) {
        List<T> swapped = new ArrayList<>(values);
        Collections.swap(swapped, a, b);
        return swapped;
    }
}

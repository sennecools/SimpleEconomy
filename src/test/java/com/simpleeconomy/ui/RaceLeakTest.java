package com.simpleeconomy.ui;

import com.simpleeconomy.economy.SystemAccounts;
import com.simpleeconomy.games.RaceSession;
import com.simpleeconomy.games.RoundResult.Status;
import com.simpleeconomy.ui.MenuTestKit.TestPlayer;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.simpleeconomy.ui.GameSessionsKit.JOIN_TICKS;
import static com.simpleeconomy.ui.GameSessionsKit.RACE_TICKS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Nobody can read the winner of a race before the coins are paid. */
class RaceLeakTest {
    private static final int CLOCK = 44;

    @TempDir
    Path dir;

    /** One line per player and tick with everything that player got; committed is the tick of the finish. */
    private record Recording(List<String> lines, int committed, List<String> chat) {
    }

    @BeforeAll
    static void bootstrapMinecraft() {
        MenuTestKit.bootstrap();
    }

    @Test
    void everythingSentBeforeTheCommitIsTheSameForEveryWinner() throws Exception {
        assertSameUntilTheCommit(0, 1);
    }

    @Test
    void failedSettlesGiveNothingAway() throws Exception {
        assertSameUntilTheCommit(3, 9);
    }

    @Test
    void aRaceThatEndsInARefundNeverNamesAWinner() throws Exception {
        List<Recording> races = new ArrayList<>();
        for (int winner = 1; winner <= 4; winner++) {
            races.add(record(winner, GameSessions.TRIES));
        }
        for (Recording race : races) {
            assertEquals(races.getFirst().lines(), race.lines());
            assertTrue(race.chat().stream().anyMatch(line -> line.startsWith("The race could not be finished.")));
            assertFalse(race.chat().stream().anyMatch(line -> line.contains(" wins")));
        }
    }

    private void assertSameUntilTheCommit(int... failed) throws Exception {
        for (int failures : failed) {
            List<Recording> races = new ArrayList<>();
            for (int winner = 1; winner <= 4; winner++) {
                races.add(record(winner, failures));
            }
            Recording first = races.getFirst();
            assertEquals(JOIN_TICKS + RACE_TICKS + failures * GameSessions.RETRY_TICKS, first.committed());
            for (Recording race : races) {
                assertEquals(first.committed(), race.committed());
                assertEquals(before(first), before(race), failures + " failed settles");
            }
            assertNotEquals(first.lines(), races.get(1).lines(), "the finish shows the winner");
        }
    }

    private static List<String> before(Recording race) {
        return race.lines().stream().filter(line -> Integer.parseInt(line.substring(0, line.indexOf(' '))) < race.committed())
                .toList();
    }

    private Recording record(int winner, int failures) throws Exception {
        try (GameSessionsKit kit = new GameSessionsKit(Files.createTempDirectory(dir, "race"))) {
            kit.winner = winner;
            TestPlayer backer = kit.join("Jade");
            TestPlayer rival = kit.join("Robin");
            TestPlayer watcher = kit.join("Sam");
            TestPlayer outsider = kit.join("Kim");
            kit.games.enterRace(backer, 1, 1_000);
            kit.answers();
            kit.games.enterRace(rival, 2, 2_000);
            kit.answers();
            kit.games.openRace(backer);
            kit.games.openRace(watcher);
            kit.fail(RaceSession.Settle.class, Status.FAILED, false, failures);
            List<TestPlayer> players = List.of(backer, rival, watcher, outsider);
            List<String> lines = new ArrayList<>();
            int committed = 0;
            for (int tick = 1; committed == 0; tick++) {
                assertTrue(tick < 2_000, "the race never ended");
                kit.tick();
                if (kit.economy.cache().systemBalance(SystemAccounts.ESCROW) == 0) {
                    committed = tick;
                }
                for (TestPlayer player : players) {
                    lines.add(tick + " " + everything(kit, player));
                    if (committed == 0) {
                        assertNothingEarly(player);
                    }
                }
            }
            return new Recording(lines, committed, GameSessionsKit.chat(backer));
        }
    }

    private static String everything(GameSessionsKit kit, TestPlayer player) {
        List<String> slots = player.containerMenu instanceof ServerMenu menu
                ? menu.slots.subList(0, 54).stream().map(slot -> kit.shown(slot.getItem())).toList() : List.of();
        return player.containerMenu.containerId + " " + kit.balance(player) + " " + GameSessionsKit.chat(player) + " "
                + player.actionBar.stream().map(line -> line.getString()).toList() + " " + GameSessionsKit.sounds(player)
                + " " + slots;
    }

    private static void assertNothingEarly(TestPlayer player) {
        if (!(player.containerMenu instanceof ServerMenu menu)) {
            return;
        }
        for (int slot = 0; slot < 54; slot++) {
            CompoundTag tag = GameTags.read(menu.getSlot(slot).getItem());
            for (String late : List.of("rank", "won", "result", "payout")) {
                assertFalse(tag.contains(late), late + " in slot " + slot);
            }
            assertFalse(slot % 9 == 8 && slot < 36 && tag.contains("pig"), "a pig at the finish in slot " + slot);
        }
        assertTrue(GameViewKit.numbers(GameTags.read(menu.getSlot(CLOCK).getItem()), "pos").stream().allMatch(at -> at <= 985));
    }
}

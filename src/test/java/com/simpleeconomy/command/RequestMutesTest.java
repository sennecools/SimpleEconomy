package com.simpleeconomy.command;

import com.simpleeconomy.config.StorageSettings;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;
import com.simpleeconomy.storage.TxWork;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestMutesTest {

    private static final UUID ALEX = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
    private static final UUID SAM = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");
    private static final String KIND = "games.invite";
    private static final String OTHER_KIND = "other.request";
    private static final String ROW = "request_mute:" + ALEX + ":" + KIND;
    private static final String COINFLIP = NoticePreferences.COINFLIP_INVITE;
    private static final String COINFLIP_ROW = "request_mute:" + ALEX + ":" + COINFLIP;
    private static final Set<String> BOTH = NoticePreferences.GAME_INVITES;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-15T10:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path dir;

    private final LinkedBlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();
    private final FakeHost host = new FakeHost();
    private DbExecutor db;
    private RequestMutes mutes;

    private enum BetterUi { MISSING, OLD, NEW, FULL }

    /** OLD ignores the choice and FULL holds every kind off without room for another choice. */
    private static final class FakeHost implements RequestMutes.Host {
        private final Map<String, Boolean> chosen = new HashMap<>();
        private final List<String> told = new ArrayList<>();
        private final Map<String, BetterUi> perKind = new HashMap<>();
        private BetterUi betterUi = BetterUi.MISSING;

        private BetterUi betterUi(String kind) {
            return perKind.getOrDefault(kind, betterUi);
        }

        @Override
        public boolean wants(UUID player, String kind, boolean fallback) {
            return switch (betterUi(kind)) {
                case MISSING, OLD -> fallback;
                case NEW -> chosen.getOrDefault(player + kind, fallback);
                case FULL -> false;
            };
        }

        @Override
        public void choose(UUID player, String kind, boolean on) {
            if (betterUi(kind) == BetterUi.NEW) {
                chosen.put(player + kind, on);
            }
        }

        @Override
        public void tell(UUID player, boolean success, String message) {
            told.add(message);
        }
    }

    @BeforeEach
    void open() throws StorageException {
        db = DbExecutor.open(dir.resolve("economy.sqlite"), new StorageSettings(16, 16, 5000, 250, 15, 5),
                callbacks::add, CLOCK);
        mutes = new RequestMutes(db, host);
    }

    @AfterEach
    void close() {
        db.close();
    }

    private void restart() throws StorageException {
        assertTrue(db.shutdown(Duration.ofSeconds(10)));
        runCallbacks();
        open();
    }

    private void runCallbacks() {
        for (Runnable task = callbacks.poll(); task != null; task = callbacks.poll()) {
            task.run();
        }
    }

    /** The writer works in order, so after this write every earlier one has queued its callback. */
    private void settle() throws StorageException {
        db.writeBlocking("test.settle", tx -> null);
        runCallbacks();
    }

    private void execute(String sql) throws StorageException {
        TxWork<Void> work = tx -> {
            try (Statement statement = tx.connection().createStatement()) {
                statement.executeUpdate(sql);
            }
            return null;
        };
        db.writeBlocking("test.execute", work);
    }

    private void refuse(String change) throws StorageException {
        execute("CREATE TRIGGER refuse_" + change + " BEFORE " + change
                + " ON meta BEGIN SELECT RAISE(ABORT, 'refused'); END");
    }

    private List<String> rows() throws StorageException {
        return db.readBlocking("test.rows", connection -> {
            List<String> keys = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(
                    "SELECT key FROM meta WHERE key GLOB 'request_mute:*' ORDER BY key")) {
                while (rows.next()) {
                    keys.add(rows.getString(1));
                }
            }
            return keys;
        });
    }

    @Test
    void everyRequestIsWantedUntilAPlayerTurnsAKindOff() throws StorageException {
        assertTrue(mutes.wants(ALEX, KIND));

        mutes.set(ALEX, KIND, false);

        assertFalse(mutes.wants(ALEX, KIND));
        assertTrue(mutes.wants(ALEX, OTHER_KIND));
        assertTrue(mutes.wants(SAM, KIND));
        settle();
        assertEquals(List.of(ROW), rows());
        assertEquals(List.of(RequestMutes.TURNED_OFF), host.told);
    }

    @Test
    void aMuteSurvivesARestartAndSoDoesItsEnd() throws StorageException {
        mutes.set(ALEX, KIND, false);
        restart();
        assertFalse(mutes.wants(ALEX, KIND));
        assertTrue(mutes.wants(SAM, KIND));

        mutes.set(ALEX, KIND, true);
        assertTrue(mutes.wants(ALEX, KIND));
        restart();

        assertTrue(mutes.wants(ALEX, KIND));
        assertEquals(List.of(), rows());
        assertEquals(List.of(RequestMutes.TURNED_OFF, RequestMutes.TURNED_ON), host.told);
    }

    @Test
    void quickChangesBeforeAStopKeepTheLastOne() throws StorageException {
        mutes.set(ALEX, KIND, false);
        mutes.set(ALEX, KIND, true);
        mutes.set(ALEX, KIND, false);

        restart();

        assertFalse(mutes.wants(ALEX, KIND));
        assertEquals(List.of(ROW), rows());
    }

    @Test
    void aMuteThatCannotBeSavedIsUndoneAndTold() throws StorageException {
        refuse("INSERT");
        mutes.set(ALEX, KIND, false);
        assertFalse(mutes.wants(ALEX, KIND));

        settle();

        assertTrue(mutes.wants(ALEX, KIND));
        assertEquals(List.of(RequestMutes.TURNED_OFF, RequestMutes.NOT_SAVED), host.told);
    }

    @Test
    void anUnmuteThatCannotBeSavedIsUndoneAndTold() throws StorageException {
        mutes.set(ALEX, KIND, false);
        settle();
        refuse("DELETE");
        host.told.clear();

        mutes.set(ALEX, KIND, true);
        settle();

        assertFalse(mutes.wants(ALEX, KIND));
        assertEquals(List.of(ROW), rows());
        assertEquals(List.of(RequestMutes.TURNED_ON, RequestMutes.NOT_SAVED), host.told);
    }

    @Test
    void aFailedChangeDoesNotUndoALaterOne() throws StorageException {
        refuse("INSERT");
        mutes.set(ALEX, KIND, false);
        mutes.set(ALEX, KIND, true);

        settle();

        assertTrue(mutes.wants(ALEX, KIND));
        assertEquals(List.of(RequestMutes.TURNED_OFF, RequestMutes.TURNED_ON), host.told);
    }

    @Test
    void aRefusedChangeGoesBackToTheEarlierOneThatIsStillBeingSaved() throws StorageException {
        mutes.set(ALEX, KIND, false);
        assertTrue(db.shutdown(Duration.ofSeconds(10)));
        mutes.set(ALEX, KIND, true);
        assertTrue(mutes.wants(ALEX, KIND));

        runCallbacks();

        assertFalse(mutes.wants(ALEX, KIND));
        assertEquals(List.of(RequestMutes.TURNED_OFF, RequestMutes.TURNED_ON, RequestMutes.NOT_SAVED), host.told);
    }

    @Test
    void anOldBetterUiLeavesTheChoiceHere() throws StorageException {
        host.betterUi = BetterUi.OLD;
        mutes.set(ALEX, KIND, false);
        settle();

        assertFalse(mutes.wants(ALEX, KIND));
        assertEquals(List.of(ROW), rows());
    }

    @Test
    void aNewBetterUiKeepsTheChoiceItself() throws StorageException {
        host.betterUi = BetterUi.NEW;

        mutes.set(ALEX, KIND, false);
        settle();
        assertFalse(mutes.wants(ALEX, KIND));
        assertEquals(List.of(), rows());

        mutes.set(ALEX, KIND, true);
        settle();
        assertTrue(mutes.wants(ALEX, KIND));
        assertEquals(List.of(), rows());
    }

    @Test
    void aMuteFromBeforeBetterUiCountsUntilTheFirstChoiceThere() throws StorageException {
        mutes.set(ALEX, KIND, false);
        settle();
        host.betterUi = BetterUi.NEW;
        assertFalse(mutes.wants(ALEX, KIND));

        mutes.set(ALEX, KIND, true);
        settle();

        assertTrue(mutes.wants(ALEX, KIND));
        assertEquals(List.of(), rows());
    }

    @Test
    void anOldRowThatStaysIsNotToldWhenBetterUiKeepsTheChoice() throws StorageException {
        mutes.set(ALEX, KIND, false);
        settle();
        refuse("DELETE");
        host.betterUi = BetterUi.NEW;
        host.told.clear();

        mutes.set(ALEX, KIND, true);
        settle();

        assertTrue(mutes.wants(ALEX, KIND));
        assertEquals(List.of(RequestMutes.TURNED_ON), host.told);
    }

    @Test
    void aChoiceThatBetterUiRefusesIsNotCalledChanged() throws StorageException {
        host.betterUi = BetterUi.FULL;

        mutes.set(ALEX, KIND, true);
        settle();

        assertFalse(mutes.wants(ALEX, KIND));
        assertEquals(List.of(RequestMutes.NOT_CHANGED), host.told);
        assertEquals(List.of(), rows());
    }

    @Test
    void theGameSwitchTurnsBothInvitesOffAndSurvivesARestart() throws StorageException {
        assertTrue(mutes.wantsAll(ALEX, BOTH));

        mutes.set(ALEX, BOTH, false);
        restart();

        assertFalse(mutes.wants(ALEX, COINFLIP));
        assertFalse(mutes.wants(ALEX, KIND));
        assertFalse(mutes.wantsAll(ALEX, BOTH));
        assertTrue(mutes.wantsAll(SAM, BOTH));
        assertEquals(List.of(COINFLIP_ROW, ROW), rows());
        assertEquals(List.of(RequestMutes.TURNED_OFF), host.told);

        mutes.set(ALEX, BOTH, true);
        settle();
        assertTrue(mutes.wantsAll(ALEX, BOTH));
        assertEquals(List.of(), rows());
    }

    @Test
    void theGameSwitchIsOnlyOnWhenBothInvitesAre() throws StorageException {
        mutes.set(ALEX, COINFLIP, false);
        assertFalse(mutes.wantsAll(ALEX, BOTH));

        mutes.set(ALEX, BOTH, true);

        assertTrue(mutes.wantsAll(ALEX, BOTH));
        settle();
        assertEquals(List.of(), rows());
    }

    @Test
    void aBetterUiThatOnlyKnowsCoinflipLeavesTheOtherKindHere() throws StorageException {
        host.perKind.put(COINFLIP, BetterUi.NEW);

        mutes.set(ALEX, BOTH, false);
        settle();

        assertFalse(mutes.wants(ALEX, COINFLIP));
        assertFalse(mutes.wants(ALEX, KIND));
        assertEquals(List.of(ROW), rows());
        assertEquals(List.of(RequestMutes.TURNED_OFF), host.told);
    }

    @Test
    void theGameSwitchStaysOffWhenOneInviteCannotBeTurnedOn() throws StorageException {
        mutes.set(ALEX, BOTH, false);
        settle();
        host.told.clear();
        host.perKind.put(COINFLIP, BetterUi.FULL);

        mutes.set(ALEX, BOTH, true);
        settle();

        assertFalse(mutes.wants(ALEX, COINFLIP));
        assertTrue(mutes.wants(ALEX, KIND));
        assertFalse(mutes.wantsAll(ALEX, BOTH));
        assertEquals(List.of(RequestMutes.NOT_CHANGED), host.told);
    }

    @Test
    void theGameSwitchShowsWhatIsSetWhenOneInviteCannotBeSaved() throws StorageException {
        mutes.set(ALEX, BOTH, false);
        settle();
        execute("CREATE TRIGGER refuse_one BEFORE DELETE ON meta WHEN OLD.key = '" + COINFLIP_ROW
                + "' BEGIN SELECT RAISE(ABORT, 'refused'); END");
        host.told.clear();

        mutes.set(ALEX, BOTH, true);
        assertTrue(mutes.wantsAll(ALEX, BOTH));
        settle();

        assertTrue(mutes.wants(ALEX, KIND));
        assertFalse(mutes.wantsAll(ALEX, BOTH));
        assertEquals(List.of(COINFLIP_ROW), rows());
        assertEquals(List.of(RequestMutes.TURNED_ON, RequestMutes.NOT_SAVED), host.told);
    }
}

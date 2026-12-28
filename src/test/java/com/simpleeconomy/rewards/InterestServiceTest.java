package com.simpleeconomy.rewards;

import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.config.InterestSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class InterestServiceTest {

    private static final Instant WEEK_49 = Instant.parse("2026-11-30T09:00:00Z");
    private static final Instant WEEK_50 = Instant.parse("2026-12-09T09:00:00Z");
    private static final Instant WEEK_51_MONDAY = Instant.parse("2026-12-14T00:00:00Z");
    private static final Instant WEEK_51 = Instant.parse("2026-12-15T10:00:00Z");

    @TempDir
    Path dir;
    private RewardsTestKit kit;
    private InterestService interest;

    @BeforeEach
    void open() throws Exception {
        kit = new RewardsTestKit(dir, WEEK_49);
        interest = new InterestService(kit.db, kit.economy, kit.config::get, kit.clock);
    }

    @AfterEach
    void close() throws Exception {
        kit.assertLedgerConsistent();
        kit.close();
    }

    @Test
    void formatsIsoWeeksAcrossYearBoundaries() {
        assertEquals("2026-W01", InterestService.isoWeek(LocalDate.parse("2026-01-01")));
        assertEquals("2026-W53", InterestService.isoWeek(LocalDate.parse("2027-01-01")));
        assertEquals("2027-W01", InterestService.isoWeek(LocalDate.parse("2027-01-04")));
        assertEquals("2026-W50", InterestService.isoWeek(LocalDate.parse("2026-12-13")));
    }

    @Test
    void paysOnePercentOfWeeklyMinimumCappedAndOnlyOnce() throws Exception {
        UUID dipped = UUID.randomUUID();
        UUID rich = UUID.randomUUID();
        UUID lateDeposit = UUID.randomUUID();
        UUID newcomer = UUID.randomUUID();
        kit.fund(dipped, 100_000);
        kit.fund(rich, 10_000_000);
        kit.fund(lateDeposit, 2_000);
        kit.clock.set(WEEK_50);
        kit.take(dipped, 40_000);
        kit.fund(dipped, 50_000);
        kit.fund(newcomer, 500_000);
        kit.activity(dipped);
        kit.activity(rich);
        kit.activity(lateDeposit);
        kit.clock.set(WEEK_51_MONDAY);
        kit.fund(lateDeposit, 1_000_000);
        kit.clock.set(WEEK_51);

        InterestRun run = interest.payCompletedWeek().join();
        assertEquals(new InterestRun("2026-W50", false, 3, 600 + 25_000 + 20), run);
        assertEquals(110_600, kit.balance(dipped));
        assertEquals(10_025_000, kit.balance(rich));
        assertEquals(1_002_020, kit.balance(lateDeposit));
        assertEquals(500_000, kit.balance(newcomer));
        assertEquals(1, kit.count("SELECT COUNT(*) FROM ledger_tx WHERE idempotency_key = ?",
                "interest:" + rich + ":2026-W50"));

        InterestRun again = interest.payCompletedWeek().join();
        assertEquals(new InterestRun("2026-W50", true, 3, 25_620), again);
        assertEquals(10_025_000, kit.balance(rich));
        assertEquals(3, kit.count("SELECT COUNT(*) FROM ledger_tx WHERE type = 'INTEREST'"));
    }

    @Test
    void skipsBelowMinimumBalanceAndWhenDisabled() throws Exception {
        UUID small = UUID.randomUUID();
        UUID large = UUID.randomUUID();
        kit.fund(small, 9_999);
        kit.fund(large, 10_000);
        kit.clock.set(WEEK_50);
        kit.activity(small);
        kit.activity(large);
        kit.clock.set(WEEK_51);
        kit.configure(c -> withInterest(c, new InterestSettings(false, 100, 25_000, 10_000)));
        assertEquals(new InterestRun("2026-W50", false, 0, 0), interest.payCompletedWeek().join());
        assertEquals(0, kit.count("SELECT COUNT(*) FROM interest_runs"));

        kit.configure(c -> withInterest(c, new InterestSettings(true, 100, 25_000, 10_000)));
        assertEquals(new InterestRun("2026-W50", false, 1, 100), interest.payCompletedWeek().join());
        assertEquals(9_999, kit.balance(small));
        assertEquals(10_100, kit.balance(large));
    }

    @Test
    void paysInChunksAndResumesInterruptedRunWithoutDoublePaying() throws Exception {
        List<UUID> players = new ArrayList<>();
        for (int i = 0; i < 2 * InterestService.CHUNK_SIZE + 50; i++) {
            UUID player = UUID.randomUUID();
            players.add(player);
            kit.fund(player, 10_000);
        }
        kit.clock.set(WEEK_50);
        for (UUID player : players) {
            kit.activity(player);
        }
        kit.clock.set(WEEK_51);
        InterestRun run = interest.payCompletedWeek().join();
        assertEquals(new InterestRun("2026-W50", false, players.size(), players.size() * 100L), run);

        kit.db.writeBlocking("test.reopen", tx -> {
            try (PreparedStatement reopen = tx.connection().prepareStatement(
                    "UPDATE interest_runs SET completed_at = NULL WHERE iso_week = '2026-W50'")) {
                return reopen.executeUpdate();
            }
        });
        InterestRun resumed = interest.payCompletedWeek().join();
        assertEquals(run, resumed);
        for (UUID player : players) {
            assertEquals(10_100, kit.balance(player));
        }
        assertEquals(players.size(), kit.count("SELECT COUNT(*) FROM ledger_tx WHERE type = 'INTEREST'"));
    }

    @Test
    void onlyPaysThePreviousWeekWithoutBackPay() throws Exception {
        UUID player = UUID.randomUUID();
        kit.fund(player, 100_000);
        kit.clock.set(WEEK_50);
        kit.activity(player);
        kit.clock.set(WEEK_51);
        assertEquals("2026-W50", interest.payCompletedWeek().join().isoWeek());
        kit.clock.set(Instant.parse("2026-12-22T10:00:00Z"));
        kit.activity(player);
        kit.clock.set(Instant.parse("2026-12-30T10:00:00Z"));
        InterestRun later = interest.payCompletedWeek().join();
        assertEquals(new InterestRun("2026-W52", false, 1, 1_010), later);
        assertEquals(0, kit.count("SELECT COUNT(*) FROM interest_runs WHERE iso_week = '2026-W51'"));
        assertEquals(102_010, kit.balance(player));
    }

    @Test
    void requiresMeaningfulActivityInThePaidWeek() throws Exception {
        UUID active = UUID.randomUUID();
        UUID dormant = UUID.randomUUID();
        UUID adminOnly = UUID.randomUUID();
        UUID earlier = UUID.randomUUID();
        kit.fund(active, 100_000);
        kit.fund(dormant, 100_000);
        kit.fund(adminOnly, 100_000);
        kit.fund(earlier, 100_000);
        kit.activity(earlier);
        kit.clock.set(WEEK_50);
        kit.activity(active);
        kit.fund(adminOnly, 1_000);
        kit.clock.set(WEEK_51);

        InterestRun run = interest.payCompletedWeek().join();
        assertEquals(new InterestRun("2026-W50", false, 1, 1_000), run);
        assertEquals(101_000, kit.balance(active));
        assertEquals(100_000, kit.balance(dormant));
        assertEquals(101_000, kit.balance(adminOnly));
        assertEquals(100_000, kit.balance(earlier));
        assertEquals(0, kit.count("SELECT COUNT(*) FROM ledger_tx WHERE type = 'INTEREST' AND idempotency_key = ?",
                "interest:" + dormant + ":2026-W50"));
    }

    private static EconomyConfig withInterest(EconomyConfig c, InterestSettings interest) {
        return new EconomyConfig(c.configVersion(), c.currency(), c.accounts(), c.market(), c.daily(), c.coinflip(),
                interest, c.storage(), c.trade(), c.games());
    }
}

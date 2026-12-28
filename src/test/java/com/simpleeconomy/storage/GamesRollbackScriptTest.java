package com.simpleeconomy.storage;

import static com.simpleeconomy.storage.StorageTestSupport.CLOCK;
import static com.simpleeconomy.storage.StorageTestSupport.count;
import static com.simpleeconomy.storage.StorageTestSupport.exec;
import static com.simpleeconomy.storage.StorageTestSupport.raw;
import static com.simpleeconomy.storage.StorageTestSupport.settings;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.simpleeconomy.config.ConfigCodec;
import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.economy.LedgerVerifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GamesRollbackScriptTest {
    private static final List<Migration> WITHOUT_GAMES = Migrations.ALL.subList(0, 3);
    private static final String ROUND = "00000000-0000-0000-0000-0000000000f1";
    private static final String PLAYER = "00000000-0000-0000-0000-00000000000a";
    private static final String ESCROW = "00000000-0000-0000-0000-000000000003";
    private static final String FINISHED = """
            INSERT INTO accounts(account_id, kind, name, balance, starting_granted, created_at, updated_at) VALUES
              ('%2$s', 'PLAYER', 'Player', 0, 1, 1, 1), ('%3$s', 'SYSTEM', NULL, 0, 1, 1, 1);
            INSERT INTO ledger_tx(tx_seq, tx_id, type, idempotency_key, request_hash, reason, actor_id, created_at) VALUES
              (1, 'tx-1', 'GAME_ESCROW', 'game:1:stake', 'hash-1', 'stake', NULL, 1),
              (2, 'tx-2', 'GAME_REFUND', 'game:1:refund', 'hash-2', 'refund', NULL, 2);
            INSERT INTO ledger_entry(entry_id, tx_seq, account_id, delta, balance_after) VALUES
              (1, 1, '%2$s', -50, -50), (2, 1, '%3$s', 50, 50), (3, 2, '%2$s', 50, 0), (4, 2, '%3$s', -50, 0);
            INSERT INTO game_rounds(round_id, game, state, fee_bps, end_reason, created_at, resolved_at) VALUES
              ('%1$s', 'PIG_RACE', 'REFUNDED', 0, 'TOO_FEW_PIGS', 1, 2);
            INSERT INTO game_seats(round_id, account_id, seat_no, choice, stake, state, moves, reason) VALUES
              ('%1$s', '%2$s', 1, 3, 50, 'REFUNDED', 1, 'TOO_FEW_PIGS');
            """.formatted(ROUND, PLAYER, ESCROW);

    @TempDir
    Path dir;
    private Path database;
    private Path config;

    @BeforeEach
    void finishedRound() throws Exception {
        database = dir.resolve("economy.sqlite");
        config = dir.resolve("config.json");
        try (DbExecutor ignored = open(Migrations.ALL); Connection c = raw(database)) {
            exec(c, FINISHED);
        }
        JsonObject root = JsonParser.parseString(ConfigCodec.write(EconomyConfig.defaults())).getAsJsonObject();
        root.add("games", new JsonObject());
        root.add("trade", new JsonObject());
        Files.writeString(config, root.toString());
    }

    @Test
    void checkOnlyChangesNothing() throws Exception {
        String before = Files.readString(config);
        Run run = script();
        assertEquals(0, run.exit(), run.output());
        assertTrue(run.output().contains("Ready. Nothing was changed."), run.output());
        assertEquals(before, Files.readString(config));
        assertEquals(4, version());
        assertEquals(List.of(), copies());
    }

    @Test
    void removesGamesKeepsTheLedgerAndCanUpgradeAgain() throws Exception {
        Run run = script("--apply");
        assertEquals(0, run.exit(), run.output());
        JsonObject expected = JsonParser.parseString(ConfigCodec.write(EconomyConfig.defaults())).getAsJsonObject();
        expected.remove("games");
        expected.remove("trade");
        assertEquals(expected, JsonParser.parseString(Files.readString(config)));
        assertEquals(2, copies().size(), copies().toString());

        open(WITHOUT_GAMES).close();
        try (Connection c = raw(database)) {
            assertEquals(0, count(c, "SELECT COUNT(*) FROM sqlite_schema WHERE sql LIKE '%game\\_%' ESCAPE '\\'"));
            assertEquals(2, count(c, "SELECT COUNT(*) FROM ledger_tx WHERE type LIKE 'GAME%'"));
        }
        Run again = script("--apply");
        assertEquals(0, again.exit(), again.output());
        assertTrue(again.output().contains("Nothing to do."), again.output());

        open(Migrations.ALL).close();
        try (Connection c = raw(database)) {
            assertEquals(0, count(c, "SELECT COUNT(*) FROM game_rounds"));
            assertEquals(List.of(), LedgerVerifier.verify(c));
        }
    }

    @Test
    void finishesTheConfigAfterAnInterruptedRun() throws Exception {
        String withNewSections = Files.readString(config);
        assertEquals(0, script("--apply").exit());
        Files.writeString(config, withNewSections);
        for (Path copy : copies()) {
            Files.delete(copy);
        }
        Run run = script("--apply");
        assertEquals(0, run.exit(), run.output());
        JsonObject root = JsonParser.parseString(Files.readString(config)).getAsJsonObject();
        assertFalse(root.has("games") || root.has("trade"), root.toString());
        assertEquals(3, version());
    }

    @Test
    void removesTradeWhenOnlyThatIsLeft() throws Exception {
        assertEquals(0, script("--apply").exit());
        JsonObject root = JsonParser.parseString(Files.readString(config)).getAsJsonObject();
        JsonObject withTrade = root.deepCopy();
        withTrade.add("trade", new JsonObject());
        Files.writeString(config, withTrade.toString());
        for (Path copy : copies()) {
            Files.delete(copy);
        }
        Run run = script("--apply");
        assertEquals(0, run.exit(), run.output());
        assertEquals(root, JsonParser.parseString(Files.readString(config)));
        assertEquals(1, copies().size(), copies().toString());
    }

    @Test
    void refusesHeldStakes() throws Exception {
        try (Connection c = raw(database)) {
            exec(c, "UPDATE game_rounds SET state = 'OPEN', end_reason = NULL, resolved_at = NULL");
            exec(c, "UPDATE game_seats SET state = 'HELD', reason = NULL");
        }
        refused("1 stakes are still held and 1 rounds are not finished", 4);
    }

    @Test
    void refusesWhileTheServerRuns() throws Exception {
        try (DbExecutor ignored = open(Migrations.ALL)) {
            refused("stop the server first", 4);
        }
    }

    @Test
    void refusesAWrongEscrow() throws Exception {
        try (Connection c = raw(database)) {
            exec(c, "UPDATE accounts SET balance = CASE kind WHEN 'SYSTEM' THEN -5 ELSE 5 END");
        }
        refused("escrow is -5", 4);
    }

    @Test
    void refusesANewerSchema() throws Exception {
        try (Connection c = raw(database)) {
            exec(c, "INSERT INTO schema_migrations(version, name, applied_at) VALUES (5, 'later', 1)");
        }
        refused("unexpected schema", 5);
    }

    private void refused(String reason, int version) throws Exception {
        String before = Files.readString(config);
        Run run = script("--apply");
        assertEquals(1, run.exit(), run.output());
        assertTrue(run.output().contains(reason), run.output());
        assertEquals(before, Files.readString(config));
        assertEquals(version, version());
        assertEquals(List.of(), copies());
    }

    private long version() throws Exception {
        try (Connection c = raw(database)) {
            long version = count(c, "SELECT MAX(version) FROM schema_migrations");
            assertEquals(version > 3 ? 2 : 0, count(c, "SELECT COUNT(*) FROM sqlite_schema WHERE type = 'table' "
                    + "AND name IN ('game_rounds','game_seats')"));
            return version;
        }
    }

    private DbExecutor open(List<Migration> migrations) throws StorageException {
        return DbExecutor.open(database, settings(), Runnable::run, CLOCK, migrations);
    }

    private List<Path> copies() throws Exception {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(file -> file.toString().contains("games-rollback")).toList();
        }
    }

    private Run script(String... extra) throws Exception {
        List<String> command = new ArrayList<>(List.of("python3", scriptFile().toString(), "--database", database.toString(),
                "--config", config.toString()));
        command.addAll(List.of(extra));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "script did not stop");
        return new Run(process.exitValue(), output);
    }

    private static Path scriptFile() {
        for (Path root = Path.of("").toAbsolutePath(); root != null; root = root.getParent()) {
            Path script = root.resolve("scripts/rollback_games.py");
            if (Files.isRegularFile(script)) {
                return script;
            }
        }
        throw new IllegalStateException("scripts/rollback_games.py not found above " + Path.of("").toAbsolutePath());
    }

    private record Run(int exit, String output) {
    }
}

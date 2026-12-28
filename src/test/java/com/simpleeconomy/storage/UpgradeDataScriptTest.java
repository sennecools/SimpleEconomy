package com.simpleeconomy.storage;

import static com.simpleeconomy.storage.StorageTestSupport.CLOCK;
import static com.simpleeconomy.storage.StorageTestSupport.count;
import static com.simpleeconomy.storage.StorageTestSupport.exec;
import static com.simpleeconomy.storage.StorageTestSupport.raw;
import static com.simpleeconomy.storage.StorageTestSupport.settings;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.simpleeconomy.economy.LedgerVerifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UpgradeDataScriptTest {
    private static final List<Migration> EARLIER = Migrations.ALL.subList(0, 3);
    private static final String PAYMENT = """
            INSERT INTO accounts(account_id, kind, name, balance, starting_granted, created_at, updated_at) VALUES
              ('00000000-0000-0000-0000-00000000000a', 'PLAYER', 'Player', 50, 1, 1, 1),
              ('00000000-0000-0000-0000-000000000001', 'SYSTEM', NULL, -50, 1, 1, 1);
            INSERT INTO ledger_tx(tx_seq, tx_id, type, idempotency_key, request_hash, reason, actor_id, created_at) VALUES
              (1, 'tx-1', 'PAY', 'pay:1', 'hash-1', 'pay', NULL, 1);
            INSERT INTO ledger_entry(entry_id, tx_seq, account_id, delta, balance_after) VALUES
              (1, 1, '00000000-0000-0000-0000-00000000000a', 50, 50), (2, 1, '00000000-0000-0000-0000-000000000001', -50, -50);
            """;

    @TempDir
    Path dir;
    private Path database;

    @BeforeEach
    void earlierDatabase() throws Exception {
        database = dir.resolve("economy.sqlite");
        open(database, EARLIER).close();
        try (Connection c = raw(database)) {
            exec(c, PAYMENT);
        }
    }

    @Test
    void theTrialWorksWhileTheServerRunsAndChangesNothing() throws Exception {
        try (DbExecutor ignored = open(database, EARLIER)) {
            Run run = script();
            assertEquals(0, run.exit(), run.output());
            assertTrue(run.output().contains("accounts: 2 rows, all the same"), run.output());
            assertTrue(run.output().contains("nothing was changed"), run.output());
        }
        assertEquals(3, version());
        assertEquals(List.of(), copies());
    }

    @Test
    void theUpgradeIsTheSameAsThatOfTheServerAndKeepsEveryRow() throws Exception {
        Path byServer = dir.resolve("server.sqlite");
        open(byServer, Migrations.ALL).close();
        Run run = script("--apply");
        assertEquals(0, run.exit(), run.output());
        assertTrue(run.output().contains("ledger_entry: 2 rows, all the same"), run.output());
        assertEquals(1, copies().size());
        assertEquals(schema(byServer), schema(database));

        open(database, Migrations.ALL).close();
        try (Connection c = raw(database)) {
            assertEquals(2, count(c, "SELECT COUNT(*) FROM accounts"));
            assertEquals(50, count(c, "SELECT MAX(balance) FROM accounts"));
            assertEquals(List.of(), LedgerVerifier.verify(c));
        }
        Run again = script("--apply");
        assertEquals(0, again.exit(), again.output());
        assertTrue(again.output().contains("Nothing to do."), again.output());
        assertEquals(1, copies().size());
    }

    @Test
    void refusesWhileTheServerRunsAndWhenTheBalancesAreWrong() throws Exception {
        try (DbExecutor ignored = open(database, EARLIER)) {
            refused("stop the server first");
        }
        try (Connection c = raw(database)) {
            exec(c, "UPDATE accounts SET balance = 60 WHERE balance = 50");
        }
        refused("the sum of all balances is 10");
    }

    @Test
    void aRowThatChangesOnTheWayTakesEverythingBack() throws Exception {
        try (Connection c = raw(database)) {
            // Whatever writes the new version also changes a name, which is what the comparison has to find.
            exec(c, "CREATE TRIGGER spoil AFTER INSERT ON schema_migrations BEGIN "
                    + "UPDATE accounts SET name = 'Lost' WHERE name = 'Player'; END");
        }
        Run run = script("--apply");
        assertEquals(1, run.exit(), run.output());
        assertTrue(run.output().contains("accounts is not the same after the upgrade: 1 rows lost or changed"), run.output());
        assertEquals(3, version());
        try (Connection c = raw(database)) {
            assertEquals(1, count(c, "SELECT COUNT(*) FROM accounts WHERE name = 'Player'"));
        }
    }

    private void refused(String reason) throws Exception {
        Run run = script("--apply");
        assertEquals(1, run.exit(), run.output());
        assertTrue(run.output().contains(reason), run.output());
        assertEquals(3, version());
        assertEquals(List.of(), copies());
    }

    private long version() throws Exception {
        try (Connection c = raw(database)) {
            return count(c, "SELECT MAX(version) FROM schema_migrations");
        }
    }

    private static List<String> schema(Path file) throws Exception {
        List<String> parts = new ArrayList<>();
        try (Connection c = raw(file); Statement statement = c.createStatement(); ResultSet rows = statement.executeQuery(
                "SELECT type || ' ' || name || ' ' || COALESCE(sql, '') FROM sqlite_schema ORDER BY type, name")) {
            while (rows.next()) {
                parts.add(rows.getString(1).replaceAll("\\s+", " "));
            }
        }
        return parts;
    }

    private static DbExecutor open(Path file, List<Migration> migrations) throws StorageException {
        return DbExecutor.open(file, settings(), Runnable::run, CLOCK, migrations);
    }

    private List<Path> copies() throws Exception {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(file -> file.toString().contains("before-upgrade")).toList();
        }
    }

    private Run script(String... extra) throws Exception {
        List<String> command = new ArrayList<>(List.of("python3", scriptFile().toString(), "--database", database.toString()));
        command.addAll(List.of(extra));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "script did not stop");
        return new Run(process.exitValue(), output);
    }

    private static Path scriptFile() {
        for (Path root = Path.of("").toAbsolutePath(); root != null; root = root.getParent()) {
            Path script = root.resolve("scripts/upgrade_data.py");
            if (Files.isRegularFile(script)) {
                return script;
            }
        }
        throw new IllegalStateException("scripts/upgrade_data.py not found above " + Path.of("").toAbsolutePath());
    }

    private record Run(int exit, String output) {
    }
}

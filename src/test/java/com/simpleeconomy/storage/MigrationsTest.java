package com.simpleeconomy.storage;

import static com.simpleeconomy.storage.StorageTestSupport.CLOCK;
import static com.simpleeconomy.storage.StorageTestSupport.count;
import static com.simpleeconomy.storage.StorageTestSupport.exec;
import static com.simpleeconomy.storage.StorageTestSupport.raw;
import static com.simpleeconomy.storage.StorageTestSupport.settings;
import static com.simpleeconomy.storage.StorageTestSupport.string;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MigrationsTest {
    private static final Set<String> V1_TABLES = Set.of("schema_migrations", "meta", "accounts", "ledger_tx",
            "ledger_entry", "account_week_min", "interest_runs", "daily_rewards", "coinflip_challenges", "shops",
            "listings", "favorite_shops", "buy_orders", "handoff_journal", "inbox_items", "legacy_imports",
            "legacy_history");
    private static final Migration V3 = new Migration(3, "extra", "CREATE TABLE extra (x INTEGER NOT NULL) STRICT;");

    @TempDir
    Path dir;

    private Path file() {
        return dir.resolve("economy.sqlite");
    }

    private void openAndClose(List<Migration> migrations, int backupsToKeep) throws StorageException {
        DbExecutor db = DbExecutor.open(file(), settings(backupsToKeep), Runnable::run, CLOCK, migrations);
        assertTrue(db.shutdown(Duration.ofSeconds(10)));
    }

    private List<Path> backups() throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".bak")).sorted().toList();
        }
    }

    @Test
    void allIsContiguousAndStartsWithInitial() {
        assertEquals(1, Migrations.ALL.get(0).version());
        assertEquals("initial", Migrations.ALL.get(0).name());
        assertThrows(IllegalArgumentException.class, () -> Migrations.checked(List.of(V3)));
        assertThrows(IllegalArgumentException.class, () -> new Migration(0, "zero", "SELECT 1"));
    }

    @Test
    void freshDatabaseGetsStrictV1SchemaWithoutBackup() throws Exception {
        openAndClose(Migrations.ALL, 5);
        try (Connection c = raw(file())) {
            Set<String> strict = new TreeSet<>();
            Set<String> all = new TreeSet<>();
            try (Statement s = c.createStatement();
                    ResultSet rows = s.executeQuery("SELECT name, strict FROM pragma_table_list WHERE schema = 'main' "
                            + "AND name NOT LIKE 'sqlite%'")) {
                while (rows.next()) {
                    all.add(rows.getString(1));
                    if (rows.getInt(2) == 1) {
                        strict.add(rows.getString(1));
                    }
                }
            }
            assertEquals(new TreeSet<>(V1_TABLES), all);
            assertEquals(all, strict);
            assertEquals(4, count(c, "SELECT COUNT(*) FROM sqlite_schema WHERE type = 'trigger' AND name LIKE 'ledger_%'"));
            assertEquals("2|daily grace days|" + CLOCK.millis(),
                    string(c, "SELECT version || '|' || name || '|' || applied_at FROM schema_migrations "
                            + "ORDER BY version DESC LIMIT 1"));
            assertEquals(1, count(c, "SELECT COUNT(*) FROM pragma_table_info('daily_rewards') WHERE name = 'grace_days'"));
            assertEquals(Long.toString(CLOCK.millis()), string(c, "SELECT value FROM meta WHERE key = 'created_at'"));
            assertEquals("wal", string(c, "PRAGMA journal_mode"));
        }
        assertEquals(List.of(), backups());
        openAndClose(Migrations.ALL, 5);
        assertEquals(List.of(), backups());
    }

    @Test
    void pendingMigrationBacksUpFirstAndKeepsNewestBackups() throws Exception {
        openAndClose(Migrations.ALL, 3);
        for (int i = 1; i <= 4; i++) {
            Files.writeString(dir.resolve("economy.sqlite.v1-2026010100000" + i + ".bak"), "old");
        }
        Files.writeString(dir.resolve("other.sqlite.v1-20250101000000.bak"), "unrelated");
        List<Migration> withV3 = new ArrayList<>(Migrations.ALL);
        withV3.add(V3);
        openAndClose(withV3, 3);
        Path fresh = dir.resolve("economy.sqlite.v2-20261215100000.bak");
        assertEquals(List.of(dir.resolve("economy.sqlite.v1-20260101000003.bak"),
                dir.resolve("economy.sqlite.v1-20260101000004.bak"), fresh,
                dir.resolve("other.sqlite.v1-20250101000000.bak")), backups());
        try (Connection backup = raw(fresh)) {
            assertEquals(2, count(backup, "SELECT MAX(version) FROM schema_migrations"));
            assertEquals(0, count(backup, "SELECT COUNT(*) FROM sqlite_schema WHERE name = 'extra'"));
        }
        try (Connection c = raw(file())) {
            assertEquals(3, count(c, "SELECT MAX(version) FROM schema_migrations"));
            assertEquals(1, count(c, "SELECT COUNT(*) FROM sqlite_schema WHERE name = 'extra'"));
        }
    }

    @Test
    void newerDatabaseIsRefused() throws Exception {
        List<Migration> withV3 = new ArrayList<>(Migrations.ALL);
        withV3.add(V3);
        openAndClose(withV3, 5);
        StorageException error = assertThrows(StorageException.class,
                () -> DbExecutor.open(file(), settings(), Runnable::run, CLOCK));
        assertTrue(error.getMessage().contains("newer"), error.getMessage());
    }

    @Test
    void renamedAppliedMigrationIsRefused() throws Exception {
        openAndClose(Migrations.ALL, 5);
        List<Migration> renamed = List.of(new Migration(1, "initial", Migrations.ALL.get(0).sql()),
                new Migration(2, "renamed", Migrations.ALL.get(1).sql()));
        assertThrows(StorageException.class, () -> DbExecutor.open(file(), settings(), Runnable::run, CLOCK, renamed));
    }

    @Test
    void foreignDatabaseIsRefused() throws Exception {
        try (Connection c = raw(file())) {
            exec(c, "CREATE TABLE players (id TEXT)");
        }
        StorageException error = assertThrows(StorageException.class,
                () -> DbExecutor.open(file(), settings(), Runnable::run, CLOCK));
        assertTrue(error.getMessage().contains("schema_migrations"), error.getMessage());
    }

    @Test
    void failedMigrationRollsBackCompletely() throws Exception {
        openAndClose(Migrations.ALL, 5);
        Migration broken = new Migration(3, "broken", "CREATE TABLE half (x INTEGER) STRICT; INSERT INTO nowhere VALUES (1);");
        List<Migration> withBroken = new ArrayList<>(Migrations.ALL);
        withBroken.add(broken);
        assertThrows(StorageException.class,
                () -> DbExecutor.open(file(), settings(), Runnable::run, CLOCK, withBroken));
        try (Connection c = raw(file())) {
            assertEquals(2, count(c, "SELECT MAX(version) FROM schema_migrations"));
            assertEquals(0, count(c, "SELECT COUNT(*) FROM sqlite_schema WHERE name = 'half'"));
        }
        openAndClose(Migrations.ALL, 5);
    }
}

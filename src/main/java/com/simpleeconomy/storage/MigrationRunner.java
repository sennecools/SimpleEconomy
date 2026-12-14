package com.simpleeconomy.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class MigrationRunner {
    private static final Logger LOG = LoggerFactory.getLogger(MigrationRunner.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);

    private MigrationRunner() {
    }

    static void migrate(Connection connection, Path databaseFile, List<Migration> migrations, int backupsToKeep,
            Clock clock) throws StorageException {
        List<Migration> all = Migrations.checked(migrations);
        try {
            NavigableMap<Integer, String> applied = applied(connection);
            int latest = all.size();
            int current = applied.isEmpty() ? 0 : applied.lastKey();
            if (current > latest) {
                throw new StorageException("database schema v" + current + " is newer than supported v" + latest
                        + "; downgrades are not supported");
            }
            for (int version = 1; version <= current; version++) {
                String name = applied.get(version);
                if (name == null) {
                    throw new StorageException("schema_migrations is missing v" + version + " below v" + current);
                }
                if (!name.equals(all.get(version - 1).name())) {
                    throw new StorageException("schema_migrations v" + version + " is '" + name + "', expected '"
                            + all.get(version - 1).name() + "'");
                }
            }
            List<Migration> pending = all.subList(current, latest);
            if (pending.isEmpty()) {
                return;
            }
            if (current > 0) {
                backupBeforeMigrate(connection, databaseFile, current, backupsToKeep, clock);
            }
            for (Migration migration : pending) {
                apply(connection, migration, clock);
                LOG.info("Applied storage migration v{} ({})", migration.version(), migration.name());
            }
        } catch (SQLException e) {
            throw new StorageException("storage migration failed: " + e.getMessage(), e);
        }
    }

    static void vacuumInto(Connection connection, Path target) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("VACUUM INTO ?")) {
            statement.setString(1, target.toString());
            statement.execute();
        }
    }

    private static NavigableMap<Integer, String> applied(Connection connection) throws SQLException, StorageException {
        NavigableMap<Integer, String> applied = new TreeMap<>();
        List<String> tables = new ArrayList<>();
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(
                        "SELECT name FROM sqlite_schema WHERE type = 'table' AND name NOT LIKE 'sqlite\\_%' ESCAPE '\\'")) {
            while (rows.next()) {
                tables.add(rows.getString(1));
            }
        }
        if (!tables.contains("schema_migrations")) {
            if (!tables.isEmpty()) {
                throw new StorageException("database has tables " + tables + " but no schema_migrations; refusing to migrate");
            }
            return applied;
        }
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT version, name FROM schema_migrations ORDER BY version")) {
            while (rows.next()) {
                applied.put(rows.getInt(1), rows.getString(2));
            }
        }
        return applied;
    }

    private static void apply(Connection connection, Migration migration, Clock clock) throws SQLException {
        long now = clock.millis();
        try (Statement statement = connection.createStatement()) {
            statement.execute("BEGIN IMMEDIATE");
            try {
                statement.executeUpdate(migration.sql());
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO schema_migrations(version, name, applied_at) VALUES (?, ?, ?)")) {
                    insert.setInt(1, migration.version());
                    insert.setString(2, migration.name());
                    insert.setLong(3, now);
                    insert.executeUpdate();
                }
                if (hasTable(connection, "meta")) {
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO meta(key, value) VALUES ('created_at', ?) ON CONFLICT(key) DO NOTHING")) {
                        insert.setString(1, Long.toString(now));
                        insert.executeUpdate();
                    }
                }
                statement.execute("COMMIT");
            } catch (SQLException | RuntimeException e) {
                try {
                    statement.execute("ROLLBACK");
                } catch (SQLException rollback) {
                    e.addSuppressed(rollback);
                }
                throw e;
            }
        }
    }

    private static boolean hasTable(Connection connection, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM sqlite_schema WHERE type = 'table' AND name = ?")) {
            statement.setString(1, table);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static void backupBeforeMigrate(Connection connection, Path databaseFile, int current, int backupsToKeep,
            Clock clock) throws SQLException, StorageException {
        String base = databaseFile.getFileName().toString();
        Path backup = databaseFile.resolveSibling(base + ".v" + current + "-" + STAMP.format(clock.instant()) + ".bak");
        vacuumInto(connection, backup);
        LOG.info("Backed up storage v{} to {} before migrating", current, backup);
        prune(databaseFile, backupsToKeep);
    }

    private static void prune(Path databaseFile, int keep) throws StorageException {
        Pattern pattern = Pattern.compile(Pattern.quote(databaseFile.getFileName().toString()) + "\\.v(\\d+)-(\\d{14})\\.bak");
        record Backup(Path path, String stamp, long version) {
        }
        List<Backup> backups = new ArrayList<>();
        try (Stream<Path> siblings = Files.list(databaseFile.getParent())) {
            siblings.forEach(path -> {
                Matcher matcher = pattern.matcher(path.getFileName().toString());
                if (matcher.matches()) {
                    backups.add(new Backup(path, matcher.group(2), Long.parseLong(matcher.group(1))));
                }
            });
        } catch (IOException e) {
            throw new StorageException("cannot list backups next to " + databaseFile, e);
        }
        backups.sort(Comparator.comparing(Backup::stamp).thenComparingLong(Backup::version).reversed());
        for (Backup old : backups.subList(Math.min(keep, backups.size()), backups.size())) {
            try {
                Files.deleteIfExists(old.path());
                LOG.info("Deleted old storage backup {}", old.path());
            } catch (IOException e) {
                LOG.warn("Could not delete old storage backup {}", old.path(), e);
            }
        }
    }
}

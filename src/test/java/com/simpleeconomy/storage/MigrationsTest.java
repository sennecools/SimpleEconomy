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

import com.simpleeconomy.economy.LedgerVerifier;
import com.simpleeconomy.economy.SystemAccounts;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MigrationsTest {
    private static final Set<String> TABLES = Set.of("schema_migrations", "meta", "accounts", "ledger_tx",
            "ledger_entry", "account_week_min", "interest_runs", "daily_rewards", "coinflip_challenges", "shops",
            "listings", "favorite_shops", "buy_orders", "handoff_journal", "inbox_items", "legacy_imports",
            "legacy_history", "sale_notices", "game_rounds", "game_seats");
    private static final Migration EXTRA = new Migration(5, "extra", "CREATE TABLE extra (x INTEGER NOT NULL) STRICT;");
    private static final String SELLER = "00000000-0000-0000-0000-00000000000a";
    private static final String BUYER = "00000000-0000-0000-0000-00000000000b";
    private static final String MINT = "00000000-0000-0000-0000-00000000000c";
    private static final String ROUND = "00000000-0000-0000-0000-0000000000a1";
    private static final String OTHER_ROUND = "00000000-0000-0000-0000-0000000000a2";
    private static final String THIRD_ROUND = "00000000-0000-0000-0000-0000000000a3";
    private static final String FOURTH_ROUND = "00000000-0000-0000-0000-0000000000a4";
    private static final String SEED = """
            INSERT INTO accounts(account_id, kind, name, balance, starting_granted, created_at, updated_at) VALUES
              ('%1$s', 'PLAYER', 'Seller', 950, 1, 1, 2), ('%2$s', 'PLAYER', NULL, 50, 0, 3, 4),
              ('%3$s', 'SYSTEM', 'mint', -1000, 0, 5, 6);
            INSERT INTO ledger_tx(tx_seq, tx_id, type, idempotency_key, request_hash, reason, actor_id, created_at) VALUES
              (7, 'tx-7', 'ADMIN_ADD', 'key-7', 'hash-7', 'seed', NULL, 7);
            INSERT INTO ledger_entry(entry_id, tx_seq, account_id, delta, balance_after) VALUES
              (1, 7, '%1$s', 950, 950), (2, 7, '%2$s', 50, 50), (3, 7, '%3$s', -1000, -1000);
            INSERT INTO daily_rewards(account_id, streak, best_streak, last_claim_day, total_claims, updated_at) VALUES
              ('%1$s', 6, 13, '2026-12-14', 40, 8);
            INSERT INTO shops(shop_id, kind, owner_id, name, extra_slots, created_at, updated_at) VALUES
              ('shop-player', 'PLAYER', '%1$s', 'Gems', 2, 9, 10), ('shop-admin', 'ADMIN', NULL, 'Server', 0, 11, 12);
            INSERT INTO listings(listing_id, shop_id, item_id, item_snbt, item_data_version, display_name, category,
              unit_price, stock, buyback_unit_price, buyback_budget, state, revision, featured_until, total_sold,
              created_at, updated_at) VALUES
              ('stocked', 'shop-player', 'minecraft:oak_log', '{id:"minecraft:oak_log"}', 3955, 'Oak Log', 'BUILDING',
                125, 28, NULL, NULL, 'ACTIVE', 3, 99, 36, 13, 14),
              ('sold-out', 'shop-player', 'minecraft:stone', '{id:"minecraft:stone"}', 3955, 'Stone', 'BUILDING',
                1, 0, NULL, NULL, 'ACTIVE', 1, NULL, 64, 15, 16),
              ('removed', 'shop-player', 'minecraft:dirt', '{id:"minecraft:dirt"}', 3955, 'Dirt', 'MISC',
                9223372036854775807, 0, NULL, NULL, 'REMOVED', 5, NULL, 0, 17, 18),
              ('unlimited', 'shop-admin', 'minecraft:diamond', '{id:"minecraft:diamond"}', 3955, 'Diamond', 'MISC',
                2000, NULL, 1500, 30000, 'ACTIVE', 8, NULL, 12, 19, 20);
            INSERT INTO favorite_shops(account_id, shop_id, created_at) VALUES ('%2$s', 'shop-player', 21);
            INSERT INTO buy_orders(order_id, buyer_id, item_id, item_snbt, item_data_version, display_name, category,
              unit_price, quantity_total, quantity_filled, escrow_remaining, state, revision, created_at, updated_at) VALUES
              ('order', '%2$s', 'minecraft:stone', '{id:"minecraft:stone"}', 3955, 'Stone', 'BUILDING',
                7, 10, 4, 42, 'OPEN', 1, 22, 23);
            INSERT INTO inbox_items(inbox_id, account_id, item_id, item_snbt, item_data_version, quantity, source,
              source_ref, state, handoff_id, created_at, updated_at) VALUES
              ('inbox', '%2$s', 'minecraft:oak_log', '{id:"minecraft:oak_log"}', 3955, 36, 'MARKET_PURCHASE', 'stocked',
                'AVAILABLE', NULL, 24, 25);
            """.formatted(SELLER, BUYER, MINT);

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
        assertThrows(IllegalArgumentException.class, () -> Migrations.checked(List.of(EXTRA)));
        assertThrows(IllegalArgumentException.class, () -> new Migration(0, "zero", "SELECT 1"));
    }

    @Test
    void freshDatabaseGetsStrictSchemaWithoutBackup() throws Exception {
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
            assertEquals(new TreeSet<>(TABLES), all);
            assertEquals(all, strict);
            assertEquals(4, count(c, "SELECT COUNT(*) FROM sqlite_schema WHERE type = 'trigger' AND name LIKE 'ledger_%'"));
            assertEquals("4|game rounds and seats|" + CLOCK.millis(),
                    string(c, "SELECT version || '|' || name || '|' || applied_at FROM schema_migrations "
                            + "ORDER BY version DESC LIMIT 1"));
            assertEquals(1, count(c, "SELECT COUNT(*) FROM pragma_table_info('daily_rewards') WHERE name = 'grace_days'"));
            assertEquals(1, count(c, "SELECT COUNT(*) FROM pragma_table_info('listings') WHERE name = 'bundle_size'"));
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
        List<Migration> withExtra = new ArrayList<>(Migrations.ALL);
        withExtra.add(EXTRA);
        openAndClose(withExtra, 3);
        Path fresh = dir.resolve("economy.sqlite.v4-20261215100000.bak");
        assertEquals(List.of(dir.resolve("economy.sqlite.v1-20260101000003.bak"),
                dir.resolve("economy.sqlite.v1-20260101000004.bak"), fresh,
                dir.resolve("other.sqlite.v1-20250101000000.bak")), backups());
        try (Connection backup = raw(fresh)) {
            assertEquals(4, count(backup, "SELECT MAX(version) FROM schema_migrations"));
            assertEquals(0, count(backup, "SELECT COUNT(*) FROM sqlite_schema WHERE name = 'extra'"));
        }
        try (Connection c = raw(file())) {
            assertEquals(5, count(c, "SELECT MAX(version) FROM schema_migrations"));
            assertEquals(1, count(c, "SELECT COUNT(*) FROM sqlite_schema WHERE name = 'extra'"));
        }
    }

    @Test
    void newerDatabaseIsRefused() throws Exception {
        List<Migration> withExtra = new ArrayList<>(Migrations.ALL);
        withExtra.add(EXTRA);
        openAndClose(withExtra, 5);
        StorageException error = assertThrows(StorageException.class,
                () -> DbExecutor.open(file(), settings(), Runnable::run, CLOCK));
        assertTrue(error.getMessage().contains("newer"), error.getMessage());
    }

    @Test
    void renamedAppliedMigrationIsRefused() throws Exception {
        openAndClose(Migrations.ALL, 5);
        List<Migration> renamed = List.of(new Migration(1, "initial", Migrations.ALL.get(0).sql()),
                new Migration(2, "renamed", Migrations.ALL.get(1).sql()), Migrations.ALL.get(2), Migrations.ALL.get(3));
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
        Migration broken = new Migration(5, "broken", "CREATE TABLE half (x INTEGER) STRICT; INSERT INTO nowhere VALUES (1);");
        List<Migration> withBroken = new ArrayList<>(Migrations.ALL);
        withBroken.add(broken);
        assertThrows(StorageException.class,
                () -> DbExecutor.open(file(), settings(), Runnable::run, CLOCK, withBroken));
        try (Connection c = raw(file())) {
            assertEquals(4, count(c, "SELECT MAX(version) FROM schema_migrations"));
            assertEquals(0, count(c, "SELECT COUNT(*) FROM sqlite_schema WHERE name = 'half'"));
        }
        openAndClose(Migrations.ALL, 5);
    }

    @Test
    void upgradeFromV1KeepsEveryRowAndMakesListingsSingleItem() throws Exception {
        assertUpgradeKeepsRows(1, "");
        try (Connection c = raw(file())) {
            assertEquals(0, count(c, "SELECT grace_days FROM daily_rewards"));
            assertEquals(4, count(c, "SELECT COUNT(*) FROM listings WHERE bundle_size = 1"));
            assertEquals(0, count(c, "SELECT COUNT(*) FROM sale_notices"));
        }
    }

    @Test
    void upgradeFromV2KeepsEveryRowAndMakesListingsSingleItem() throws Exception {
        assertUpgradeKeepsRows(2, "UPDATE daily_rewards SET grace_days = 2;");
        try (Connection c = raw(file())) {
            assertEquals(2, count(c, "SELECT grace_days FROM daily_rewards"));
            assertEquals(4, count(c, "SELECT COUNT(*) FROM listings WHERE bundle_size = 1"));
            assertEquals(0, count(c, "SELECT COUNT(*) FROM sale_notices"));
        }
    }

    @Test
    void upgradeFromV3KeepsEveryRowAndAddsEmptyGameTables() throws Exception {
        assertUpgradeKeepsRows(3, "UPDATE listings SET bundle_size = 16 WHERE listing_id = 'stocked';" + notice(1, 16, 119));
        try (Connection c = raw(file())) {
            assertEquals(16, count(c, "SELECT bundle_size FROM listings WHERE listing_id = 'stocked'"));
            assertEquals(1, count(c, "SELECT COUNT(*) FROM sale_notices"));
        }
    }

    @Test
    void droppingGameTablesReturnsToV3WithEveryOtherRow() throws Exception {
        openAndClose(Migrations.ALL, 5);
        List<Migration> v3 = Migrations.ALL.subList(0, 3);
        Map<String, String> queries;
        Map<String, List<String>> before;
        try (Connection c = raw(file())) {
            exec(c, SEED);
            exec(c, round(ROUND, "PIG_RACE", "REFUNDED", "NULL", "9"));
            exec(c, seat(ROUND, SELLER, 1, 100, "REFUNDED", "'RESTART'"));
            queries = tableQueries(c);
            queries.keySet().removeAll(Set.of("game_rounds", "game_seats"));
            before = rows(c, queries);
        }
        assertThrows(StorageException.class, () -> openAndClose(v3, 5));
        try (Connection c = raw(file())) {
            exec(c, "PRAGMA foreign_keys = ON");
            exec(c, "BEGIN IMMEDIATE; DROP TABLE game_seats; DROP TABLE game_rounds; "
                    + "DELETE FROM schema_migrations WHERE version = 4; COMMIT;");
        }
        openAndClose(v3, 5);
        try (Connection c = raw(file())) {
            assertEquals(before, rows(c, queries));
            assertEquals("ok", string(c, "PRAGMA integrity_check"));
        }
        openAndClose(Migrations.ALL, 5);
    }

    @Test
    void gameTablesRejectInconsistentRows() throws Exception {
        openAndClose(Migrations.ALL, 5);
        try (Connection c = raw(file())) {
            exec(c, "PRAGMA foreign_keys = ON");
            exec(c, SEED);
            assertThrows(SQLException.class, () -> exec(c, round(ROUND, "PIG_RACE", "OPEN", "NULL", "9")));
            assertThrows(SQLException.class, () -> exec(c, round(ROUND, "PIG_RACE", "REFUNDED", "NULL", "NULL")));
            assertThrows(SQLException.class, () -> exec(c, round(ROUND, "PIG_RACE", "SETTLED", "NULL", "9")));
            exec(c, round(ROUND, "PIG_RACE", "OPEN", "NULL", "NULL"));
            assertThrows(SQLException.class, () -> exec(c, round(OTHER_ROUND, "PIG_RACE", "RUNNING", "NULL", "NULL")));
            exec(c, round(OTHER_ROUND, "CONNECT_FOUR", "RUNNING", "NULL", "NULL"));
            exec(c, round(THIRD_ROUND, "CONNECT_FOUR", "RUNNING", "NULL", "NULL"));

            assertThrows(SQLException.class, () -> exec(c, seat(ROUND, SELLER, 1, 0, "HELD", "NULL")));
            assertThrows(SQLException.class, () -> exec(c, seat(ROUND, SELLER, 1, 100, "HELD", "'LEFT'")));
            assertThrows(SQLException.class, () -> exec(c, seat(ROUND, SELLER, 1, 100, "PAID", "NULL")));
            assertThrows(SQLException.class, () -> exec(c, seat(ROUND, THIRD_ROUND, 1, 100, "HELD", "NULL")));
            exec(c, seat(ROUND, SELLER, 1, 100, "HELD", "NULL"));
            assertThrows(SQLException.class, () -> exec(c, seat(ROUND, SELLER, 2, 100, "HELD", "NULL")));
            assertThrows(SQLException.class, () -> exec(c, seat(ROUND, BUYER, 1, 100, "HELD", "NULL")));

            exec(c, "UPDATE game_rounds SET state = 'SETTLED', result = 1, resolved_at = 9 WHERE round_id = '" + ROUND + "'");
            exec(c, round(FOURTH_ROUND, "PIG_RACE", "OPEN", "NULL", "NULL"));
        }
    }

    @Test
    void verifierCountsHeldSeatsAsEscrowAndReportsThemInFinishedRounds() throws Exception {
        openAndClose(Migrations.ALL, 5);
        try (Connection c = raw(file())) {
            exec(c, """
                    INSERT INTO accounts(account_id, kind, name, balance, starting_granted, created_at, updated_at) VALUES
                      ('%1$s', 'PLAYER', 'Seller', 400, 1, 1, 1), ('%2$s', 'SYSTEM', 'mint', -500, 0, 1, 1),
                      ('%3$s', 'SYSTEM', 'escrow', 100, 0, 1, 1);
                    INSERT INTO ledger_tx(tx_seq, tx_id, type, idempotency_key, request_hash, reason, actor_id, created_at)
                      VALUES (1, 'tx-1', 'ADMIN_ADD', 'key-1', 'hash-1', 'seed', NULL, 1),
                        (2, 'tx-2', 'GAME_ESCROW', 'key-2', 'hash-2', 'stake', NULL, 1);
                    INSERT INTO ledger_entry(tx_seq, account_id, delta, balance_after) VALUES
                      (1, '%1$s', 500, 500), (1, '%2$s', -500, -500), (2, '%1$s', -100, 400), (2, '%3$s', 100, 100);
                    """.formatted(SELLER, SystemAccounts.MINT, SystemAccounts.ESCROW));
            List<String> missingSeat = LedgerVerifier.verify(c);
            assertEquals(1, missingSeat.size());
            assertTrue(missingSeat.get(0).startsWith("escrow balance 100 differs"), missingSeat.get(0));

            exec(c, round(ROUND, "PIG_RACE", "OPEN", "NULL", "NULL"));
            exec(c, seat(ROUND, SELLER, 1, 100, "HELD", "NULL"));
            assertEquals(List.of(), LedgerVerifier.verify(c));

            exec(c, "UPDATE game_rounds SET state = 'REFUNDED', resolved_at = 9");
            assertEquals(List.of("finished game round " + ROUND + " still has 1 held seats with stakes 100"),
                    LedgerVerifier.verify(c));
        }
    }

    private static String round(String id, String game, String state, String result, String resolvedAt) {
        return "INSERT INTO game_rounds(round_id, game, state, fee_bps, result, created_at, resolved_at) VALUES ('" + id
                + "', '" + game + "', '" + state + "', 0, " + result + ", 8, " + resolvedAt + ")";
    }

    private static String seat(String round, String account, int seatNo, long stake, String state, String reason) {
        return "INSERT INTO game_seats(round_id, account_id, seat_no, choice, stake, state, moves, reason) VALUES ('" + round
                + "', '" + account + "', " + seatNo + ", 1, " + stake + ", '" + state + "', 1, " + reason + ")";
    }

    private void assertUpgradeKeepsRows(int from, String extraSeed) throws Exception {
        List<Migration> old = Migrations.ALL.subList(0, from);
        openAndClose(old, 5);
        Map<String, String> queries;
        Map<String, List<String>> before;
        try (Connection c = raw(file())) {
            exec(c, SEED + extraSeed);
            queries = tableQueries(c);
            before = rows(c, queries);
        }
        assertEquals(4, before.get("listings").size());
        assertEquals(3, before.get("ledger_entry").size());

        openAndClose(Migrations.ALL, 5);

        try (Connection c = raw(file())) {
            assertEquals(before, rows(c, queries));
            assertEquals(Migrations.ALL.size(), count(c, "SELECT MAX(version) FROM schema_migrations"));
            assertEquals(0, count(c, "SELECT (SELECT COUNT(*) FROM game_rounds) + (SELECT COUNT(*) FROM game_seats)"));
            assertEquals(0, count(c, "SELECT COUNT(*) FROM pragma_foreign_key_check"));
            assertEquals("ok", string(c, "PRAGMA integrity_check"));
        }
        assertThrows(StorageException.class, () -> openAndClose(old, 5));

        Path backup = dir.resolve("economy.sqlite.v" + from + "-20261215100000.bak");
        assertEquals(List.of(backup), backups());
        Files.deleteIfExists(dir.resolve("economy.sqlite-wal"));
        Files.deleteIfExists(dir.resolve("economy.sqlite-shm"));
        Files.move(backup, file(), StandardCopyOption.REPLACE_EXISTING);
        openAndClose(old, 5);
        try (Connection c = raw(file())) {
            assertEquals(before, rows(c, queries));
            assertEquals(from, count(c, "SELECT MAX(version) FROM schema_migrations"));
        }
        openAndClose(Migrations.ALL, 5);
    }

    @Test
    void bundleAndNoticeRowsRejectAmountsBelowOne() throws Exception {
        openAndClose(Migrations.ALL, 5);
        try (Connection c = raw(file())) {
            exec(c, SEED);
            exec(c, "UPDATE listings SET bundle_size = 16 WHERE listing_id = 'stocked'");
            assertThrows(SQLException.class,
                    () -> exec(c, "UPDATE listings SET bundle_size = 0 WHERE listing_id = 'stocked'"));
            assertEquals(16, count(c, "SELECT bundle_size FROM listings WHERE listing_id = 'stocked'"));
            exec(c, notice(1, 16, 0));
            assertThrows(SQLException.class, () -> exec(c, notice(1, 16, 119)));
            exec(c, "DELETE FROM sale_notices");
            assertThrows(SQLException.class, () -> exec(c, notice(0, 16, 119)));
            assertThrows(SQLException.class, () -> exec(c, notice(1, 0, 119)));
            assertThrows(SQLException.class, () -> exec(c, notice(1, 16, -1)));
            assertEquals(0, count(c, "SELECT COUNT(*) FROM sale_notices"));
        }
    }

    private static String notice(int sales, int items, int income) {
        return "INSERT INTO sale_notices(seller_id, listing_id, buyer_id, sales, items, income, last_at) VALUES ('" + SELLER
                + "', 'stocked', '" + BUYER + "', " + sales + ", " + items + ", " + income + ", 26)";
    }

    /** One query per table over its current columns, so it still fits after a migration adds more. */
    private static Map<String, String> tableQueries(Connection c) throws SQLException {
        Map<String, String> queries = new TreeMap<>();
        try (Statement s = c.createStatement();
                ResultSet tables = s.executeQuery("SELECT t.name, group_concat('quote(' || i.name || ')', '||''|''||') "
                        + "FROM pragma_table_list t JOIN pragma_table_info(t.name) i WHERE t.schema = 'main' "
                        + "AND t.name NOT LIKE 'sqlite%' AND t.name <> 'schema_migrations' GROUP BY t.name")) {
            while (tables.next()) {
                queries.put(tables.getString(1), "SELECT " + tables.getString(2) + " FROM " + tables.getString(1)
                        + " ORDER BY 1");
            }
        }
        return queries;
    }

    private static Map<String, List<String>> rows(Connection c, Map<String, String> queries) throws SQLException {
        Map<String, List<String>> found = new TreeMap<>();
        for (Map.Entry<String, String> query : queries.entrySet()) {
            List<String> rows = new ArrayList<>();
            try (Statement s = c.createStatement(); ResultSet result = s.executeQuery(query.getValue())) {
                while (result.next()) {
                    rows.add(result.getString(1));
                }
            }
            found.put(query.getKey(), rows);
        }
        return found;
    }
}

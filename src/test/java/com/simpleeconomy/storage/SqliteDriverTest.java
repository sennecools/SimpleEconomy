package com.simpleeconomy.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqliteDriverTest {
    @TempDir
    Path dir;

    @Test
    void embeddedJarIsPackagedAsPlainResource() {
        assertNotNull(SqliteDriver.class.getResource("/" + SqliteDriver.EMBEDDED_JAR));
    }

    @Test
    void driverComesFromChildFirstLoaderEvenWhenParentHasSqlite() throws Exception {
        Driver driver = SqliteDriver.driver();
        assertInstanceOf(SqliteDriver.SqliteClassLoader.class, driver.getClass().getClassLoader());
        assertNotSame(org.sqlite.JDBC.class, driver.getClass());
        assertEquals("org.sqlite.JDBC", driver.getClass().getName());
        assertSame(driver, SqliteDriver.driver());
    }

    @Test
    void opensWalDatabaseRunsQueryAndCloses() throws Exception {
        Path file = dir.resolve("driver.sqlite");
        Connection connection = SqliteDriver.connect(file, new Properties());
        try (connection) {
            assertSame(SqliteDriver.driver().getClass().getClassLoader(), connection.getClass().getClassLoader());
            assertEquals("wal", StorageTestSupport.string(connection, "PRAGMA journal_mode = WAL"));
            StorageTestSupport.exec(connection, "CREATE TABLE t (v INTEGER NOT NULL)");
            StorageTestSupport.exec(connection, "INSERT INTO t (v) VALUES (20), (22)");
            assertEquals(42, StorageTestSupport.count(connection, "SELECT SUM(v) FROM t"));
        }
        assertTrue(connection.isClosed());
        assertTrue(Files.isRegularFile(file));
        try (Connection raw = StorageTestSupport.raw(file)) {
            assertEquals(2, StorageTestSupport.count(raw, "SELECT COUNT(*) FROM t"));
        }
    }

    @Test
    void readOnlyOpenModeRejectsWrites() throws Exception {
        Path file = dir.resolve("ro.sqlite");
        try (Connection writer = SqliteDriver.connect(file, new Properties())) {
            StorageTestSupport.exec(writer, "CREATE TABLE t (v INTEGER)");
        }
        Properties readOnly = new Properties();
        readOnly.setProperty("open_mode", "1");
        try (Connection reader = SqliteDriver.connect(file, readOnly)) {
            SQLException e = assertThrows(SQLException.class,
                    () -> StorageTestSupport.exec(reader, "INSERT INTO t (v) VALUES (1)"));
            assertEquals(8, e.getErrorCode() & 0xFF);
        }
    }
}

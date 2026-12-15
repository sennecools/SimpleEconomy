package com.simpleeconomy.storage;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Properties;

/** Loads sqlite-jdbc from a jar nested as a plain resource, so no loader ever sees a second org.sqlite module. */
final class SqliteDriver {
    static final String EMBEDDED_JAR = "META-INF/embedded/sqlite-jdbc.jar";
    private static final String DRIVER_CLASS = "org.sqlite.JDBC";

    private static volatile Driver driver;

    private SqliteDriver() {
    }

    static Connection connect(Path file, Properties properties) throws SQLException {
        String url = "jdbc:sqlite:" + file;
        Connection connection = driver().connect(url, properties);
        if (connection == null) {
            throw new SQLException("embedded SQLite driver rejected " + url);
        }
        return connection;
    }

    static Driver driver() throws SQLException {
        Driver loaded = driver;
        if (loaded == null) {
            synchronized (SqliteDriver.class) {
                loaded = driver;
                if (loaded == null) {
                    loaded = load();
                    driver = loaded;
                }
            }
        }
        return loaded;
    }

    private static Driver load() throws SQLException {
        try {
            Path jar = extract();
            ClassLoader loader = new SqliteClassLoader(jar.toUri().toURL(), SqliteDriver.class.getClassLoader());
            return (Driver) Class.forName(DRIVER_CLASS, true, loader).getDeclaredConstructor().newInstance();
        } catch (IOException | ReflectiveOperationException | LinkageError | ClassCastException e) {
            throw new SQLException("cannot load the embedded SQLite driver " + EMBEDDED_JAR, e);
        }
    }

    // A private per-JVM file: a shared cache in a world-writable temp dir could be swapped after verification.
    private static Path extract() throws IOException {
        try (InputStream in = SqliteDriver.class.getResourceAsStream("/" + EMBEDDED_JAR)) {
            if (in == null) {
                throw new IOException(EMBEDDED_JAR + " is not packaged with SimpleEconomy");
            }
            Path jar = Files.createTempFile("simpleeconomy-sqlite-jdbc-", ".jar");
            jar.toFile().deleteOnExit();
            Files.copy(in, jar, StandardCopyOption.REPLACE_EXISTING);
            return jar;
        }
    }

    static final class SqliteClassLoader extends URLClassLoader {
        static {
            registerAsParallelCapable();
        }

        SqliteClassLoader(URL jar, ClassLoader parent) {
            super("simpleeconomy-sqlite-jdbc", new URL[] {jar}, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("org.sqlite.")) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> type = findLoadedClass(name);
                if (type == null) {
                    type = findClass(name);
                }
                if (resolve) {
                    resolveClass(type);
                }
                return type;
            }
        }

        @Override
        public URL getResource(String name) {
            URL own = findResource(name);
            return own != null ? own : super.getResource(name);
        }
    }
}

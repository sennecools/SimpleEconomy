package com.simpleeconomy.storage;

import java.util.Objects;

public record Migration(int version, String name, String sql) {
    public Migration {
        if (version < 1) {
            throw new IllegalArgumentException("migration version must be >= 1: " + version);
        }
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(sql, "sql");
        if (name.isBlank() || sql.isBlank()) {
            throw new IllegalArgumentException("migration " + version + " needs a name and sql");
        }
    }
}

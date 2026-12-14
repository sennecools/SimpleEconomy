package com.simpleeconomy.storage;

import java.sql.Connection;
import java.sql.SQLException;

@FunctionalInterface
public interface ReadWork<T> {
    T run(Connection connection) throws SQLException;
}

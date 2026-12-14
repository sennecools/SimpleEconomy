package com.simpleeconomy.storage;

import java.sql.SQLException;

@FunctionalInterface
public interface TxWork<T> {
    T run(Tx tx) throws SQLException;
}

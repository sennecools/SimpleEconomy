package com.simpleeconomy.inventory;

import com.simpleeconomy.storage.Tx;

import java.sql.SQLException;
import java.util.Optional;

public interface ExchangeWork<R> {
    /** Runs before anything is taken. A value rejects; must not write. */
    Optional<R> check(Tx tx) throws SQLException;

    /** Moves the coins. A value rejects; must decide that before it writes. */
    Optional<R> settle(Tx tx) throws SQLException;
}

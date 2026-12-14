package com.simpleeconomy.inventory;

import com.simpleeconomy.storage.Tx;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

@FunctionalInterface
public interface DepositEffect<R> {
    DepositDecision<R> apply(Tx tx, UUID handoffId, List<ItemLine> taken) throws SQLException;
}

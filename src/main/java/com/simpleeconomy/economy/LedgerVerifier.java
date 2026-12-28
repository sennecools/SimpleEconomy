package com.simpleeconomy.economy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

public final class LedgerVerifier {

    private LedgerVerifier() {
    }

    public static List<String> verify(Connection c) throws SQLException {
        List<String> problems = new ArrayList<>();
        checkSupply(c, problems);
        checkTransactions(c, problems);
        checkBalances(c, problems);
        checkEscrow(c, problems);
        return List.copyOf(problems);
    }

    static List<String> verifyStartup(Connection c) throws SQLException {
        List<String> problems = new ArrayList<>();
        checkSupply(c, problems);
        checkEscrow(c, problems);
        return List.copyOf(problems);
    }

    private static void checkSupply(Connection c, List<String> problems) throws SQLException {
        long sum = single(c, "SELECT COALESCE(SUM(balance), 0) FROM accounts");
        if (sum != 0) {
            problems.add("sum of account balances is " + sum + ", expected 0");
        }
    }

    private static void checkTransactions(Connection c, List<String> problems) throws SQLException {
        try (PreparedStatement statement = c.prepareStatement(
                "SELECT t.tx_id, t.type, COALESCE(SUM(e.delta), 0), COUNT(e.entry_id) FROM ledger_tx t "
                        + "LEFT JOIN ledger_entry e ON e.tx_seq = t.tx_seq GROUP BY t.tx_seq "
                        + "HAVING COALESCE(SUM(e.delta), 0) <> 0 OR (COUNT(e.entry_id) = 0 AND t.type <> 'ADMIN_SET')");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                problems.add("transaction " + rows.getString(1) + " (" + rows.getString(2) + ") has " + rows.getLong(4)
                        + " entries summing to " + rows.getLong(3));
            }
        }
    }

    private static void checkBalances(Connection c, List<String> problems) throws SQLException {
        try (PreparedStatement statement = c.prepareStatement(
                "SELECT a.account_id, a.balance, COALESCE((SELECT e.balance_after FROM ledger_entry e "
                        + "WHERE e.account_id = a.account_id ORDER BY e.entry_id DESC LIMIT 1), 0) AS latest "
                        + "FROM accounts a WHERE a.balance <> latest");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                problems.add("account " + rows.getString(1) + " balance " + rows.getLong(2)
                        + " differs from latest ledger balance " + rows.getLong(3));
            }
        }
    }

    private static void checkEscrow(Connection c, List<String> problems) throws SQLException {
        long escrow = single(c, "SELECT COALESCE((SELECT balance FROM accounts WHERE account_id = '"
                + SystemAccounts.ESCROW + "'), 0)");
        long held = single(c, "SELECT (SELECT COALESCE(SUM(stake), 0) FROM coinflip_challenges WHERE state = 'OPEN') "
                + "+ (SELECT COALESCE(SUM(escrow_remaining), 0) FROM buy_orders WHERE state = 'OPEN') "
                + "+ (SELECT COALESCE(SUM(stake), 0) FROM game_seats WHERE state = 'HELD')");
        if (escrow != held) {
            problems.add("escrow balance " + escrow + " differs from open coinflip stakes, buy order escrow and held game stakes "
                    + held);
        }
        try (PreparedStatement statement = c.prepareStatement(
                "SELECT s.round_id, COUNT(*), SUM(s.stake) FROM game_seats s JOIN game_rounds r ON r.round_id = s.round_id "
                        + "WHERE s.state = 'HELD' AND r.state IN ('SETTLED','REFUNDED') GROUP BY s.round_id");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                problems.add("finished game round " + rows.getString(1) + " still has " + rows.getLong(2)
                        + " held seats with stakes " + rows.getLong(3));
            }
        }
    }

    private static long single(Connection c, String sql) throws SQLException {
        try (PreparedStatement statement = c.prepareStatement(sql); ResultSet rows = statement.executeQuery()) {
            rows.next();
            return rows.getLong(1);
        }
    }
}

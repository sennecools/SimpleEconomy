package com.simpleeconomy.storage;

import java.sql.Connection;

public interface Tx {
    Connection connection();

    long now();

    void afterCommit(Runnable hook);

    void setRollbackOnly();
}

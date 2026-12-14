package com.simpleeconomy.config;

public record StorageSettings(int writerQueueCapacity, int readerQueueCapacity, int busyTimeoutMillis,
        long slowOperationWarnMillis, int shutdownTimeoutSeconds, int backupsToKeep) {

    public StorageSettings {
        Checks.atLeast("storage.writerQueueCapacity", writerQueueCapacity, 16);
        Checks.atLeast("storage.readerQueueCapacity", readerQueueCapacity, 16);
        Checks.atLeast("storage.busyTimeoutMillis", busyTimeoutMillis, 0);
        Checks.atLeast("storage.slowOperationWarnMillis", slowOperationWarnMillis, 0);
        Checks.atLeast("storage.shutdownTimeoutSeconds", shutdownTimeoutSeconds, 1);
        Checks.atLeast("storage.backupsToKeep", backupsToKeep, 1);
    }
}

package com.simpleeconomy.storage;

public record DbMetrics(DbExecutor.State state, int queueDepth, int queueCapacity, long submitted, long completed,
        long rejected, long failed, long lastLatencyMicros, long maxLatencyMicros) {
}

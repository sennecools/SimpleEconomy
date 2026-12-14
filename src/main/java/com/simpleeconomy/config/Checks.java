package com.simpleeconomy.config;

final class Checks {

    private Checks() {
    }

    static <T> T required(String path, T value) {
        if (value == null) {
            throw invalid(path, "is required");
        }
        return value;
    }

    static void atLeast(String path, long value, long min) {
        if (value < min) {
            throw invalid(path, "must be at least " + min);
        }
    }

    static void within(String path, long value, long min, long max) {
        if (value < min || value > max) {
            throw invalid(path, "must be within " + min + ".." + max);
        }
    }

    static IllegalArgumentException invalid(String path, String problem) {
        return new IllegalArgumentException(path + ": " + problem);
    }
}

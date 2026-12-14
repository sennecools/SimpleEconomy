package com.simpleeconomy.config;

import java.util.List;

public record ReloadResult(boolean applied, List<String> errors, List<String> restartRequired) {

    public ReloadResult {
        errors = List.copyOf(errors);
        restartRequired = List.copyOf(restartRequired);
    }
}

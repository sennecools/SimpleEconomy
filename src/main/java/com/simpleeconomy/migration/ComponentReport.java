package com.simpleeconomy.migration;

import java.util.Objects;

public record ComponentReport(String component, boolean alreadyImported, int records, int imported, int skipped,
                              long totalMinor) {
    public ComponentReport {
        Objects.requireNonNull(component, "component");
    }
}

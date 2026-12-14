package com.simpleeconomy.migration;

import java.util.List;
import java.util.Objects;

public record ImportReport(boolean dryRun, List<ComponentReport> components, List<String> discrepancies) {
    public ImportReport {
        components = List.copyOf(components);
        discrepancies = List.copyOf(Objects.requireNonNull(discrepancies, "discrepancies"));
    }
}

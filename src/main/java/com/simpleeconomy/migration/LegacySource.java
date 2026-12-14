package com.simpleeconomy.migration;

import com.simpleeconomy.migration.LegacyData.ComponentData;

import java.util.List;
import java.util.Objects;

/** Result of reading one v1 file. */
public sealed interface LegacySource {
    LegacyComponent component();

    record Missing(LegacyComponent component) implements LegacySource {
    }

    record Unreadable(LegacyComponent component, String sha256, String error) implements LegacySource {
    }

    /** {@code unreadableRecords} entries could not be parsed and are listed in {@code problems}. */
    record Loaded(LegacyComponent component, String sha256, ComponentData data, int unreadableRecords,
                  List<String> problems) implements LegacySource {
        public Loaded {
            Objects.requireNonNull(component, "component");
            Objects.requireNonNull(sha256, "sha256");
            Objects.requireNonNull(data, "data");
            problems = List.copyOf(problems);
        }

        public int records() {
            return data.records() + unreadableRecords;
        }
    }
}

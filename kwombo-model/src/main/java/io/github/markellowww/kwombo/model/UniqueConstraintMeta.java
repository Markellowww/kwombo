package io.github.markellowww.kwombo.model;

import java.util.List;
import java.util.Objects;

/**
 * UNIQUE constraint over one or more columns (composite uniqueness included).
 * Used as a key by the uniqueness tracker during generation.
 */
public record UniqueConstraintMeta(String name, List<String> columns) {

    public UniqueConstraintMeta {
        Objects.requireNonNull(name, "name");
        columns = List.copyOf(columns);
    }
}
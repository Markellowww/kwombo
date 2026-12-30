package io.github.markellowww.kwombo.model;

import java.util.Objects;

/**
 * Fully qualified table identifier: schema + name. Used as a key in maps and graphs,
 * since the same table name may exist in different schemas.
 */
public record TableRef(String schema, String name) {

    public TableRef {
        Objects.requireNonNull(schema, "schema");
        Objects.requireNonNull(name, "name");
    }
}
package io.github.markellowww.kwombo.model;

import java.util.Map;
import java.util.Objects;

/**
 * Immutable in-memory snapshot of a database schema, returned by the introspector.
 * A map keyed by {@link TableRef} gives O(1) lookup when following FK edges.
 */
public record SchemaModel(Map<TableRef, TableMeta> tables) {

    public SchemaModel {
        Objects.requireNonNull(tables, "tables");
        tables = Map.copyOf(tables);
    }

    /** Returns the table metadata, or {@code null} if the ref is not present in the schema. */
    public TableMeta get(TableRef ref) {
        return tables.get(ref);
    }
}
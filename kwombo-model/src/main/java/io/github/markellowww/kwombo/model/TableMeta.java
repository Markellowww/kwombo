package io.github.markellowww.kwombo.model;

import java.util.List;
import java.util.Objects;

/**
 * Aggregate of everything known about one table. {@code outgoingFks} drive the
 * dependency graph; {@code incomingFks} are precomputed by the introspector
 * (reverse direction, used for display and future features).
 */
public record TableMeta(
    TableRef ref,
    List<ColumnMeta> columns,
    List<String> primaryKeyColumns,
    List<ForeignKeyMeta> outgoingFks,
    List<ForeignKeyMeta> incomingFks,
    List<UniqueConstraintMeta> uniqueConstraints
) {

    public TableMeta {
        Objects.requireNonNull(ref, "ref");
        columns = List.copyOf(columns);
        primaryKeyColumns = List.copyOf(primaryKeyColumns);
        outgoingFks = List.copyOf(outgoingFks);
        incomingFks = List.copyOf(incomingFks);
        uniqueConstraints = List.copyOf(uniqueConstraints);
    }

    /**
     * Finds a column by name.
     *
     * @throws IllegalArgumentException if no column with the given name exists in this table
     */
    public ColumnMeta columnByName(String name) {
        Objects.requireNonNull(name, "name");
        return columns.stream()
            .filter(column -> column.name().equals(name))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException(
                "Column '" + name + "' not found in table " + ref.schema() + "." + ref.name()));
    }
}
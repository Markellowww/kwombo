package io.github.markellowww.kwombo.model;

import java.util.List;
import java.util.Objects;

/**
 * Foreign key: an edge of the dependency graph. Columns are lists because a FK may be
 * composite; {@code sourceColumns} and {@code targetColumns} are positionally paired.
 */
public record ForeignKeyMeta(
    String constraintName,
    TableRef sourceTable,
    List<String> sourceColumns,
    TableRef targetTable,
    List<String> targetColumns
) {

    public ForeignKeyMeta {
        Objects.requireNonNull(constraintName, "constraintName");
        Objects.requireNonNull(sourceTable, "sourceTable");
        Objects.requireNonNull(targetTable, "targetTable");
        sourceColumns = List.copyOf(sourceColumns);
        targetColumns = List.copyOf(targetColumns);
    }

    /**
     * A FK is nullable only if <em>all</em> its source columns allow NULL.
     * Used by the planner to decide whether the parent table must be populated.
     */
    public boolean isNullable(TableMeta sourceTableMeta) {
        Objects.requireNonNull(sourceTableMeta, "sourceTableMeta");
        return sourceColumns.stream()
            .allMatch(column -> sourceTableMeta.columnByName(column).nullable());
    }
}
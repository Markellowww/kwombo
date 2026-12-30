package io.github.markellowww.kwombo.model;

import java.sql.JDBCType;
import java.util.List;
import java.util.Objects;

/**
 * Metadata of a single column; every field drives a generation decision
 * (type-based generator, size/scale limits, NULL handling, defaults, CHECK narrowing).
 *
 * <p>{@code nativeTypeName} and {@code defaultValueExpr} may be {@code null}
 * (unknown native type / no DEFAULT clause). {@code checks} is never {@code null};
 * an empty list means no CHECK constraints attributed to this column.
 */
public record ColumnMeta(
    String name,
    JDBCType sqlType,
    String nativeTypeName,
    int size,
    int scale,
    boolean nullable,
    boolean autoIncrement,
    String defaultValueExpr,
    List<CheckConstraint> checks
) {

    public ColumnMeta {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(sqlType, "sqlType");
        checks = List.copyOf(checks);
    }
}
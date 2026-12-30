package io.github.markellowww.kwombo.core.spi;

import io.github.markellowww.kwombo.model.ColumnMeta;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.List;

/**
 * SPI of a SQL dialect (plan §4.1). Discovered via {@link java.util.ServiceLoader}
 * by {@link DialectRegistry}; core never references concrete dialect classes.
 *
 * <p>IT-2 uses {@link #id()}, {@link #supports(DatabaseMetaData)},
 * {@link #checkConstraintReader()} and identifier/literal formatting.
 * The deferred-constraint methods carry safe defaults ({@code NONE} / empty lists)
 * and are overridden by dialects when the export layer (IT-6) needs them.
 */
public interface SqlDialect {

    /** Stable dialect id: {@code "postgresql" | "mysql" | "oracle" | "generic"}. */
    String id();

    /** Whether this dialect handles the database behind the given metadata (product name). */
    boolean supports(DatabaseMetaData metadata) throws SQLException;

    /** Reader of raw table-level CHECK constraints; NoOp for unsupported databases. */
    CheckConstraintReader checkConstraintReader();

    /** Quotes an identifier for SQL output ({@code "..."} for PG/Oracle, backticks for MySQL). */
    String quoteIdentifier(String identifier);

    /**
     * Formats a value as a SQL literal: strings escaped ({@code ' -> ''}),
     * dates/timestamps ISO, {@code NULL}, booleans as {@code TRUE}/{@code FALSE}.
     * The column is passed for dialect-specific formatting decisions (IT-6+).
     */
    String formatLiteral(Object value, ColumnMeta column);

    /** Whether multi-row {@code INSERT ... VALUES (...), (...)} is supported (Oracle &lt; 23ai: false). */
    default boolean supportsMultiRowValues() {
        return true;
    }

    /** Level of deferred-constraint support (plan §4.3). */
    default DeferredConstraintSupport deferredSupport() {
        return DeferredConstraintSupport.NONE;
    }

    /** Statements opening deferred-constraint mode for a script/session (plan §4.3). */
    default List<String> beginDeferredStatements(Connection connection) throws SQLException {
        return List.of();
    }

    /** Statements restoring constraint checking after the deferred block (plan §4.3). */
    default List<String> endDeferredStatements(Connection connection) throws SQLException {
        return List.of();
    }

    /** How a dialect can defer constraint checking (plan §4.3). */
    enum DeferredConstraintSupport {
        /** No deferring: non-nullable cycles are unresolvable. */
        NONE,
        /** Only constraints declared DEFERRABLE can be deferred (PostgreSQL, Oracle). */
        DEFERRABLE_ONLY,
        /** Session-wide switch of constraint checking (MySQL FOREIGN_KEY_CHECKS). */
        SESSION_SWITCH
    }
}
package io.github.markellowww.kwombo.core.spi;

import io.github.markellowww.kwombo.model.ColumnMeta;

import java.sql.DatabaseMetaData;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * ANSI fallback dialect for databases without a dedicated kwombo dialect (plan §4.1):
 * double-quoted identifiers, ANSI literals, no CHECK reading (NoOp + WARN),
 * no deferred-constraint support — non-nullable cycles stay unresolvable.
 */
public final class GenericDialect implements SqlDialect {

    /** Shared stateless instance, also used as the {@link DialectRegistry} fallback. */
    public static final GenericDialect INSTANCE = new GenericDialect();

    private GenericDialect() {
    }

    @Override
    public String id() {
        return "generic";
    }

    @Override
    public boolean supports(DatabaseMetaData metadata) {
        // Never claims a database: the registry uses this dialect only as a fallback.
        return false;
    }

    @Override
    public CheckConstraintReader checkConstraintReader() {
        return NoOpCheckConstraintReader.INSTANCE;
    }

    @Override
    public String quoteIdentifier(String identifier) {
        Objects.requireNonNull(identifier, "identifier");
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }

    @Override
    public String formatLiteral(Object value, ColumnMeta column) {
        if (value == null) {
            return "NULL";
        }
        if (value instanceof Boolean b) {
            return b ? "TRUE" : "FALSE";
        }
        if (value instanceof Number n) {
            return n.toString();
        }
        if (value instanceof LocalDate date) {
            return "DATE '" + date.format(DateTimeFormatter.ISO_LOCAL_DATE) + "'";
        }
        if (value instanceof LocalDateTime dateTime) {
            return "TIMESTAMP '" + dateTime.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME) + "'";
        }
        if (value instanceof LocalTime time) {
            return "TIME '" + time.format(DateTimeFormatter.ISO_LOCAL_TIME) + "'";
        }
        return quoteString(value.toString());
    }

    /** ANSI string literal: single quotes, embedded quotes doubled ({@code ' -> ''}). */
    public static String quoteString(String value) {
        Objects.requireNonNull(value, "value");
        return '\'' + value.replace("'", "''") + '\'';
    }
}
package io.github.markellowww.kwombo.dialect.postgres;

import io.github.markellowww.kwombo.core.spi.CheckConstraintReader;
import io.github.markellowww.kwombo.core.spi.GenericDialect;
import io.github.markellowww.kwombo.core.spi.SqlDialect;
import io.github.markellowww.kwombo.model.ColumnMeta;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * PostgreSQL dialect (plan §4.1): double-quoted identifiers, ANSI literals
 * (PG accepts {@code DATE '...'}/{@code TIMESTAMP '...'}), CHECK reading via
 * {@link PostgresCheckConstraintReader}, deferred constraints only for
 * constraints declared DEFERRABLE ({@code SET CONSTRAINTS ALL DEFERRED}).
 *
 * <p>Registered through {@code META-INF/services/io.github.markellowww.kwombo.core.spi.SqlDialect}.
 */
public final class PostgresDialect implements SqlDialect {

    /** Shared stateless instance (also used in tests without ServiceLoader). */
    public static final PostgresDialect INSTANCE = new PostgresDialect();

    /** No-arg constructor required by ServiceLoader. */
    public PostgresDialect() {
    }

    @Override
    public String id() {
        return "postgresql";
    }

    @Override
    public boolean supports(DatabaseMetaData metadata) throws SQLException {
        String product = metadata.getDatabaseProductName();
        return product != null && product.toLowerCase(Locale.ROOT).contains("postgresql");
    }

    @Override
    public CheckConstraintReader checkConstraintReader() {
        return PostgresCheckConstraintReader.INSTANCE;
    }

    @Override
    public String quoteIdentifier(String identifier) {
        Objects.requireNonNull(identifier, "identifier");
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }

    @Override
    public String formatLiteral(Object value, ColumnMeta column) {
        // PG literals are ANSI — same rules as the generic dialect.
        return GenericDialect.INSTANCE.formatLiteral(value, column);
    }

    @Override
    public DeferredConstraintSupport deferredSupport() {
        return DeferredConstraintSupport.DEFERRABLE_ONLY;
    }

    @Override
    public List<String> beginDeferredStatements(Connection connection) {
        // Must run inside a transaction; only DEFERRABLE constraints are affected (plan §4.3).
        return List.of("SET CONSTRAINTS ALL DEFERRED");
    }

    @Override
    public List<String> endDeferredStatements(Connection connection) {
        return List.of("SET CONSTRAINTS ALL IMMEDIATE");
    }
}
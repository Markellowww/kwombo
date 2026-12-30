package io.github.markellowww.kwombo.core.spi;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.ServiceLoader;

/**
 * Discovers {@link SqlDialect} implementations via {@link ServiceLoader} (plan §4.1).
 * {@link #resolve(Connection)} walks the providers and returns the first one whose
 * {@code supports(...)} is true; if none matches, falls back to {@link GenericDialect}
 * (ANSI literals, NoOp CHECK reader — the fact is logged as WARN).
 */
public final class DialectRegistry {

    private static final Logger LOG = LoggerFactory.getLogger(DialectRegistry.class);

    private final List<SqlDialect> dialects;

    /** Loads all dialects registered in {@code META-INF/services} on the classpath. */
    public DialectRegistry() {
        this(loadDialects());
    }

    /** Explicit dialect list (tests, embedded usage without ServiceLoader files). */
    public DialectRegistry(List<SqlDialect> dialects) {
        this.dialects = List.copyOf(dialects);
    }

    private static List<SqlDialect> loadDialects() {
        List<SqlDialect> loaded = new ArrayList<>();
        for (SqlDialect dialect : ServiceLoader.load(SqlDialect.class)) {
            loaded.add(dialect);
        }
        return loaded;
    }

    /** All registered dialects (fallback {@link GenericDialect} not included). */
    public List<SqlDialect> dialects() {
        return dialects;
    }

    /**
     * Resolves the dialect for the database behind the connection:
     * first registered dialect with {@code supports(md) == true}, else {@link GenericDialect}.
     */
    public SqlDialect resolve(Connection connection) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        var metadata = connection.getMetaData();
        for (SqlDialect dialect : dialects) {
            if (dialect.supports(metadata)) {
                return dialect;
            }
        }
        LOG.warn("No dialect registered for database '{}' — falling back to GenericDialect "
                + "(CHECK constraints will not be read)", metadata.getDatabaseProductName());
        return GenericDialect.INSTANCE;
    }
}
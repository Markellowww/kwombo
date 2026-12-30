package io.github.markellowww.kwombo.dialect.postgres;

import io.github.markellowww.kwombo.core.spi.SqlDialect;
import io.github.markellowww.kwombo.model.ColumnMeta;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.DatabaseMetaData;
import java.sql.JDBCType;
import java.time.LocalDate;
import java.util.List;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests of PostgresDialect: supports(), quoting, ANSI literals, SPI registration. */
class PostgresDialectTest {

    private static final ColumnMeta COLUMN = new ColumnMeta(
            "status", JDBCType.VARCHAR, "varchar", 10, 0, false, false, "'NEW'", List.of());

    private static DatabaseMetaData metadataWithProduct(String productName) {
        return (DatabaseMetaData) Proxy.newProxyInstance(
                PostgresDialectTest.class.getClassLoader(),
                new Class<?>[]{DatabaseMetaData.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getDatabaseProductName" -> productName;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test
    void supportsPostgresProductNameOnly() throws Exception {
        PostgresDialect dialect = PostgresDialect.INSTANCE;
        assertEquals("postgresql", dialect.id());
        assertTrue(dialect.supports(metadataWithProduct("PostgreSQL")));
        assertFalse(dialect.supports(metadataWithProduct("MySQL")));
        assertFalse(dialect.supports(metadataWithProduct("H2")));
        assertFalse(dialect.supports(metadataWithProduct(null)));
    }

    @Test
    void quotesIdentifiersWithDoubleQuotes() {
        assertEquals("\"order_items\"", PostgresDialect.INSTANCE.quoteIdentifier("order_items"));
        assertEquals("\"a\"\"b\"", PostgresDialect.INSTANCE.quoteIdentifier("a\"b"));
    }

    @Test
    void formatsAnsiLiterals() {
        PostgresDialect dialect = PostgresDialect.INSTANCE;
        assertEquals("NULL", dialect.formatLiteral(null, COLUMN));
        assertEquals("'O''Brien'", dialect.formatLiteral("O'Brien", COLUMN));
        assertEquals("TRUE", dialect.formatLiteral(true, COLUMN));
        assertEquals("18", dialect.formatLiteral(18, COLUMN));
        assertEquals("DATE '2026-12-30'", dialect.formatLiteral(LocalDate.of(2026, 12, 30), COLUMN));
    }

    @Test
    void deferredSupportIsDeferrableOnly() throws Exception {
        PostgresDialect dialect = PostgresDialect.INSTANCE;
        assertEquals(SqlDialect.DeferredConstraintSupport.DEFERRABLE_ONLY, dialect.deferredSupport());
        assertTrue(dialect.supportsMultiRowValues());
        assertEquals(List.of("SET CONSTRAINTS ALL DEFERRED"), dialect.beginDeferredStatements(null));
        assertEquals(List.of("SET CONSTRAINTS ALL IMMEDIATE"), dialect.endDeferredStatements(null));
        assertSame(PostgresCheckConstraintReader.INSTANCE, dialect.checkConstraintReader());
    }

    @Test
    void registeredViaServiceLoader() {
        boolean found = false;
        for (SqlDialect dialect : ServiceLoader.load(SqlDialect.class)) {
            if (dialect instanceof PostgresDialect) {
                found = true;
            }
        }
        assertTrue(found, "PostgresDialect must be registered in META-INF/services");
    }
}
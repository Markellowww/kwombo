package io.github.markellowww.kwombo.core.spi;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AC-8 (unit part): DialectRegistry falls back to GenericDialect when no registered
 * dialect supports the database; picks the first supporting dialect otherwise.
 * Connection/DatabaseMetaData are minimal JDK proxies — no mocking library, no DB.
 */
class DialectRegistryTest {

    /** Minimal Connection proxy answering only getMetaData(). */
    private static Connection connectionWithProduct(String productName) {
        DatabaseMetaData metadata = (DatabaseMetaData) Proxy.newProxyInstance(
                DialectRegistryTest.class.getClassLoader(),
                new Class<?>[]{DatabaseMetaData.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getDatabaseProductName" -> productName;
                    case "toString" -> "DatabaseMetaData[" + productName + "]";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return (Connection) Proxy.newProxyInstance(
                DialectRegistryTest.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMetaData" -> metadata;
                    case "toString" -> "Connection[" + productName + "]";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test
    void unsupportedDatabaseFallsBackToGenericDialect() throws Exception {
        DialectRegistry registry = new DialectRegistry(List.of());
        SqlDialect resolved = registry.resolve(connectionWithProduct("Some Unknown DB"));
        assertSame(GenericDialect.INSTANCE, resolved, "AC-8: fallback must be GenericDialect");
        assertTrue(resolved.checkConstraintReader() instanceof NoOpCheckConstraintReader);
    }

    @Test
    void firstSupportingDialectWins() throws Exception {
        SqlDialect picky = new SqlDialect() {
            @Override
            public String id() {
                return "test-dialect";
            }

            @Override
            public boolean supports(DatabaseMetaData metadata) throws java.sql.SQLException {
                return "Test DB".equals(metadata.getDatabaseProductName());
            }

            @Override
            public CheckConstraintReader checkConstraintReader() {
                return NoOpCheckConstraintReader.INSTANCE;
            }

            @Override
            public String quoteIdentifier(String identifier) {
                return identifier;
            }

            @Override
            public String formatLiteral(Object value, io.github.markellowww.kwombo.model.ColumnMeta column) {
                return String.valueOf(value);
            }
        };
        DialectRegistry registry = new DialectRegistry(List.of(GenericDialect.INSTANCE, picky));
        assertSame(picky, registry.resolve(connectionWithProduct("Test DB")));
        assertSame(GenericDialect.INSTANCE, registry.resolve(connectionWithProduct("Other DB")));
    }

    @Test
    void serviceLoaderConstructorWorksWithoutProviders() throws Exception {
        // kwombo-core has no dialect modules on its classpath: registry is empty, fallback works.
        DialectRegistry registry = new DialectRegistry();
        assertTrue(registry.dialects().isEmpty(),
                "core must not bundle concrete dialects (plan §3.2)");
        assertSame(GenericDialect.INSTANCE, registry.resolve(connectionWithProduct("Anything")));
    }
}
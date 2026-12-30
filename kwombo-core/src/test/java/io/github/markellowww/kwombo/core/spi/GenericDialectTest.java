package io.github.markellowww.kwombo.core.spi;

import io.github.markellowww.kwombo.model.CheckConstraint;
import io.github.markellowww.kwombo.model.ColumnMeta;
import io.github.markellowww.kwombo.model.TableRef;
import org.junit.jupiter.api.Test;

import java.sql.JDBCType;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AC-8 (unit part): GenericDialect + NoOpCheckConstraintReader — empty CHECK list,
 * no exception; ANSI quoting/literals; safe deferred defaults.
 * WARN logging goes through SLF4J (visible with slf4j-simple on the test classpath).
 */
class GenericDialectTest {

    private static final ColumnMeta COLUMN = new ColumnMeta(
            "name", JDBCType.VARCHAR, "varchar", 100, 0, true, false, null, List.of());

    @Test
    void genericDialectIdentityAndDefaults() throws Exception {
        GenericDialect dialect = GenericDialect.INSTANCE;
        assertEquals("generic", dialect.id());
        assertFalse(dialect.supports(null), "generic dialect never claims a database");
        assertTrue(dialect.supportsMultiRowValues());
        assertEquals(SqlDialect.DeferredConstraintSupport.NONE, dialect.deferredSupport());
        assertTrue(dialect.beginDeferredStatements(null).isEmpty());
        assertTrue(dialect.endDeferredStatements(null).isEmpty());
        assertSame(NoOpCheckConstraintReader.INSTANCE, dialect.checkConstraintReader());
    }

    @Test
    void noOpReaderReturnsEmptyListWithoutThrowing() throws Exception {
        List<CheckConstraint> checks = NoOpCheckConstraintReader.INSTANCE
                .read(null, new TableRef("public", "customers"));
        assertTrue(checks.isEmpty(), "NoOp reader must return an empty list (AC-8)");
    }

    @Test
    void quoteIdentifierDoublesEmbeddedQuotes() {
        assertEquals("\"customers\"", GenericDialect.INSTANCE.quoteIdentifier("customers"));
        assertEquals("\"weird\"\"name\"", GenericDialect.INSTANCE.quoteIdentifier("weird\"name"));
    }

    @Test
    void formatLiteralFollowsAnsiRules() {
        GenericDialect dialect = GenericDialect.INSTANCE;
        assertEquals("NULL", dialect.formatLiteral(null, COLUMN));
        assertEquals("TRUE", dialect.formatLiteral(Boolean.TRUE, COLUMN));
        assertEquals("FALSE", dialect.formatLiteral(Boolean.FALSE, COLUMN));
        assertEquals("42", dialect.formatLiteral(42, COLUMN));
        assertEquals("3.14", dialect.formatLiteral(3.14, COLUMN));
        assertEquals("'plain'", dialect.formatLiteral("plain", COLUMN));
        assertEquals("'O''Brien'", dialect.formatLiteral("O'Brien", COLUMN));
        assertEquals("DATE '2026-12-30'", dialect.formatLiteral(LocalDate.of(2026, 12, 30), COLUMN));
        assertEquals("TIMESTAMP '2026-12-30T10:15:30'",
                dialect.formatLiteral(LocalDateTime.of(2026, 12, 30, 10, 15, 30), COLUMN));
    }
}
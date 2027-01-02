package io.github.markellowww.kwombo.core.generation;

import io.github.markellowww.kwombo.model.CheckConstraint;
import io.github.markellowww.kwombo.model.ColumnMeta;

import java.sql.JDBCType;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Shared builders for generation unit tests: columns with CHECKs / size / scale and
 * small assertion helpers over the sealed {@link CheckRange}.
 */
final class GenerationTestSupport {

    private GenerationTestSupport() {
    }

    static ColumnMeta column(String name, JDBCType type, int size, int scale, CheckConstraint... checks) {
        return new ColumnMeta(name, type, type.getName().toLowerCase(), size, scale, false, false, null, List.of(checks));
    }

    static ColumnMeta varchar(String name, int size, CheckConstraint... checks) {
        return column(name, JDBCType.VARCHAR, size, 0, checks);
    }

    static ColumnMeta integer(String name, CheckConstraint... checks) {
        return column(name, JDBCType.INTEGER, 10, 0, checks);
    }

    static CheckConstraint check(String expression) {
        return new CheckConstraint("chk_" + Math.abs(expression.hashCode()), expression);
    }

    static CheckRange.Range range(CheckRange parsed) {
        return assertInstanceOf(CheckRange.Range.class, parsed);
    }

    static CheckRange.InList inList(CheckRange parsed) {
        return assertInstanceOf(CheckRange.InList.class, parsed);
    }

    static void assertUnparsed(String expression) {
        assertNull(SimpleCheckParser.parse(expression), "expected fallback for: " + expression);
    }

    static void assertBound(String expected, java.math.BigDecimal actual) {
        assertEquals(0, new java.math.BigDecimal(expected).compareTo(actual),
                "expected " + expected + " but was " + actual);
    }

    static void assertConflicting(String expression) {
        assertThrows(IllegalStateException.class, () -> SimpleCheckParser.parse(expression));
    }
}
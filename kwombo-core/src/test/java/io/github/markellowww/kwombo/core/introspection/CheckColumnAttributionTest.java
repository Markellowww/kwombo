package io.github.markellowww.kwombo.core.introspection;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Minimal single-column CHECK attribution (IT-2): simple patterns land on the right
 * column; complex/multi-column expressions return null (caller logs WARN, IT-4 parser).
 * Expression samples mirror what {@code pg_get_constraintdef} returns on PostgreSQL
 * (casts, IN rewritten to {@code = ANY (ARRAY[...])}, BETWEEN rewritten to AND).
 */
class CheckColumnAttributionTest {

    private static final Set<String> COLUMNS =
            Set.of("age", "status", "quantity", "score", "price", "full_name");

    @Test
    void comparisonPatternsAttributeToColumn() {
        assertEquals("age", CheckColumnAttribution.attribute("CHECK ((age >= 18))", COLUMNS));
        assertEquals("price", CheckColumnAttribution.attribute("CHECK ((price >= (0)::numeric))", COLUMNS));
        assertEquals("age", CheckColumnAttribution.attribute("(age > 0)", COLUMNS));
        assertEquals("age", CheckColumnAttribution.attribute("age <= 120", COLUMNS));
        assertEquals("status", CheckColumnAttribution.attribute("status = 'NEW'", COLUMNS));
        assertEquals("score", CheckColumnAttribution.attribute("CHECK ((score <> 0))", COLUMNS));
    }

    @Test
    void betweenAndInPatternsAttributeToColumn() {
        assertEquals("score", CheckColumnAttribution.attribute("CHECK ((score BETWEEN 0 AND 100))", COLUMNS));
        assertEquals("status",
                CheckColumnAttribution.attribute("CHECK ((status IN ('NEW', 'DONE')))", COLUMNS));
    }

    @Test
    void pgNormalizedInAsAnyArrayAttributesToColumn() {
        // pg_get_constraintdef renders IN as = ANY with a column cast (AC-7 on real PG).
        assertEquals("status", CheckColumnAttribution.attribute(
                "CHECK (((status)::text = ANY ((ARRAY['NEW'::character varying, "
                        + "'DONE'::character varying])::text[])))",
                COLUMNS));
    }

    @Test
    void pgNormalizedBetweenAsAndConjunctionAttributesToSameColumn() {
        // PG renders BETWEEN as two comparisons glued by AND — same single column: attributed.
        assertEquals("quantity",
                CheckColumnAttribution.attribute("CHECK (((quantity >= 1) AND (quantity <= 100)))", COLUMNS));
    }

    @Test
    void complexOrMultiColumnExpressionsAreNotAttributed() {
        assertNull(CheckColumnAttribution.attribute("CHECK ((age >= 18 AND score > 0))", COLUMNS));
        assertNull(CheckColumnAttribution.attribute("CHECK ((quantity > score))", COLUMNS));
        assertNull(CheckColumnAttribution.attribute("CHECK ((length((full_name)::text) > 0))", COLUMNS));
        assertNull(CheckColumnAttribution.attribute("CHECK ((age IS NOT NULL))", COLUMNS));
        assertNull(CheckColumnAttribution.attribute("CHECK (((age >= 18) OR (score > 0)))", COLUMNS));
    }

    @Test
    void unknownColumnNamesAreNotAttributed() {
        assertNull(CheckColumnAttribution.attribute("CHECK ((missing_col >= 1))", COLUMNS));
        // cast type name must not be mistaken for a column
        assertNull(CheckColumnAttribution.attribute("CHECK ((numeric >= 1))", COLUMNS));
    }
}
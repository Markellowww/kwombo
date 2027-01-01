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

    // ------------------------------------------------------------------
    // Review F2: BETWEEN bounds / IN / ANY elements must be literals — identifiers -> null
    // ------------------------------------------------------------------

    @Test
    void betweenWithIdentifierBoundsIsNotAttributed() {
        Set<String> columns = Set.of("price", "min_price", "max_price");
        assertNull(CheckColumnAttribution.attribute(
                "CHECK ((price BETWEEN min_price AND max_price))", columns),
                "multi-column BETWEEN must not be attributed to price (plan §4.2)");
        assertNull(CheckColumnAttribution.attribute(
                "CHECK ((price BETWEEN 0 AND max_price))", columns),
                "even one identifier bound makes the check multi-column");
        assertNull(CheckColumnAttribution.attribute("price BETWEEN min_price AND max_price", columns));
        // literal bounds still work
        assertEquals("price",
                CheckColumnAttribution.attribute("CHECK ((price BETWEEN 0 AND 1000))", columns));
    }

    @Test
    void inListWithIdentifierElementsIsNotAttributed() {
        Set<String> columns = Set.of("status", "a", "b");
        assertNull(CheckColumnAttribution.attribute("status IN (a, b)", columns),
                "identifiers as IN elements are column references, not literals");
        assertNull(CheckColumnAttribution.attribute("CHECK ((status IN ('NEW', a)))", columns),
                "mixed literal/identifier list must not be attributed");
        assertEquals("status", CheckColumnAttribution.attribute("status IN ('NEW', 'DONE')", columns));
    }

    @Test
    void eqAnyArrayWithIdentifierElementsIsNotAttributed() {
        Set<String> columns = Set.of("status", "a", "b");
        assertNull(CheckColumnAttribution.attribute(
                "CHECK (((status)::text = ANY ((ARRAY[a, b])::text[])))", columns));
        assertNull(CheckColumnAttribution.attribute(
                "CHECK (((status)::text = ANY ((ARRAY['NEW'::character varying, a])::text[])))", columns));
    }

    @Test
    void literalsWithCastsAreAcceptedInBetweenAndIn() {
        assertEquals("price", CheckColumnAttribution.attribute(
                "CHECK ((price BETWEEN (0)::numeric AND (1000)::numeric))", COLUMNS));
        assertEquals("status", CheckColumnAttribution.attribute(
                "CHECK ((status IN ('NEW'::character varying, 'DONE'::character varying)))", COLUMNS));
        assertEquals("status", CheckColumnAttribution.attribute(
                "status = ANY (ARRAY['NEW', 'DONE'])", COLUMNS));
    }

    /** Negative/decimal literals are part of the LITERAL_ELEMENT grammar (F2) — keep them working. */
    @Test
    void negativeAndDecimalLiteralsAreAccepted() {
        assertEquals("score", CheckColumnAttribution.attribute("score >= -10", COLUMNS));
        assertEquals("score", CheckColumnAttribution.attribute("score BETWEEN -100 AND 100", COLUMNS));
        assertEquals("price", CheckColumnAttribution.attribute("price > 0.5", COLUMNS));
        assertEquals("price", CheckColumnAttribution.attribute("price BETWEEN -0.5 AND 99.99", COLUMNS));
        assertEquals("price", CheckColumnAttribution.attribute(
                "CHECK ((price >= (-0.5)::numeric))", COLUMNS));
    }

    /** Empty string literal is still a literal — attributed (F2 grammar boundary). */
    @Test
    void emptyStringLiteralIsAccepted() {
        assertEquals("status", CheckColumnAttribution.attribute("status <> ''", COLUMNS));
        assertEquals("status", CheckColumnAttribution.attribute("status IN ('', 'NEW')", COLUMNS));
    }

    // ------------------------------------------------------------------
    // IT-4 / lesson №15: extended cast grammar (typmod, parenthesized) via CheckGrammar
    // ------------------------------------------------------------------

    @Test
    void typmodAndParenthesizedCastsAreAccepted() {
        assertEquals("price", CheckColumnAttribution.attribute(
                "CHECK ((price >= (0)::numeric(10,2)))", COLUMNS));
        assertEquals("price", CheckColumnAttribution.attribute(
                "CHECK ((price BETWEEN (0)::numeric(10,2) AND (1000)::numeric(10,2)))", COLUMNS));
        assertEquals("status", CheckColumnAttribution.attribute(
                "CHECK ((status IN ('NEW'::character varying(10), 'DONE'::character varying(10))))", COLUMNS));
        assertEquals("price", CheckColumnAttribution.attribute(
                "CHECK (((price)::numeric(10,2) > 0))", COLUMNS),
                "leading column cast with typmod must be stripped too");
    }

    /** Lesson №16: compound BETWEEN + AND (MySQL renders BETWEEN verbatim) — same column: attributed. */
    @Test
    void compoundBetweenWithAndOnSameColumnIsAttributed() {
        assertEquals("score", CheckColumnAttribution.attribute(
                "score BETWEEN 0 AND 100 AND score > 10", COLUMNS));
        // different column in the second conjunct stays unattributed
        assertNull(CheckColumnAttribution.attribute("score BETWEEN 0 AND 100 AND age > 10", COLUMNS));
    }

    // ------------------------------------------------------------------
    // Review F4: CHECK prefix requires a word boundary — column "checkout" survives
    // ------------------------------------------------------------------

    @Test
    void checkPrefixIsStrippedOnlyAtWordBoundary() {
        Set<String> columns = Set.of("checkout");
        assertEquals("checkout", CheckColumnAttribution.attribute("checkout >= 0", columns));
        assertEquals("checkout", CheckColumnAttribution.attribute("CHECK (checkout >= 0)", columns));
        assertEquals("checkout", CheckColumnAttribution.attribute("CHECK(checkout >= 0)", columns));
        // lowercase keyword form is also stripped, but never a prefix of an identifier
        assertEquals("checkout", CheckColumnAttribution.attribute("check (checkout >= 0)", columns));
    }

    // ------------------------------------------------------------------
    // Review F5: exact match first; case-insensitive fallback must not merge "Age"/age
    // ------------------------------------------------------------------

    @Test
    void exactMatchWinsOverCaseInsensitiveFallback() {
        Set<String> columns = Set.of("Age", "age");
        assertEquals("age", CheckColumnAttribution.attribute("CHECK ((age >= 18))", columns));
        assertEquals("Age", CheckColumnAttribution.attribute("CHECK ((\"Age\" >= 18))", columns));
    }

    @Test
    void ambiguousCaseOnlyMatchIsNotAttributed() {
        Set<String> columns = Set.of("Age", "age");
        assertNull(CheckColumnAttribution.attribute("CHECK ((AGE >= 18))", columns),
                "AGE matches both Age and age — refuse to guess");
    }

    @Test
    void unambiguousCaseInsensitiveFallbackReturnsOriginalColumnName() {
        Set<String> columns = Set.of("Age");
        assertEquals("Age", CheckColumnAttribution.attribute("CHECK ((age >= 18))", columns),
                "single case-distinct candidate: attribute to the ORIGINAL column name");
    }
}
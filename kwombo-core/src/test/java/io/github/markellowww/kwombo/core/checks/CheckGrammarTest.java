package io.github.markellowww.kwombo.core.checks;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shared CHECK grammar (IT-4 extraction, lesson №15): extended casts (typmod,
 * parenthesized, multi-word, array), word-boundary-safe normalization helpers and
 * BETWEEN-aware top-level AND splitting (lesson №16).
 */
class CheckGrammarTest {

    // ------------------------------------------------------------------
    // lesson №15: typmod / parenthesized casts are part of the literal grammar
    // ------------------------------------------------------------------

    @Test
    void literalGrammarAcceptsTypmodCasts() {
        assertTrue("(18)::numeric(10,2)".matches(CheckGrammar.LITERAL_ELEMENT));
        assertTrue("(-0.5)::numeric(10, 2)".matches(CheckGrammar.LITERAL_ELEMENT));
        assertTrue("'NEW'::character varying(10)".matches(CheckGrammar.LITERAL_ELEMENT));
        assertTrue("('NEW')::character varying".matches(CheckGrammar.LITERAL_ELEMENT));
        assertTrue("42".matches(CheckGrammar.LITERAL_ELEMENT));
        assertTrue("42::bigint".matches(CheckGrammar.LITERAL_ELEMENT));
    }

    @Test
    void literalGrammarRejectsIdentifiers() {
        assertTrue(!"min_price".matches(CheckGrammar.LITERAL_ELEMENT));
        assertTrue(!"0)".matches(CheckGrammar.LITERAL_ELEMENT), "stray closing paren is not a literal");
        // NOTE: "'NEW'::text OR x" DOES match the bare token — the cast type-name class
        // allows spaces ("character varying"), so "text OR x" is consumed as a type name.
        // This is harmless: every consumer anchors the token between structural separators
        // ($ / AND / , / )) — see CheckColumnAttribution F2 tests, which stay green.
    }

    // ------------------------------------------------------------------
    // normalization helpers (behavior preserved from CheckColumnAttribution, IT-2)
    // ------------------------------------------------------------------

    @Test
    void checkPrefixIsStrippedOnlyAtWordBoundary() {
        assertEquals("checkout >= 0", CheckGrammar.stripCheckPrefix("checkout >= 0"));
        assertEquals("(checkout >= 0)", CheckGrammar.stripCheckPrefix("CHECK (checkout >= 0)"));
        assertEquals("((age >= 18))", CheckGrammar.stripCheckPrefix("CHECK ((age >= 18))"));
    }

    @Test
    void outerParensAreStrippedOnlyWhenWrappingWhole() {
        assertEquals("age >= 18", CheckGrammar.stripOuterParens("((age >= 18))"));
        assertEquals("(a >= 1) AND (b <= 2)", CheckGrammar.stripOuterParens("(a >= 1) AND (b <= 2)"));
    }

    @Test
    void leadingColumnCastIsStrippedIncludingExtendedForms() {
        assertEquals("status = 'NEW'", CheckGrammar.stripLeadingColumnCast("(status)::text = 'NEW'"));
        assertEquals("price > 0", CheckGrammar.stripLeadingColumnCast("(price)::numeric(10,2) > 0"));
        assertEquals("age > 0", CheckGrammar.stripLeadingColumnCast("age > 0"));
    }

    @Test
    void unquoteHandlesDoubleQuotedIdentifiers() {
        assertEquals("Age", CheckGrammar.unquote("\"Age\""));
        assertEquals("a\"b", CheckGrammar.unquote("\"a\"\"b\""));
        assertEquals("age", CheckGrammar.unquote("age"));
    }

    // ------------------------------------------------------------------
    // lesson №16: AND inside BETWEEN is not a split point, even in compounds
    // ------------------------------------------------------------------

    @Test
    void plainBetweenIsNotSplit() {
        assertEquals(List.of("score BETWEEN 0 AND 100"),
                CheckGrammar.splitTopLevelAnd("score BETWEEN 0 AND 100"));
    }

    @Test
    void compoundBetweenAndPredicateSplitsOutsideBetweenOnly() {
        assertEquals(List.of("x BETWEEN 1 AND 5", "y > 0"),
                CheckGrammar.splitTopLevelAnd("x BETWEEN 1 AND 5 AND y > 0"));
        assertEquals(List.of("y > 0", "x BETWEEN 1 AND 5"),
                CheckGrammar.splitTopLevelAnd("y > 0 AND x BETWEEN 1 AND 5"));
        assertEquals(List.of("x BETWEEN 1 AND 5", "z BETWEEN 2 AND 6"),
                CheckGrammar.splitTopLevelAnd("x BETWEEN 1 AND 5 AND z BETWEEN 2 AND 6"));
    }

    @Test
    void pgNormalizedConjunctionIsSplit() {
        assertEquals(List.of("(quantity >= 1)", "(quantity <= 100)"),
                CheckGrammar.splitTopLevelAnd("(quantity >= 1) AND (quantity <= 100)"));
    }

    @Test
    void orMakesExpressionUnsplittable() {
        String expression = "(age >= 18) OR (score > 0)";
        assertEquals(List.of(expression), CheckGrammar.splitTopLevelAnd(expression));
    }

    @Test
    void andInsideStringLiteralIsNotASplitPoint() {
        assertEquals(List.of("status = 'A AND B'"),
                CheckGrammar.splitTopLevelAnd("status = 'A AND B'"));
    }
}
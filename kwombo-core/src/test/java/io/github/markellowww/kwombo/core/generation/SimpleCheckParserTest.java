package io.github.markellowww.kwombo.core.generation;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.assertBound;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.assertConflicting;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.assertUnparsed;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.inList;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.range;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * SimpleCheckParser (IT-4, AC-16): comparisons / BETWEEN / IN / PG-normalized forms
 * narrow the domain; strict bounds move by one ulp of the literal scale; unrecognized
 * expressions yield null (caller: fallback + WARN); conflicting conjunctions fail fast.
 */
class SimpleCheckParserTest {

    // ------------------------------------------------------------------
    // comparisons
    // ------------------------------------------------------------------

    @Test
    void greaterOrEqualKeepsTheBound() {
        CheckRange.Range parsed = range(SimpleCheckParser.parse("age >= 18"));
        assertBound("18", parsed.min());
        assertNull(parsed.max());
    }

    @Test
    void strictIntegerComparisonsMoveByOne() {
        assertBound("19", range(SimpleCheckParser.parse("age > 18")).min());
        assertBound("99", range(SimpleCheckParser.parse("age < 100")).max());
    }

    @Test
    void strictDecimalComparisonsMoveByOneUlpOfLiteralScale() {
        // a +1 step would wrongly exclude the whole (18.5, 19.5) interval
        assertBound("18.6", range(SimpleCheckParser.parse("price > 18.5")).min());
        assertBound("9.99", range(SimpleCheckParser.parse("price < 10.00")).max());
    }

    @Test
    void lessOrEqualKeepsTheBound() {
        CheckRange.Range parsed = range(SimpleCheckParser.parse("score <= 100"));
        assertNull(parsed.min());
        assertBound("100", parsed.max());
    }

    @Test
    void numericEqualityBecomesSingletonList() {
        assertEquals(List.of(new BigDecimal("42")), inList(SimpleCheckParser.parse("qty = 42")).values());
    }

    @Test
    void stringEqualityBecomesSingletonList() {
        assertEquals(List.of("NEW"), inList(SimpleCheckParser.parse("status = 'NEW'")).values());
    }

    @Test
    void notEqualIsUnsupported() {
        assertUnparsed("status <> 'DONE'");
        assertUnparsed("status != 'DONE'");
    }

    @Test
    void stringInequalityIsUnsupported() {
        assertUnparsed("name > 'abc'");
    }

    // ------------------------------------------------------------------
    // BETWEEN / IN / ANY
    // ------------------------------------------------------------------

    @Test
    void betweenYieldsInclusiveRange() {
        CheckRange.Range parsed = range(SimpleCheckParser.parse("score BETWEEN 0 AND 100"));
        assertBound("0", parsed.min());
        assertBound("100", parsed.max());
    }

    @Test
    void inListPreservesOrderAndValues() {
        assertEquals(List.of("NEW", "DONE"),
                inList(SimpleCheckParser.parse("status IN ('NEW','DONE')")).values());
    }

    @Test
    void numericInListYieldsBigDecimals() {
        assertEquals(List.of(new BigDecimal("1"), new BigDecimal("2")),
                inList(SimpleCheckParser.parse("tier IN (1, 2)")).values());
    }

    @Test
    void pgAnyArrayFormIsRecognized() {
        assertEquals(List.of("NEW", "DONE"),
                inList(SimpleCheckParser.parse(
                        "(status)::text = ANY ((ARRAY['NEW'::text, 'DONE'::text])::text[])")).values());
    }

    @Test
    void pgNormalizedBetweenConjunctionIsIntersected() {
        // PG renders BETWEEN as (x >= a) AND (x <= b) with casts
        CheckRange.Range parsed = range(SimpleCheckParser.parse(
                "((score >= (0)::numeric) AND (score <= (100)::numeric))"));
        assertBound("0", parsed.min());
        assertBound("100", parsed.max());
    }

    @Test
    void mysqlCompoundBetweenAndComparisonIsNotSplitInsideBetween() {
        // lesson №16: MySQL keeps BETWEEN verbatim; the AND of BETWEEN is not a split point.
        // Second conjunct references another column -> whole expression must stay unparsed.
        assertUnparsed("score BETWEEN 1 AND 5 AND other_col > 0");
    }

    @Test
    void sameColumnConjunctionNarrowsBothSides() {
        CheckRange.Range parsed = range(SimpleCheckParser.parse("age >= 18 AND age <= 65"));
        assertBound("18", parsed.min());
        assertBound("65", parsed.max());
    }

    // ------------------------------------------------------------------
    // casts and normalization (shared grammar, lesson №15)
    // ------------------------------------------------------------------

    @Test
    void typmodAndParenCastsAreSupported() {
        assertBound("18", range(SimpleCheckParser.parse("(age)::numeric(10,2) >= (18)::numeric(10,2)")).min());
        assertEquals(List.of("NEW"),
                inList(SimpleCheckParser.parse("(status)::text = ('NEW')::character varying")).values());
    }

    @Test
    void checkKeywordPrefixIsStripped() {
        assertBound("18", range(SimpleCheckParser.parse("CHECK (age >= 18)")).min());
    }

    @Test
    void quotedColumnNameIsAccepted() {
        assertBound("18", range(SimpleCheckParser.parse("(\"Age\" >= 18)")).min());
    }

    @Test
    void escapedQuoteInStringLiteralIsUnescaped() {
        assertEquals(List.of("O'Brien"), inList(SimpleCheckParser.parse("name = 'O''Brien'")).values());
    }

    @Test
    void doubleColonInsideStringLiteralIsNotACast() {
        // review cycle 2 MINOR-5: indexOf("::") used to truncate 'a::b' to 'a'
        assertEquals(List.of("a::b"),
                inList(SimpleCheckParser.parse("status IN ('a::b')")).values());
        assertEquals(List.of("a::b"),
                inList(SimpleCheckParser.parse("status = 'a::b'")).values());
        // a real cast AFTER such a literal is still stripped
        assertEquals(List.of("a::b"),
                inList(SimpleCheckParser.parse("(status)::text = ('a::b')::character varying")).values());
        // escaped quotes around the :: body stay intact
        assertEquals(List.of("a'::'b"),
                inList(SimpleCheckParser.parse("status IN ('a''::''b')")).values());
    }

    // ------------------------------------------------------------------
    // unrecognized -> null (fallback + WARN in the registry)
    // ------------------------------------------------------------------

    @Test
    void identifierBoundIsNotALiteral() {
        assertUnparsed("price BETWEEN min_price AND max_price");
        assertUnparsed("age >= min_age");
    }

    @Test
    void functionCallExpressionIsUnsupported() {
        assertUnparsed("length(name) > 3");
        assertUnparsed("age >= 18 OR status = 'NEW'");
    }

    @Test
    void mixedInAndComparisonConjunctionIsUnsupported() {
        assertUnparsed("status IN ('NEW','DONE') AND rank >= 1");
    }

    // ------------------------------------------------------------------
    // conflicting conjunctions fail fast
    // ------------------------------------------------------------------

    @Test
    void emptyRangeConjunctionThrows() {
        assertConflicting("age >= 20 AND age <= 10");
    }

    @Test
    void disjointInListsThrow() {
        assertConflicting("status IN ('NEW','DONE') AND status IN ('ARCHIVED')");
    }

    // ------------------------------------------------------------------
    // edge cases (tester, IT-4): singleton / duplicate IN elements, conjunctions
    // ------------------------------------------------------------------

    @Test
    void singletonInListIsRecognized() {
        assertEquals(List.of("NEW"), inList(SimpleCheckParser.parse("status IN ('NEW')")).values());
        assertEquals(List.of(new BigDecimal("5")), inList(SimpleCheckParser.parse("qty IN (5)")).values());
    }

    @Test
    void duplicateInElementsArePreservedAsWritten() {
        // the parser reports the literal list verbatim; dedup is not its contract
        assertEquals(List.of("NEW", "NEW", "DONE"),
                inList(SimpleCheckParser.parse("status IN ('NEW','NEW','DONE')")).values());
    }

    @Test
    void overlappingInConjunctionKeepsTheIntersection() {
        assertEquals(List.of("DONE"),
                inList(SimpleCheckParser.parse(
                        "status IN ('NEW','DONE') AND status IN ('DONE','ARCHIVED')")).values());
    }

    @Test
    void redundantSameColumnComparisonsAreIntersected() {
        CheckRange.Range parsed = range(SimpleCheckParser.parse("age >= 10 AND age >= 30 AND age <= 60"));
        assertBound("30", parsed.min());
        assertBound("60", parsed.max());
    }

    @Test
    void conjunctionWithOneUnrecognizedConjunctStaysUnparsed() {
        // one bad conjunct taints the whole expression (no partial narrowing)
        assertUnparsed("age >= 18 AND length(name) > 3");
    }

    @Test
    void emptyExpressionIsNotRecognized() {
        assertUnparsed("");
        assertUnparsed("   ");
    }

    @Test
    void commaInsideStringLiteralDoesNotSplitTheInList() {
        assertEquals(List.of("a,b", "c"),
                inList(SimpleCheckParser.parse("tag IN ('a,b','c')")).values());
    }
}
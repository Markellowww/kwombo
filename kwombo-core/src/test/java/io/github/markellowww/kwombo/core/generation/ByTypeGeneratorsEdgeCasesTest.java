package io.github.markellowww.kwombo.core.generation;

import io.github.markellowww.kwombo.core.spi.GenerationContext;
import io.github.markellowww.kwombo.core.spi.GenerationPolicy;
import io.github.markellowww.kwombo.core.spi.ParentRowStrategy;
import io.github.markellowww.kwombo.model.ColumnMeta;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.JDBCType;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.check;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.column;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.varchar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ByTypeGenerators edge cases: DATE/TIMESTAMP windows and epoch-day CHECK bounds,
 * BOOLEAN domain coverage and narrowed ranges, singleton IN lists, float dispatch,
 * TIME bounds and the size cap of the OTHER fallback.
 */
class ByTypeGeneratorsEdgeCasesTest {

    private static GenerationContext context(long seed) {
        return new DefaultGenerationContext(new GenerationPolicy(false, false, false,
                ParentRowStrategy.ONE_SHARED, Map.of(), seed));
    }

    // ------------------------------------------------------------------
    // DATE / TIMESTAMP
    // ------------------------------------------------------------------

    @Test
    void timestampStaysWithinLastFiveYears() {
        ColumnMeta created = column("created", JDBCType.TIMESTAMP, 29, 6);
        GenerationContext ctx = context(30L);
        LocalDateTime upper = LocalDate.now().plusDays(1).atStartOfDay();
        LocalDateTime lower = LocalDate.now().minusYears(ByTypeGenerators.DATE_YEARS_BACK).atStartOfDay();
        for (int i = 0; i < 200; i++) {
            LocalDateTime value = (LocalDateTime) ByTypeGenerators.generate(created, ctx, null);
            assertTrue(!value.isBefore(lower) && value.isBefore(upper),
                    "timestamp " + value + " outside the last-5-years window");
        }
    }

    @Test
    void timestampWithTimezoneIsSupported() {
        ColumnMeta created = column("created", JDBCType.TIMESTAMP_WITH_TIMEZONE, 35, 6);
        assertInstanceOf(LocalDateTime.class, ByTypeGenerators.generate(created, context(31L), null));
    }

    @Test
    void dateCheckBoundsAreInterpretedAsEpochDays() {
        // documented best-effort: numeric CHECK bounds on DATE mean epoch days
        LocalDate from = LocalDate.of(2020, 1, 1);
        LocalDate to = LocalDate.of(2020, 12, 31);
        String expression = "born BETWEEN " + from.toEpochDay() + " AND " + to.toEpochDay();
        ColumnMeta born = column("born", JDBCType.DATE, 13, 0, check(expression));
        CheckRange range = SimpleCheckParser.parse(expression);
        GenerationContext ctx = context(32L);
        for (int i = 0; i < 200; i++) {
            LocalDate value = (LocalDate) ByTypeGenerators.generate(born, ctx, range);
            assertTrue(!value.isBefore(from) && !value.isAfter(to),
                    "date " + value + " outside the epoch-day CHECK window");
        }
    }

    @Test
    void singletonDateRangeYieldsExactlyThatDay() {
        LocalDate day = LocalDate.of(2021, 6, 15);
        CheckRange range = new CheckRange.Range(
                BigDecimal.valueOf(day.toEpochDay()), BigDecimal.valueOf(day.toEpochDay()));
        ColumnMeta born = column("born", JDBCType.DATE, 13, 0);
        GenerationContext ctx = context(33L);
        for (int i = 0; i < 20; i++) {
            assertEquals(day, ByTypeGenerators.generate(born, ctx, range));
        }
    }

    @Test
    void invertedDateRangeIsRejectedAtConstruction() {
        // min > max cannot even be represented — the Range record fails fast
        assertThrows(IllegalArgumentException.class, () -> new CheckRange.Range(
                BigDecimal.valueOf(20000), BigDecimal.valueOf(10000)));
    }

    // ------------------------------------------------------------------
    // BOOLEAN / BIT
    // ------------------------------------------------------------------

    @Test
    void booleanWithoutCheckCoversBothValues() {
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        GenerationContext ctx = context(34L);
        Set<Object> seen = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            seen.add(ByTypeGenerators.generate(flag, ctx, null));
        }
        assertEquals(Set.of(Boolean.TRUE, Boolean.FALSE), seen, "both boolean values must be reachable");
    }

    @Test
    void booleanRangeAboveZeroForcesTrue() {
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        CheckRange range = SimpleCheckParser.parse("flag >= 1");
        GenerationContext ctx = context(35L);
        for (int i = 0; i < 20; i++) {
            assertEquals(Boolean.TRUE, ByTypeGenerators.generate(flag, ctx, range));
        }
    }

    @Test
    void booleanRangeBelowOneForcesFalse() {
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        CheckRange range = SimpleCheckParser.parse("flag <= 0");
        GenerationContext ctx = context(36L);
        for (int i = 0; i < 20; i++) {
            assertEquals(Boolean.FALSE, ByTypeGenerators.generate(flag, ctx, range));
        }
    }

    @Test
    void booleanRangeExcludingBothValuesFailsFast() {
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        // [2, 3] excludes both 0 and 1
        CheckRange range = new CheckRange.Range(BigDecimal.valueOf(2), BigDecimal.valueOf(3));
        assertThrows(IllegalStateException.class,
                () -> ByTypeGenerators.generate(flag, context(37L), range));
    }

    @Test
    void booleanInListOfZeroForcesFalse() {
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        CheckRange range = SimpleCheckParser.parse("flag IN (0)");
        GenerationContext ctx = context(38L);
        for (int i = 0; i < 20; i++) {
            assertEquals(Boolean.FALSE, ByTypeGenerators.generate(flag, ctx, range));
        }
    }

    @Test
    void booleanInListZeroAndOneAllowsBothValues() {
        // review cycle 2 MINOR-6: IN (0,1) must reach BOTH values — picking 0 must
        // yield false, not a truthy-mapped true
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        CheckRange range = SimpleCheckParser.parse("flag IN (0, 1)");
        GenerationContext ctx = context(54L);
        Set<Object> seen = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            seen.add(ByTypeGenerators.generate(flag, ctx, range));
        }
        assertEquals(Set.of(Boolean.TRUE, Boolean.FALSE), seen,
                "IN (0,1) must keep both boolean values reachable");
    }

    @Test
    void booleanInListWithZeroOnlyAlwaysYieldsFalse() {
        // review cycle 2 MINOR-6: IN (0) admits false ONLY — truthy() mapped every
        // number (incl. 0) unpredictably; the filtered domain must be deterministic
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        CheckRange range = SimpleCheckParser.parse("flag IN (0)");
        GenerationContext ctx = context(56L);
        for (int i = 0; i < 50; i++) {
            assertEquals(Boolean.FALSE, ByTypeGenerators.generate(flag, ctx, range),
                    "IN (0) must always yield false");
        }
    }

    @Test
    void booleanInListWithOneOnlyAlwaysYieldsTrue() {
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        CheckRange range = SimpleCheckParser.parse("flag IN (1)");
        GenerationContext ctx = context(57L);
        for (int i = 0; i < 50; i++) {
            assertEquals(Boolean.TRUE, ByTypeGenerators.generate(flag, ctx, range),
                    "IN (1) must always yield true");
        }
    }

    @Test
    void booleanInListWithoutZeroOrOneFailsFast() {
        // IN (2,3) admits neither false (0) nor true (1) — truthy() used to map both
        // to true; the correct behavior is fail-fast like the [2,3] range case
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        CheckRange range = SimpleCheckParser.parse("flag IN (2, 3)");
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> ByTypeGenerators.generate(flag, context(55L), range));
        assertTrue(error.getMessage().contains("flag"));
    }

    @Test
    void bitTypeIsGeneratedAsBoolean() {
        ColumnMeta bit = column("bit", JDBCType.BIT, 1, 0);
        assertInstanceOf(Boolean.class, ByTypeGenerators.generate(bit, context(39L), null));
    }

    // D1 boundary regression: each bound must be checked from BOTH sides.

    @Test
    void booleanSingletonRangeZeroYieldsOnlyFalse() {
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        CheckRange range = new CheckRange.Range(BigDecimal.ZERO, BigDecimal.ZERO);
        GenerationContext ctx = context(47L);
        for (int i = 0; i < 20; i++) {
            assertEquals(Boolean.FALSE, ByTypeGenerators.generate(flag, ctx, range));
        }
    }

    @Test
    void booleanSingletonRangeOneYieldsOnlyTrue() {
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        CheckRange range = new CheckRange.Range(BigDecimal.ONE, BigDecimal.ONE);
        GenerationContext ctx = context(48L);
        for (int i = 0; i < 20; i++) {
            assertEquals(Boolean.TRUE, ByTypeGenerators.generate(flag, ctx, range));
        }
    }

    @Test
    void booleanRangeZeroToOneAllowsBothValues() {
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        CheckRange range = new CheckRange.Range(BigDecimal.ZERO, BigDecimal.ONE);
        GenerationContext ctx = context(49L);
        Set<Object> seen = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            seen.add(ByTypeGenerators.generate(flag, ctx, range));
        }
        assertEquals(Set.of(Boolean.TRUE, Boolean.FALSE), seen,
                "[0,1] must keep both boolean values reachable");
    }

    @Test
    void booleanRangeEntirelyNegativeExcludesBothValuesFailsFast() {
        // [-5,-1] contains neither 0 (false) nor 1 (true): both bounds must be
        // checked from both sides, so this is ISE — mirroring the [2,3] case of D1.
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        CheckRange range = new CheckRange.Range(BigDecimal.valueOf(-5), BigDecimal.valueOf(-1));
        assertThrows(IllegalStateException.class,
                () -> ByTypeGenerators.generate(flag, context(50L), range));
    }

    @Test
    void booleanRangeNegativeToZeroYieldsOnlyFalse() {
        // [-5,0] contains 0 but not 1 -> false only (false-only via a negative min).
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        CheckRange range = new CheckRange.Range(BigDecimal.valueOf(-5), BigDecimal.ZERO);
        GenerationContext ctx = context(51L);
        for (int i = 0; i < 20; i++) {
            assertEquals(Boolean.FALSE, ByTypeGenerators.generate(flag, ctx, range));
        }
    }

    // ------------------------------------------------------------------
    // singleton IN lists across types
    // ------------------------------------------------------------------

    @Test
    void smallintInListValueOutsideTypeBoundsFailsFastInsteadOfClamping() {
        // review cycle 2 MINOR-4: 40000 does not fit SMALLINT — clamping it to 32767
        // silently violated the CHECK; fail fast like string/decimal InList handling
        ColumnMeta s = column("s", JDBCType.SMALLINT, 5, 0);
        CheckRange range = SimpleCheckParser.parse("s IN (40000)");
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> ByTypeGenerators.generate(s, context(52L), range));
        assertTrue(error.getMessage().contains("does not fit type"),
                "expected a type-fit diagnostic, got: " + error.getMessage());
    }

    @Test
    void integralInListValueInsideTypeBoundsIsReturnedAsIs() {
        ColumnMeta s = column("s", JDBCType.SMALLINT, 5, 0);
        CheckRange range = SimpleCheckParser.parse("s IN (32767)");
        GenerationContext ctx = context(53L);
        for (int i = 0; i < 20; i++) {
            assertEquals((short) 32767, ByTypeGenerators.generate(s, ctx, range));
        }
    }

    @Test
    void singletonInListAlwaysYieldsTheOnlyValue() {
        GenerationContext ctx = context(40L);
        ColumnMeta status = varchar("status", 10);
        CheckRange statusRange = SimpleCheckParser.parse("status IN ('NEW')");
        ColumnMeta qty = column("qty", JDBCType.INTEGER, 10, 0);
        CheckRange qtyRange = SimpleCheckParser.parse("qty IN (7)");
        ColumnMeta rate = column("rate", JDBCType.NUMERIC, 5, 2);
        CheckRange rateRange = SimpleCheckParser.parse("rate IN (0.25)");
        for (int i = 0; i < 50; i++) {
            assertEquals("NEW", ByTypeGenerators.generate(status, ctx, statusRange));
            assertEquals(7, ByTypeGenerators.generate(qty, ctx, qtyRange));
            assertEquals(0, new BigDecimal("0.25").compareTo(
                    (BigDecimal) ByTypeGenerators.generate(rate, ctx, rateRange)));
        }
    }

    // ------------------------------------------------------------------
    // floats / TIME / fallback size cap
    // ------------------------------------------------------------------

    @Test
    void doubleFloatAndRealDispatchToTheirJavaTypes() {
        // JDBC mapping: DOUBLE -> Double, FLOAT and REAL -> Float (4-byte)
        ColumnMeta d = column("d", JDBCType.DOUBLE, 15, 4);
        ColumnMeta f = column("f", JDBCType.FLOAT, 15, 4);
        ColumnMeta r = column("r", JDBCType.REAL, 7, 4);
        GenerationContext ctx = context(41L);
        assertInstanceOf(Double.class, ByTypeGenerators.generate(d, ctx, null));
        assertInstanceOf(Float.class, ByTypeGenerators.generate(f, ctx, null));
        assertInstanceOf(Float.class, ByTypeGenerators.generate(r, ctx, null));
    }

    @Test
    void floatingCheckRangeIsHonored() {
        ColumnMeta d = column("d", JDBCType.DOUBLE, 15, 4, check("d BETWEEN 0 AND 1"));
        CheckRange range = SimpleCheckParser.parse("d BETWEEN 0 AND 1");
        GenerationContext ctx = context(42L);
        for (int i = 0; i < 200; i++) {
            double value = (Double) ByTypeGenerators.generate(d, ctx, range);
            assertTrue(value >= 0.0 && value <= 1.0, "double " + value + " outside [0, 1]");
        }
    }

    @Test
    void timeStaysWithinDayBounds() {
        ColumnMeta at = column("at", JDBCType.TIME, 8, 0);
        GenerationContext ctx = context(43L);
        for (int i = 0; i < 100; i++) {
            java.time.LocalTime value = (java.time.LocalTime) ByTypeGenerators.generate(at, ctx, null);
            assertTrue(value.getHour() < 24 && value.getMinute() < 60 && value.getSecond() < 60);
        }
    }

    @Test
    void unsupportedTypeFallbackRespectsSize() {
        ColumnMeta blob = column("blob", JDBCType.BINARY, 8, 0);
        GenerationContext ctx = context(44L);
        for (int i = 0; i < 50; i++) {
            Object value = ByTypeGenerators.generate(blob, ctx, null);
            assertInstanceOf(String.class, value);
            assertTrue(((String) value).length() <= 8, "fallback token exceeds column size");
        }
    }

    @Test
    void otherTypeInListPicksListedValues() {
        ColumnMeta token = column("token", JDBCType.OTHER, 36, 0);
        CheckRange range = SimpleCheckParser.parse("token IN ('alpha','beta')");
        GenerationContext ctx = context(45L);
        for (int i = 0; i < 50; i++) {
            Object value = ByTypeGenerators.generate(token, ctx, range);
            assertTrue(List.of("alpha", "beta").contains(String.valueOf(value)),
                    "OTHER fallback must honor the IN list, got " + value);
        }
    }

    @Test
    void nullArgumentsAreRejected() {
        ColumnMeta column = column("n", JDBCType.INTEGER, 10, 0);
        GenerationContext ctx = context(46L);
        assertThrows(NullPointerException.class, () -> ByTypeGenerators.generate(null, ctx, null));
        assertThrows(NullPointerException.class, () -> ByTypeGenerators.generate(column, null, null));
        assertThrows(NullPointerException.class, () -> SimpleCheckParser.parse(null));
    }
}
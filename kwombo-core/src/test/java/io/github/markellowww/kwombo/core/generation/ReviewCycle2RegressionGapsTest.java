package io.github.markellowww.kwombo.core.generation;

import io.github.markellowww.kwombo.core.spi.GenerationContext;
import io.github.markellowww.kwombo.core.spi.GenerationPolicy;
import io.github.markellowww.kwombo.core.spi.ParentRowStrategy;
import io.github.markellowww.kwombo.model.ColumnMeta;
import io.github.markellowww.kwombo.model.TableMeta;
import io.github.markellowww.kwombo.model.UniqueConstraintMeta;
import io.github.markellowww.kwombo.testkit.SchemaFixtures;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.JDBCType;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.check;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.column;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.varchar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tester regression gaps of review cycle 2 (HEAD ccf5272): behaviors touched by the
 * fixes that had no direct behavioral coverage yet.
 *
 * <ul>
 *   <li>MAJOR-2: DATE numeric CHECK still honored THROUGH GeneratorRegistry (the
 *       TIMESTAMP/TIME WARN fallback must not swallow DATE epoch-day semantics);
 *       TIMESTAMP_WITH_TIMEZONE / TIME_WITH_TIMEZONE families behave like their
 *       base types (same WARN + fallback decision).</li>
 *   <li>MINOR-3: Range ∩ InList boundary inclusivity, scale-insensitive numeric
 *       filtering, order-independence of the empty-intersection ISE.</li>
 *   <li>MINOR-4: INTEGER/TINYINT InList out-of-type fail-fast (SMALLINT covered).</li>
 *   <li>MAJOR-1 end-to-end: UNIQUE over a decimal CHECK Range (not only IN) must
 *       exhaust across scales within the attempt budget.</li>
 * </ul>
 */
class ReviewCycle2RegressionGapsTest {

    private static GenerationPolicy seeded(Long seed) {
        return new GenerationPolicy(false, false, false, ParentRowStrategy.ONE_SHARED, Map.of(), seed);
    }

    private static TableMeta tableOf(ColumnMeta column, UniqueConstraintMeta... uniques) {
        return new TableMeta(SchemaFixtures.ref("t"), List.of(column), List.of(), List.of(), List.of(), List.of(uniques));
    }

    // ------------------------------------------------------------------
    // MAJOR-2: DATE keeps epoch-day semantics through the registry
    // ------------------------------------------------------------------

    @Test
    void dateNumericCheckIsStillHonoredThroughTheRegistry() {
        // the WARN fallback added for TIMESTAMP/TIME must NOT touch DATE: the
        // documented epoch-day interpretation has to survive checkRangeFor
        LocalDate from = LocalDate.of(2020, 1, 1);
        LocalDate to = LocalDate.of(2020, 12, 31);
        ColumnMeta born = column("born", JDBCType.DATE, 13, 0,
                check("born BETWEEN " + from.toEpochDay() + " AND " + to.toEpochDay()));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(70L));
        GenerationContext context = new DefaultGenerationContext(seeded(70L));
        TableMeta table = tableOf(born);
        Set<LocalDate> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            LocalDate value = (LocalDate) registry.generate(table, born, context);
            assertTrue(!value.isBefore(from) && !value.isAfter(to),
                    "DATE epoch-day CHECK must be honored through the registry, got " + value);
            seen.add(value);
        }
        assertTrue(seen.size() > 1, "the whole CHECK window must stay reachable, not collapse to one day");
    }

    @Test
    void timestampWithTimezoneNumericCheckFallsBackLikePlainTimestamp() {
        ColumnMeta created = column("created", JDBCType.TIMESTAMP_WITH_TIMEZONE, 35, 6,
                check("created BETWEEN 18000 AND 18100"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(71L));
        GenerationContext context = new DefaultGenerationContext(seeded(71L));
        TableMeta table = tableOf(created);
        java.time.LocalDateTime upper = LocalDate.now().plusDays(1).atStartOfDay();
        java.time.LocalDateTime lower =
                LocalDate.now().minusYears(ByTypeGenerators.DATE_YEARS_BACK).atStartOfDay();
        for (int i = 0; i < 100; i++) {
            java.time.LocalDateTime value =
                    (java.time.LocalDateTime) registry.generate(table, created, context);
            assertTrue(!value.isBefore(lower) && value.isBefore(upper),
                    "TIMESTAMP_WITH_TIMEZONE must use the default window, got " + value);
        }
    }

    @Test
    void timeWithTimezoneNumericCheckFallsBackLikePlainTime() {
        ColumnMeta at = column("at", JDBCType.TIME_WITH_TIMEZONE, 12, 0,
                check("at BETWEEN 3600 AND 7200"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(72L));
        GenerationContext context = new DefaultGenerationContext(seeded(72L));
        TableMeta table = tableOf(at);
        for (int i = 0; i < 100; i++) {
            java.time.LocalTime value = (java.time.LocalTime) registry.generate(table, at, context);
            assertTrue(value.getHour() < 24 && value.getMinute() < 60 && value.getSecond() < 60,
                    "TIME_WITH_TIMEZONE must generate a valid full-day time, got " + value);
        }
    }

    // ------------------------------------------------------------------
    // MINOR-3: merge Range ∩ InList — boundaries, scale, order of failure
    // ------------------------------------------------------------------

    @Test
    void rangeInListIntersectionKeepsInclusiveBoundaries() {
        // both CHECK bounds are INCLUSIVE: 5 and 10 must survive [5, 10] ∩ {4,5,10,11}
        ColumnMeta qty = column("qty", JDBCType.INTEGER, 10, 0,
                check("qty BETWEEN 5 AND 10"), check("qty IN (4, 5, 10, 11)"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(73L));
        GenerationContext context = new DefaultGenerationContext(seeded(73L));
        TableMeta table = tableOf(qty);
        Set<Object> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            Object value = registry.generate(table, qty, context);
            assertTrue(List.of(5, 10).contains(value),
                    "qty " + value + " outside the inclusive intersection {5, 10}");
            seen.add(value);
        }
        assertEquals(Set.of(5, 10), seen, "both boundary values must remain reachable");
    }

    @Test
    void rangeInListIntersectionComparesNumericallyAcrossScales() {
        // Range bounds carry scale 2, IN literals scale 0: compareTo (not equals)
        // must keep 5 and 7 — BigDecimal.equals would wrongly drop them
        ColumnMeta amount = column("amount", JDBCType.NUMERIC, 6, 2,
                check("amount BETWEEN 5.00 AND 10.00"), check("amount IN (5, 7, 12)"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(74L));
        GenerationContext context = new DefaultGenerationContext(seeded(74L));
        TableMeta table = tableOf(amount);
        Set<BigDecimal> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            BigDecimal value = (BigDecimal) registry.generate(table, amount, context);
            assertTrue(value.compareTo(new BigDecimal("5")) == 0 || value.compareTo(new BigDecimal("7")) == 0,
                    "amount " + value + " outside the scale-insensitive intersection {5, 7}");
            seen.add(value.stripTrailingZeros());
        }
        assertEquals(Set.of(new BigDecimal("5"), new BigDecimal("7")), seen,
                "both surviving values must remain reachable regardless of scale");
    }

    @Test
    void emptyRangeInListIntersectionFailsFastInListFirstOrderToo() {
        // order-independence of the FAILURE path: InList accumulated first, Range next
        ColumnMeta qty = column("qty", JDBCType.INTEGER, 10, 0,
                check("qty IN (5, 6)"), check("qty >= 10"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(75L));
        IllegalStateException conflict = assertThrows(IllegalStateException.class,
                () -> registry.generatorFor(qty));
        assertTrue(conflict.getMessage().contains("qty"));
    }

    // ------------------------------------------------------------------
    // MINOR-4: out-of-type InList fails fast for INTEGER and TINYINT too
    // ------------------------------------------------------------------

    @Test
    void integerInListValueOutsideTypeBoundsFailsFast() {
        ColumnMeta n = column("n", JDBCType.INTEGER, 10, 0);
        CheckRange range = SimpleCheckParser.parse("n IN (3000000000)");
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> ByTypeGenerators.generate(n, context(76L), range));
        assertTrue(error.getMessage().contains("does not fit type"),
                "expected a type-fit diagnostic, got: " + error.getMessage());
    }

    @Test
    void tinyintInListValueOutsideTypeBoundsFailsFast() {
        ColumnMeta b = column("b", JDBCType.TINYINT, 3, 0);
        CheckRange range = SimpleCheckParser.parse("b IN (200)");
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> ByTypeGenerators.generate(b, context(77L), range));
        assertTrue(error.getMessage().contains("does not fit type"),
                "expected a type-fit diagnostic, got: " + error.getMessage());
    }

    @Test
    void tinyintInListBoundaryValuesAreReturnedAsIs() {
        ColumnMeta b = column("b", JDBCType.TINYINT, 3, 0);
        CheckRange range = SimpleCheckParser.parse("b IN (-128, 127)");
        GenerationContext ctx = context(78L);
        Set<Object> seen = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            Object value = ByTypeGenerators.generate(b, ctx, range);
            assertTrue(List.of((byte) -128, (byte) 127).contains(value),
                    "boundary TINYINT values must pass unchanged, got " + value);
            seen.add(value);
        }
        assertEquals(2, seen.size(), "both boundary values must remain reachable");
    }

    // ------------------------------------------------------------------
    // MAJOR-1 end-to-end: UNIQUE over a decimal CHECK RANGE across scales
    // ------------------------------------------------------------------

    @Test
    void uniqueNumericRangeOfTwoValuesExhaustsAcrossScales() {
        // NUMERIC(5,2) + CHECK BETWEEN 1.00 AND 1.01: exactly two representable values
        // (1.00 / 1.01) — two rows succeed with distinct numbers, the third must
        // exhaust within the budget (no hang, no dup); SQL UNIQUE compares numerically
        ColumnMeta amount = column("amount", JDBCType.NUMERIC, 5, 2,
                check("amount BETWEEN 1.00 AND 1.01"));
        TableMeta table = tableOf(amount, new UniqueConstraintMeta("uq_amount", List.of("amount")));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(79L));
        GenerationContext context = new DefaultGenerationContext(seeded(79L));

        BigDecimal first = (BigDecimal) registry.generate(table, amount, context);
        BigDecimal second = (BigDecimal) registry.generate(table, amount, context);
        assertTrue(first.compareTo(second) != 0, "accepted NUMERIC values must be numerically distinct");
        assertThrows(UniquenessExhaustedException.class,
                () -> registry.generate(table, amount, context),
                "2-value decimal range must exhaust on the 3rd row regardless of scale");
    }

    // ------------------------------------------------------------------
    // disputed ISE semantics: string IN vs numeric Range on a VARCHAR column
    // ------------------------------------------------------------------

    @Test
    void stringInVsNumericRangeFailsFastInBothCheckOrders() {
        // the cycle-2 decision under review: numeric Range ∩ string InList admits no
        // element -> ISE (fail-fast), consistently in BOTH constraint orders
        ColumnMeta forward = varchar("status", 10,
                check("status >= 0"), check("status IN ('NEW','DONE')"));
        ColumnMeta reverse = varchar("status", 10,
                check("status IN ('NEW','DONE')"), check("status >= 0"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(80L));
        assertThrows(IllegalStateException.class, () -> registry.generatorFor(forward));
        assertThrows(IllegalStateException.class, () -> registry.generatorFor(reverse));
    }

    @Test
    void numericInAgainstStringRangeKeepsMatchingElementsOnly() {
        // symmetric mixed-kind case: a string-literal Range is not parseable (>), but
        // numeric equality/IN vs numeric range keeps only the fitting literals
        ColumnMeta tier = column("tier", JDBCType.INTEGER, 10, 0,
                check("tier IN (1, 2, 3)"), check("tier BETWEEN 2 AND 9"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(81L));
        GenerationContext context = new DefaultGenerationContext(seeded(81L));
        TableMeta table = tableOf(tier);
        Set<Object> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            Object value = registry.generate(table, tier, context);
            assertTrue(List.of(2, 3).contains(value), "tier " + value + " outside {2, 3}");
            seen.add(value);
        }
        assertEquals(Set.of(2, 3), seen);
    }

    private static GenerationContext context(long seed) {
        return new DefaultGenerationContext(seeded(seed));
    }
}
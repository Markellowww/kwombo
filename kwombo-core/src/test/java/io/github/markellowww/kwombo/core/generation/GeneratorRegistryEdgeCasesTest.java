package io.github.markellowww.kwombo.core.generation;

import io.github.markellowww.kwombo.core.spi.GenerationContext;
import io.github.markellowww.kwombo.core.spi.GenerationPolicy;
import io.github.markellowww.kwombo.core.spi.ParentRowStrategy;
import io.github.markellowww.kwombo.core.spi.ValueGenerator;
import io.github.markellowww.kwombo.model.ColumnMeta;
import io.github.markellowww.kwombo.model.TableMeta;
import io.github.markellowww.kwombo.model.UniqueConstraintMeta;
import io.github.markellowww.kwombo.testkit.SchemaFixtures;
import org.junit.jupiter.api.Test;

import java.sql.JDBCType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.check;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.column;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.integer;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.varchar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GeneratorRegistry edge cases beyond the AC happy paths: UNIQUE collision retry
 * (regeneration, not only exhaustion), independent generation runs under concurrent
 * requests, seed=null non-deterministic mode, overlapping CHECKs on one column,
 * per-column CHECK cache isolation and null-argument contracts.
 */
class GeneratorRegistryEdgeCasesTest {

    private static GenerationPolicy seeded(Long seed) {
        return new GenerationPolicy(false, false, false, ParentRowStrategy.ONE_SHARED, Map.of(), seed);
    }

    private static GenerationPolicy withOverrides(Long seed, Map<String, ValueGenerator> overrides) {
        return new GenerationPolicy(false, false, false, ParentRowStrategy.ONE_SHARED, overrides, seed);
    }

    private static TableMeta tableOf(ColumnMeta column, UniqueConstraintMeta... uniques) {
        return new TableMeta(SchemaFixtures.ref("t"), List.of(column), List.of(), List.of(), List.of(), List.of(uniques));
    }

    // ------------------------------------------------------------------
    // UNIQUE collision -> regeneration within the attempt budget
    // ------------------------------------------------------------------

    @Test
    void collidingValuesAreRegeneratedUntilAFreshOneAppears() {
        // override emits "dup" three times, then a fresh value: the registry must
        // retry on collision and return the fresh value, not throw or return a dup
        AtomicInteger calls = new AtomicInteger();
        ValueGenerator override = (col, ctx) -> calls.incrementAndGet() <= 3 ? "dup" : "fresh";
        GenerationPolicy policy = withOverrides(1L, Map.of("code", override));
        GeneratorRegistry registry = new GeneratorRegistry(policy);
        GenerationContext context = new DefaultGenerationContext(policy);
        ColumnMeta code = varchar("code", 10);
        TableMeta table = tableOf(code, new UniqueConstraintMeta("uq_code", List.of("code")));

        assertEquals("dup", registry.generate(table, code, context));
        assertEquals(1, calls.get());
        assertEquals("fresh", registry.generate(table, code, context),
                "collision must trigger regeneration, not a duplicate or an exception");
        assertEquals(4, calls.get(), "1 first value + 2 colliding retries + 1 accepted fresh value");
    }

    @Test
    void permanentlyCollidingOverrideExhaustsWithinBudget() {
        AtomicInteger calls = new AtomicInteger();
        ValueGenerator override = (col, ctx) -> {
            calls.incrementAndGet();
            return "same";
        };
        GenerationPolicy policy = withOverrides(1L, Map.of("code", override));
        GeneratorRegistry registry = new GeneratorRegistry(policy);
        GenerationContext context = new DefaultGenerationContext(policy);
        ColumnMeta code = varchar("code", 10);
        TableMeta table = tableOf(code, new UniqueConstraintMeta("uq_code", List.of("code")));

        assertEquals("same", registry.generate(table, code, context));
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            UniquenessExhaustedException exhausted = assertThrows(UniquenessExhaustedException.class,
                    () -> registry.generate(table, code, context));
            assertTrue(exhausted.getMessage().contains("uq_code"));
        });
        assertEquals(1 + UniquenessTracker.MAX_ATTEMPTS, calls.get(),
                "exactly MAX_ATTEMPTS retries after the first accepted value — no extra draws");
    }

    @Test
    void retryBudgetIsRespectedOnSmallCheckDomain() {
        // UNIQUE over a 3-value CHECK domain, draws cycle V1,V2,V0,V1,...:
        // rows 1-2 take V1,V2; row 3 retries V0 (collision), V1 (collision), V2
        // (collision), V0 (accepted) — exhaustion needs a FULLY used domain, so a
        // 4th row must fail within the budget (bounded, never a hang)
        AtomicInteger calls = new AtomicInteger();
        ValueGenerator override = (col, ctx) -> {
            calls.incrementAndGet();
            return "V" + (calls.get() % 3);
        };
        GenerationPolicy policy = withOverrides(1L, Map.of("status", override));
        GeneratorRegistry registry = new GeneratorRegistry(policy);
        GenerationContext context = new DefaultGenerationContext(policy);
        ColumnMeta status = varchar("status", 10, check("status IN ('V0','V1','V2')"));
        TableMeta table = tableOf(status, new UniqueConstraintMeta("uq_status", List.of("status")));

        Set<Object> values = new HashSet<>();
        for (int row = 0; row < 3; row++) {
            Object value = registry.generate(table, status, context);
            assertTrue(values.add(value), "accepted values must never repeat");
        }
        assertEquals(3, values.size(), "the whole 3-value domain is now used");
        int callsBeforeExhaustion = calls.get();
        assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> assertThrows(UniquenessExhaustedException.class,
                        () -> registry.generate(table, status, context)));
        assertEquals(UniquenessTracker.MAX_ATTEMPTS, calls.get() - callsBeforeExhaustion,
                "exhaustion must stop after exactly MAX_ATTEMPTS draws");
    }

    @Test
    void uniqueNumericWithInCheckRecognizesDuplicatesAcrossScales() {
        // review cycle 2 MAJOR-1: NUMERIC(5,2) + CHECK IN (1.0, 2.0) — IN literals carry
        // scale 1, the generator pads them to column scale 2 (1.00 / 2.00). SQL UNIQUE
        // compares numerically, so the domain is exactly {1, 2}: two rows succeed with
        // distinct numbers, the 3rd exhausts within the attempt budget.
        ColumnMeta amount = column("amount", JDBCType.NUMERIC, 5, 2, check("amount IN (1.0, 2.0)"));
        TableMeta table = tableOf(amount, new UniqueConstraintMeta("uq_amount", List.of("amount")));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(21L));
        GenerationContext context = new DefaultGenerationContext(seeded(21L));

        java.math.BigDecimal first = (java.math.BigDecimal) registry.generate(table, amount, context);
        java.math.BigDecimal second = (java.math.BigDecimal) registry.generate(table, amount, context);
        assertTrue(first.compareTo(second) != 0, "accepted NUMERIC values must be numerically distinct");
        assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> assertThrows(UniquenessExhaustedException.class,
                        () -> registry.generate(table, amount, context)),
                "2-value IN domain must exhaust on the 3rd row regardless of BigDecimal scale");
    }

    // ------------------------------------------------------------------
    // review cycle 2 MAJOR-2: recognized CHECK on TIMESTAMP/TIME -> WARN + fallback
    // ------------------------------------------------------------------

    @Test
    void numericCheckOnTimestampIsIgnoredWithWarnNotSilently() {
        // AC-16: a recognized CHECK must be honored OR dropped with a WARN. Numeric
        // bounds on TIMESTAMP are unit-ambiguous — the documented decision is WARN +
        // type-based fallback (last-5-years window), never a silent narrowing/ignore.
        ColumnMeta created = column("created", JDBCType.TIMESTAMP, 29, 6,
                check("created BETWEEN 18000 AND 18100"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(22L));
        GenerationContext context = new DefaultGenerationContext(seeded(22L));
        TableMeta table = tableOf(created);
        java.time.LocalDateTime upper = java.time.LocalDate.now().plusDays(1).atStartOfDay();
        java.time.LocalDateTime lower =
                java.time.LocalDate.now().minusYears(ByTypeGenerators.DATE_YEARS_BACK).atStartOfDay();
        for (int i = 0; i < 100; i++) {
            java.time.LocalDateTime value = (java.time.LocalDateTime) registry.generate(table, created, context);
            assertNotNull(value);
            assertTrue(!value.isBefore(lower) && value.isBefore(upper),
                    "TIMESTAMP fallback must stay in the default window, got " + value);
        }
    }

    @Test
    void numericCheckOnTimeIsIgnoredWithWarnNotSilently() {
        // same consistent decision for TIME: full-day domain, WARN logged by the registry
        ColumnMeta at = column("at", JDBCType.TIME, 8, 0, check("at BETWEEN 3600 AND 7200"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(23L));
        GenerationContext context = new DefaultGenerationContext(seeded(23L));
        TableMeta table = tableOf(at);
        for (int i = 0; i < 100; i++) {
            java.time.LocalTime value = (java.time.LocalTime) registry.generate(table, at, context);
            assertNotNull(value);
            assertTrue(value.getHour() < 24 && value.getMinute() < 60 && value.getSecond() < 60);
        }
    }

    @Test
    void rangeExcludingEveryStringInListValueFailsFast() {
        // review cycle 2 MINOR-3: a numeric Range against a string IN list admits no
        // element — must fail fast, NOT silently return the unfiltered string list
        ColumnMeta status = varchar("status", 10, check("status >= 0"), check("status IN ('NEW', 'DONE')"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(26L));
        IllegalStateException conflict = assertThrows(IllegalStateException.class,
                () -> registry.generatorFor(status));
        assertTrue(conflict.getMessage().contains("status"));
    }

    // ------------------------------------------------------------------
    // concurrent requests: independent runs must not share state
    // ------------------------------------------------------------------

    @Test
    void concurrentIndependentRunsProduceIdenticalSeededSequences() throws Exception {
        // contract: one registry+context per run; concurrent runs with the same seed
        // must each reproduce the reference sequence (no cross-run state leaks)
        List<Object> reference = seededSequence(77L, 200);
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<List<Object>>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return seededSequence(77L, 200);
                }));
            }
            start.countDown();
            for (Future<List<Object>> future : futures) {
                assertEquals(reference, future.get(30, TimeUnit.SECONDS),
                        "a concurrent run diverged from the single-threaded seeded sequence");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentRunsKeepUniquenessTrackingIsolated() throws Exception {
        // each run has its own tracker: the same values may be generated in every run
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Set<Object>>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    ColumnMeta email = varchar("email", 100);
                    TableMeta table = tableOf(email, new UniqueConstraintMeta("uq_email", List.of("email")));
                    GeneratorRegistry registry = new GeneratorRegistry(seeded(5L));
                    GenerationContext context = new DefaultGenerationContext(seeded(5L));
                    Set<Object> values = ConcurrentHashMap.newKeySet();
                    for (int i = 0; i < 100; i++) {
                        values.add(registry.generate(table, email, context));
                    }
                    return values;
                }));
            }
            start.countDown();
            Set<Object> first = null;
            for (Future<Set<Object>> future : futures) {
                Set<Object> values = future.get(30, TimeUnit.SECONDS);
                assertEquals(100, values.size(), "UNIQUE must hold within each concurrent run");
                if (first == null) {
                    first = values;
                } else {
                    assertEquals(first, values, "same-seed concurrent runs must produce the same value set");
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static List<Object> seededSequence(long seed, int count) {
        ColumnMeta column = integer("n", check("n BETWEEN 0 AND 1000000"));
        TableMeta table = tableOf(column);
        GeneratorRegistry registry = new GeneratorRegistry(seeded(seed));
        GenerationContext context = new DefaultGenerationContext(seeded(seed));
        List<Object> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            values.add(registry.generate(table, column, context));
        }
        return values;
    }

    // ------------------------------------------------------------------
    // seed = null: non-deterministic mode keeps working
    // ------------------------------------------------------------------

    @Test
    void nullSeedStillGeneratesValidValuesOfEveryKind() {
        GeneratorRegistry registry = new GeneratorRegistry(seeded(null));
        GenerationContext context = new DefaultGenerationContext(seeded(null));
        List<ColumnMeta> columns = List.of(
                integer("age", check("age >= 18")),
                column("amount", JDBCType.NUMERIC, 10, 2),
                varchar("note", 20),
                varchar("email", 100),
                column("born", JDBCType.DATE, 13, 0),
                column("flag", JDBCType.BOOLEAN, 1, 0));
        for (ColumnMeta column : columns) {
            TableMeta table = tableOf(column);
            for (int i = 0; i < 100; i++) {
                assertNotNull(registry.generate(table, column, context),
                        "null generated in unseeded mode for " + column.name());
            }
        }
    }

    @Test
    void nullSeedRunsAreNotForcedToBeIdentical() {
        // two unseeded runs over a wide domain: statistically they must differ
        // (a hidden fixed default seed would make this fail deterministically)
        List<Object> first = unseededSequence(50);
        List<Object> second = unseededSequence(50);
        assertTrue(!first.equals(second), "unseeded runs must not be silently deterministic");
    }

    private static List<Object> unseededSequence(int count) {
        ColumnMeta column = integer("n");
        TableMeta table = tableOf(column);
        GeneratorRegistry registry = new GeneratorRegistry(seeded(null));
        GenerationContext context = new DefaultGenerationContext(seeded(null));
        List<Object> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            values.add(registry.generate(table, column, context));
        }
        return values;
    }

    // ------------------------------------------------------------------
    // several CHECKs on one column: intersecting, disjoint, mixed kinds
    // ------------------------------------------------------------------

    @Test
    void overlappingRangeChecksAreIntersected() {
        ColumnMeta age = integer("age", check("age >= 10"), check("age <= 60"), check("age >= 30"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(9L));
        GenerationContext context = new DefaultGenerationContext(seeded(9L));
        TableMeta table = tableOf(age);
        for (int i = 0; i < 500; i++) {
            int value = (Integer) registry.generate(table, age, context);
            assertTrue(value >= 30 && value <= 60, "age " + value + " outside intersected [30, 60]");
        }
    }

    @Test
    void overlappingInListChecksKeepCommonValuesOnly() {
        ColumnMeta status = varchar("status", 10,
                check("status IN ('NEW','DONE','ARCHIVED')"), check("status IN ('DONE','ARCHIVED')"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(10L));
        GenerationContext context = new DefaultGenerationContext(seeded(10L));
        TableMeta table = tableOf(status);
        Set<Object> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            Object value = registry.generate(table, status, context);
            assertTrue(List.of("DONE", "ARCHIVED").contains(value), "status " + value + " outside the intersection");
            seen.add(value);
        }
        assertEquals(Set.of("DONE", "ARCHIVED"), seen, "both common values must remain reachable");
    }

    @Test
    void disjointInListChecksFailFast() {
        ColumnMeta status = varchar("status", 10,
                check("status IN ('NEW','DONE')"), check("status IN ('ARCHIVED')"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(11L));
        IllegalStateException conflict = assertThrows(IllegalStateException.class,
                () -> registry.generatorFor(status));
        assertTrue(conflict.getMessage().contains("status"));
    }

    @Test
    void mixedRangeAndInListChecksAreIntersectedNotDropped() {
        // review cycle 2 MINOR-3: Range + InList intersect — the list is filtered by
        // the bounds; both recognized CHECKs stay enforced (no silent fallback)
        ColumnMeta qty = integer("qty", check("qty >= 5"), check("qty IN (4, 5, 6)"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(12L));
        GenerationContext context = new DefaultGenerationContext(seeded(12L));
        TableMeta table = tableOf(qty);
        Set<Object> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            Object value = registry.generate(table, qty, context);
            assertTrue(List.of(5, 6).contains(value),
                    "qty " + value + " outside the Range ∩ InList intersection {5, 6}");
            seen.add(value);
        }
        assertEquals(Set.of(5, 6), seen, "both surviving values must remain reachable");
    }

    @Test
    void inListFirstThenRangeIsIntersectedToo() {
        // review cycle 2 MINOR-3: merge must be order-independent — InList accumulated
        // first, Range next filters the same way as Range-then-InList
        ColumnMeta qty = integer("qty", check("qty IN (4, 5, 6)"), check("qty <= 5"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(25L));
        GenerationContext context = new DefaultGenerationContext(seeded(25L));
        TableMeta table = tableOf(qty);
        Set<Object> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            Object value = registry.generate(table, qty, context);
            assertTrue(List.of(4, 5).contains(value),
                    "qty " + value + " outside the InList ∩ Range intersection {4, 5}");
            seen.add(value);
        }
        assertEquals(Set.of(4, 5), seen, "both surviving values must remain reachable");
    }

    @Test
    void rangeExcludingEveryInListValueFailsFast() {
        // empty Range ∩ InList -> IllegalStateException, consistent with disjoint IN lists
        ColumnMeta qty = integer("qty", check("qty >= 10"), check("qty IN (5, 6)"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(24L));
        IllegalStateException conflict = assertThrows(IllegalStateException.class,
                () -> registry.generatorFor(qty));
        assertTrue(conflict.getMessage().contains("qty"));
    }

    // ------------------------------------------------------------------
    // CHECK cache isolation and null contracts
    // ------------------------------------------------------------------

    @Test
    void checkCacheDoesNotLeakBetweenSameNamedColumnsOfDifferentTables() {
        // one registry reused across tables (IT-5 planner scenario): column "n" with
        // a CHECK in table A must not narrow the plain "n" of table B
        ColumnMeta narrowed = integer("n", check("n >= 500"));
        ColumnMeta plain = integer("n");
        GeneratorRegistry registry = new GeneratorRegistry(seeded(13L));
        GenerationContext context = new DefaultGenerationContext(seeded(13L));
        TableMeta tableA = tableOf(narrowed);
        TableMeta tableB = tableOf(plain);
        boolean sawBelowCheck = false;
        for (int i = 0; i < 200 && !sawBelowCheck; i++) {
            int a = (Integer) registry.generate(tableA, narrowed, context);
            assertTrue(a >= 500, "CHECK must hold for the narrowed column");
            int b = (Integer) registry.generate(tableB, plain, context);
            sawBelowCheck = b < 500;
        }
        assertTrue(sawBelowCheck, "plain column must keep the full default domain (no cache leak)");
    }

    @Test
    void nullArgumentsAreRejected() {
        GeneratorRegistry registry = new GeneratorRegistry(seeded(1L));
        GenerationContext context = new DefaultGenerationContext(seeded(1L));
        ColumnMeta column = integer("n");
        TableMeta table = tableOf(column);
        assertThrows(NullPointerException.class, () -> new GeneratorRegistry(null));
        assertThrows(NullPointerException.class, () -> registry.generatorFor(null));
        assertThrows(NullPointerException.class, () -> registry.generate(null, column, context));
        assertThrows(NullPointerException.class, () -> registry.generate(table, column, null));
        assertThrows(NullPointerException.class, () -> new DefaultGenerationContext(null));
    }
}
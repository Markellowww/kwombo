package io.github.markellowww.kwombo.core.generation;

import io.github.markellowww.kwombo.core.spi.GenerationContext;
import io.github.markellowww.kwombo.core.spi.GenerationPolicy;
import io.github.markellowww.kwombo.core.spi.ParentRowStrategy;
import io.github.markellowww.kwombo.core.spi.ValueGenerator;
import io.github.markellowww.kwombo.model.CheckConstraint;
import io.github.markellowww.kwombo.model.ColumnMeta;
import io.github.markellowww.kwombo.model.TableMeta;
import io.github.markellowww.kwombo.model.UniqueConstraintMeta;
import io.github.markellowww.kwombo.testkit.SchemaFixtures;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.JDBCType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.check;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.column;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.integer;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.varchar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GeneratorRegistry acceptance tests of plan §7 IT-4: AC-14 (NOT NULL never null),
 * AC-15 (UNIQUE distinctness + bounded exhaustion), AC-16 (CHECK narrowing + fallback),
 * AC-17 (override priority, size/scale limits), AC-18 (seed determinism), plus composite
 * UNIQUE and sequence determinism.
 */
class GeneratorRegistryTest {

    private static GenerationPolicy seeded(long seed) {
        return new GenerationPolicy(false, false, false, ParentRowStrategy.ONE_SHARED, Map.of(), seed);
    }

    private static TableMeta tableOf(ColumnMeta column, UniqueConstraintMeta... uniques) {
        return new TableMeta(SchemaFixtures.ref("t"), List.of(column), List.of(), List.of(), List.of(), List.of(uniques));
    }

    // ------------------------------------------------------------------
    // AC-14: NOT NULL without DEFAULT — 1000 generations, never null
    // ------------------------------------------------------------------

    @Test
    void ac14NotNullColumnNeverYieldsNullAcrossAllTypes() {
        GeneratorRegistry registry = new GeneratorRegistry(seeded(14L));
        GenerationContext context = new DefaultGenerationContext(seeded(14L));
        List<ColumnMeta> columns = List.of(
                integer("age"),
                column("big", JDBCType.BIGINT, 19, 0),
                column("small", JDBCType.SMALLINT, 5, 0),
                column("amount", JDBCType.NUMERIC, 10, 2),
                column("flag", JDBCType.BOOLEAN, 1, 0),
                column("born", JDBCType.DATE, 13, 0),
                column("created", JDBCType.TIMESTAMP, 29, 6),
                varchar("name", 50),
                varchar("email", 100),
                column("token", JDBCType.OTHER, 36, 0));
        for (ColumnMeta column : columns) {
            TableMeta table = tableOf(column);
            for (int i = 0; i < 1000; i++) {
                assertNotNull(registry.generate(table, column, context),
                        "null generated for NOT NULL column " + column.name() + " at row " + i);
            }
        }
    }

    // ------------------------------------------------------------------
    // AC-15: UNIQUE(email) 500 distinct; UNIQUE + CHECK of 2 values fails on 3rd
    // ------------------------------------------------------------------

    @Test
    void ac15UniqueEmailProduces500DistinctValues() {
        ColumnMeta email = varchar("email", 100);
        TableMeta table = tableOf(email, new UniqueConstraintMeta("uq_email", List.of("email")));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(15L));
        GenerationContext context = new DefaultGenerationContext(seeded(15L));
        Set<Object> values = new HashSet<>();
        for (int i = 0; i < 500; i++) {
            values.add(registry.generate(table, email, context));
        }
        assertEquals(500, values.size(), "UNIQUE email must yield 500 distinct values");
    }

    @Test
    void ac15UniqueOverTwoValueCheckDomainFailsOnThirdRow() {
        // lesson №19: exhaustion-path tests must not be able to hang the suite
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            ColumnMeta status = varchar("status", 10, check("status IN ('NEW','DONE')"));
            TableMeta table = tableOf(status, new UniqueConstraintMeta("uq_status", List.of("status")));
            GeneratorRegistry registry = new GeneratorRegistry(seeded(15L));
            GenerationContext context = new DefaultGenerationContext(seeded(15L));
            Object first = registry.generate(table, status, context);
            Object second = registry.generate(table, status, context);
            assertNotEquals(first, second);
            UniquenessExhaustedException exhausted = assertThrows(UniquenessExhaustedException.class,
                    () -> registry.generate(table, status, context));
            assertTrue(exhausted.getMessage().contains("uq_status"), "message names the constraint");
            assertTrue(exhausted.getMessage().contains("status"), "message names the column");
            assertTrue(exhausted.getMessage().contains("20"), "message names the attempt limit");
        });
    }

    @Test
    void compositeUniqueAllowsRepeatedMemberValuesInDistinctCombinations() {
        // UNIQUE(code, seq), code IN ('A','B'), seq plain INTEGER: 'A' may repeat in
        // every row as long as the (code, seq) combination stays unique. Registration
        // is deferred to the LAST member — early (code, null) placeholders must NOT
        // occupy domain slots (regression: premature exhaustion on row 2).
        ColumnMeta code = varchar("code", 5, check("code IN ('A','B')"));
        ColumnMeta seq = integer("seq");
        TableMeta table = new TableMeta(SchemaFixtures.ref("t"), List.of(code, seq), List.of(),
                List.of(), List.of(), List.of(new UniqueConstraintMeta("uq_code_seq", List.of("code", "seq"))));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(42L));
        GenerationContext context = new DefaultGenerationContext(seeded(42L));
        Set<List<Object>> combinations = new HashSet<>();
        for (int row = 0; row < 100; row++) {
            context.currentRowValues().clear();
            Object codeValue = registry.generate(table, code, context);
            Object seqValue = registry.generate(table, seq, context);
            combinations.add(List.of(codeValue, seqValue));
        }
        assertEquals(100, combinations.size(), "100 rows must yield 100 distinct combinations");
    }

    @Test
    void compositeUniqueExhaustsWithBoundedExceptionOnTinyDomain() {
        // UNIQUE(code, seq) with 2x2 CHECK domains -> at most 4 combinations exist.
        // Contract: members are generated in constraint order; when the LAST member
        // collides with all used combinations for the pinned earlier member, the
        // bounded exception fires (row-level backtracking is the planner's job, IT-5).
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            ColumnMeta code = varchar("code", 5, check("code IN ('A','B')"));
            ColumnMeta seq = integer("seq", check("seq IN (1, 2)"));
            TableMeta table = new TableMeta(SchemaFixtures.ref("t"), List.of(code, seq), List.of(),
                    List.of(), List.of(), List.of(new UniqueConstraintMeta("uq_code_seq", List.of("code", "seq"))));
            GeneratorRegistry registry = new GeneratorRegistry(seeded(42L));
            GenerationContext context = new DefaultGenerationContext(seeded(42L));
            Set<List<Object>> combinations = new HashSet<>();
            UniquenessExhaustedException exhausted = null;
            for (int row = 0; row < 10 && exhausted == null; row++) {
                context.currentRowValues().clear();
                Object codeValue = registry.generate(table, code, context);
                try {
                    Object seqValue = registry.generate(table, seq, context);
                    assertTrue(combinations.add(List.of(codeValue, seqValue)),
                            "registered combinations must never repeat");
                } catch (UniquenessExhaustedException e) {
                    exhausted = e;
                }
            }
            assertNotNull(exhausted, "exhaustion must happen on a domain of 4 combinations");
            assertTrue(combinations.size() <= 4);
            assertTrue(exhausted.getMessage().contains("uq_code_seq"));
            assertTrue(exhausted.getMessage().contains("20"), "message names the attempt limit");
        });
    }

    // ------------------------------------------------------------------
    // AC-16: CHECK narrowing is honored; unrecognized CHECK falls back by type
    // ------------------------------------------------------------------

    @Test
    void ac16AgeGreaterOrEqual18IsHonored() {
        ColumnMeta age = integer("age", check("age >= 18"));
        TableMeta table = tableOf(age);
        GeneratorRegistry registry = new GeneratorRegistry(seeded(16L));
        GenerationContext context = new DefaultGenerationContext(seeded(16L));
        for (int i = 0; i < 1000; i++) {
            int value = (Integer) registry.generate(table, age, context);
            assertTrue(value >= 18, "age " + value + " violates age >= 18");
        }
    }

    @Test
    void ac16BetweenRangeIsHonored() {
        ColumnMeta score = integer("score", check("score BETWEEN 0 AND 100"));
        TableMeta table = tableOf(score);
        GeneratorRegistry registry = new GeneratorRegistry(seeded(16L));
        GenerationContext context = new DefaultGenerationContext(seeded(16L));
        for (int i = 0; i < 1000; i++) {
            int value = (Integer) registry.generate(table, score, context);
            assertTrue(value >= 0 && value <= 100, "score " + value + " outside [0, 100]");
        }
    }

    @Test
    void ac16InListIsHonored() {
        ColumnMeta status = varchar("status", 10, check("status IN ('NEW','DONE')"));
        TableMeta table = tableOf(status);
        GeneratorRegistry registry = new GeneratorRegistry(seeded(16L));
        GenerationContext context = new DefaultGenerationContext(seeded(16L));
        for (int i = 0; i < 1000; i++) {
            Object value = registry.generate(table, status, context);
            assertTrue(List.of("NEW", "DONE").contains(value), "status " + value + " outside the IN list");
        }
    }

    @Test
    void ac16UnrecognizedCheckFallsBackToTypeGeneration() {
        // function-call CHECK is not a supported simple pattern -> WARN + type fallback:
        // values still come from the plain INTEGER domain, generation does not fail
        ColumnMeta qty = integer("qty", check("length(note) > 3"));
        TableMeta table = tableOf(qty);
        GeneratorRegistry registry = new GeneratorRegistry(seeded(16L));
        GenerationContext context = new DefaultGenerationContext(seeded(16L));
        for (int i = 0; i < 100; i++) {
            Object value = registry.generate(table, qty, context);
            assertNotNull(value);
            assertTrue(value instanceof Integer, "fallback must use the type generator");
        }
    }

    @Test
    void conflictingChecksFailFastWithDiagnostics() {
        ColumnMeta age = integer("age", check("age >= 20"), check("age <= 10"));
        GeneratorRegistry registry = new GeneratorRegistry(seeded(1L));
        IllegalStateException conflict = assertThrows(IllegalStateException.class,
                () -> registry.generatorFor(age));
        assertTrue(conflict.getMessage().contains("age"));
    }

    // ------------------------------------------------------------------
    // AC-17: override wins over heuristic; size and scale limits
    // ------------------------------------------------------------------

    @Test
    void ac17OverrideWinsOverEmailHeuristic() {
        ValueGenerator override = (col, ctx) -> "fixed@example.com";
        GenerationPolicy policy = new GenerationPolicy(false, false, false, ParentRowStrategy.ONE_SHARED,
                Map.of("email", override), 17L);
        GeneratorRegistry registry = new GeneratorRegistry(policy);
        GenerationContext context = new DefaultGenerationContext(policy);
        ColumnMeta email = varchar("email", 100);
        assertEquals("fixed@example.com", registry.generate(tableOf(email), email, context));
    }

    @Test
    void heuristicAppliesWithoutOverride() {
        GeneratorRegistry registry = new GeneratorRegistry(seeded(17L));
        GenerationContext context = new DefaultGenerationContext(seeded(17L));
        ColumnMeta email = varchar("email", 100);
        Object value = registry.generate(tableOf(email), email, context);
        assertTrue(String.valueOf(value).contains("@"), "email heuristic must produce an email, got: " + value);
    }

    @Test
    void ac17Varchar10NeverExceedsTenCharacters() {
        GeneratorRegistry registry = new GeneratorRegistry(seeded(17L));
        GenerationContext context = new DefaultGenerationContext(seeded(17L));
        // both a heuristic column (faker values are long -> retried/truncated) and a plain one
        for (ColumnMeta column : List.of(varchar("address", 10), varchar("note", 10))) {
            TableMeta table = tableOf(column);
            for (int i = 0; i < 500; i++) {
                String value = (String) registry.generate(table, column, context);
                assertTrue(value.length() <= 10, column.name() + " value '" + value + "' exceeds size 10");
            }
        }
    }

    @Test
    void ac17Numeric10Scale2NeverExceedsScale2() {
        ColumnMeta amount = column("amount", JDBCType.NUMERIC, 10, 2);
        TableMeta table = tableOf(amount);
        GeneratorRegistry registry = new GeneratorRegistry(seeded(17L));
        GenerationContext context = new DefaultGenerationContext(seeded(17L));
        for (int i = 0; i < 1000; i++) {
            BigDecimal value = (BigDecimal) registry.generate(table, amount, context);
            assertTrue(value.scale() <= 2, "scale " + value.scale() + " exceeds 2 for " + value);
            assertTrue(value.precision() - value.scale() <= 8, "integer part of " + value + " exceeds precision 10,2");
        }
    }

    // ------------------------------------------------------------------
    // AC-18: same seed -> identical values; sequence determinism
    // ------------------------------------------------------------------

    @Test
    void ac18SameSeedProducesIdenticalRowValues() {
        List<ColumnMeta> columns = List.of(
                integer("age", check("age >= 18")),
                varchar("email", 100),
                varchar("first_name", 50),
                column("amount", JDBCType.NUMERIC, 10, 2),
                column("born", JDBCType.DATE, 13, 0));
        List<Object> first = generateRow(columns, 18L);
        List<Object> second = generateRow(columns, 18L);
        assertEquals(first, second, "same seed must reproduce identical row values");
    }

    @Test
    void differentSeedsProduceDifferentValues() {
        List<ColumnMeta> columns = List.of(integer("age"), varchar("note", 30));
        assertNotEquals(generateRow(columns, 1L), generateRow(columns, 2L));
    }

    @Test
    void sameSeedReproducesTheWholeValueSequence() {
        assertEquals(generateSequence(180L, 200), generateSequence(180L, 200),
                "a seeded run must reproduce the entire sequence, not only the first value");
    }

    @Test
    void oneContextKeepsAdvancingTheRandomStream() {
        // consecutive calls on ONE context must not restart the sequence (no per-call reseed)
        ColumnMeta note = varchar("note", 30);
        TableMeta table = tableOf(note);
        GeneratorRegistry registry = new GeneratorRegistry(seeded(181L));
        GenerationContext context = new DefaultGenerationContext(seeded(181L));
        Set<Object> values = new HashSet<>();
        for (int i = 0; i < 50; i++) {
            values.add(registry.generate(table, note, context));
        }
        assertTrue(values.size() > 1, "a single context must advance its random stream");
    }

    private static List<Object> generateRow(List<ColumnMeta> columns, long seed) {
        GeneratorRegistry registry = new GeneratorRegistry(seeded(seed));
        GenerationContext context = new DefaultGenerationContext(seeded(seed));
        List<Object> row = new ArrayList<>();
        for (ColumnMeta column : columns) {
            Object value = registry.generate(tableOf(column), column, context);
            context.currentRowValues().put(column.name(), value);
            row.add(value);
        }
        return row;
    }

    private static List<Object> generateSequence(long seed, int count) {
        ColumnMeta column = integer("n", new CheckConstraint("chk_n", "n BETWEEN 0 AND 1000000"));
        TableMeta table = tableOf(column);
        GeneratorRegistry registry = new GeneratorRegistry(seeded(seed));
        GenerationContext context = new DefaultGenerationContext(seeded(seed));
        List<Object> values = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            values.add(registry.generate(table, column, context));
        }
        return values;
    }
}
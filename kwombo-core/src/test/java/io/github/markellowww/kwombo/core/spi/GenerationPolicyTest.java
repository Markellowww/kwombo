package io.github.markellowww.kwombo.core.spi;

import io.github.markellowww.kwombo.model.ColumnMeta;
import org.junit.jupiter.api.Test;

import java.sql.JDBCType;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GenerationPolicy contract (plan §5.1): defaults, defensive copies (IT-1 convention),
 * nullable randomSeed, ValueGenerator lambda shape.
 */
class GenerationPolicyTest {

    @Test
    void defaultsMatchPlan() {
        GenerationPolicy policy = GenerationPolicy.defaults();
        assertFalse(policy.skipNullableForeignKeys());
        assertFalse(policy.preferDefaultsOverGeneration());
        assertFalse(policy.wrapInDeferredTransaction());
        assertEquals(ParentRowStrategy.ONE_SHARED, policy.parentRowStrategy());
        assertTrue(policy.columnOverrides().isEmpty());
        assertNull(policy.randomSeed(), "no fixed seed by default");
    }

    @Test
    void columnOverridesAreDefensivelyCopiedAndUnmodifiable() {
        ValueGenerator generator = (column, context) -> "fixed";
        Map<String, ValueGenerator> source = new HashMap<>();
        source.put("email", generator);
        GenerationPolicy policy = new GenerationPolicy(false, false, false,
                ParentRowStrategy.ONE_SHARED, source, 42L);

        source.put("intruder", generator); // mutating the source must not affect the record
        assertEquals(1, policy.columnOverrides().size());
        assertSame(generator, policy.columnOverrides().get("email"));
        assertThrows(UnsupportedOperationException.class,
                () -> policy.columnOverrides().put("another", generator));
    }

    @Test
    void mandatoryFieldsAreRejectedWhenNull() {
        assertThrows(NullPointerException.class, () -> new GenerationPolicy(
                false, false, false, null, Map.of(), null));
        assertThrows(NullPointerException.class, () -> new GenerationPolicy(
                false, false, false, ParentRowStrategy.ONE_SHARED, null, null));
    }

    @Test
    void valueGeneratorIsAFunctionalInterfaceOverColumnAndContext() {
        ColumnMeta column = new ColumnMeta("age", JDBCType.INTEGER, "int4", 10, 0,
                false, false, null, List.of());
        GenerationContext context = new GenerationContext() {
            @Override
            public Map<String, Object> currentRowValues() {
                return Map.of("id", 1L);
            }

            @Override
            public UniquenessTracker uniquenessTracker() {
                return new UniquenessTracker() {
                    @Override
                    public boolean isUnique(String constraintName, List<Object> values) {
                        return true; // stub until IT-4
                    }

                    @Override
                    public void register(String constraintName, List<Object> values) {
                        // no-op stub until IT-4
                    }
                };
            }
        };
        ValueGenerator generator = (col, ctx) -> ctx.currentRowValues().get("id");
        assertEquals(1L, generator.generate(column, context));
        assertTrue(context.uniquenessTracker().isUnique("uq", List.of(1L)));
    }
}
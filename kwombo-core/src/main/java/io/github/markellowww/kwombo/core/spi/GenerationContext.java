package io.github.markellowww.kwombo.core.spi;

import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Generation context contract (plan §5.2, extended in IT-4): values of the row being
 * generated, a uniqueness tracker and the seeded random source.
 *
 * <p>{@link #random()} is the single source of randomness for built-in generators;
 * with a fixed {@link GenerationPolicy#randomSeed()} the whole run is reproducible
 * (AC-18). The default implementation returns a fresh unseeded {@link Random} so
 * minimal/stub contexts (IT-3 shape) keep compiling and working.
 */
public interface GenerationContext {

    /**
     * Values already generated for the current row, keyed by column name.
     * Implementations must expose a deterministic iteration order (lesson №7).
     */
    Map<String, Object> currentRowValues();

    /** Tracks generated values of UNIQUE constraints to avoid duplicates. */
    UniquenessTracker uniquenessTracker();

    /**
     * Random source shared by all generators of the current generation run.
     * Implementations backed by a seeded policy MUST return the same instance for
     * every call so the value sequence is reproducible (AC-18).
     */
    default Random random() {
        return new Random();
    }

    /**
     * Minimal uniqueness-tracker contract. A value list is positionally aligned with
     * the constraint's column list. The real implementation with the 20-attempt limit
     * is {@code core.generation.UniquenessTracker} (IT-4); stubs remain valid for tests.
     */
    interface UniquenessTracker {

        /** Whether the value combination has not been used yet for the constraint. */
        boolean isUnique(String constraintName, List<Object> values);

        /** Registers the value combination as used for the constraint. */
        void register(String constraintName, List<Object> values);
    }
}
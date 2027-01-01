package io.github.markellowww.kwombo.core.spi;

import java.util.List;
import java.util.Map;

/**
 * Minimal generation context contract for IT-3 (plan §5.2): values of the row being
 * generated plus a uniqueness tracker. The real tracker implementation
 * ({@code UniquenessTracker}, attempt limit, seed-aware random) arrives in IT-4;
 * until then {@link #uniquenessTracker()} may return a no-op stub.
 */
public interface GenerationContext {

    /**
     * Values already generated for the current row, keyed by column name.
     * Implementations must expose a deterministic iteration order (lesson №7).
     */
    Map<String, Object> currentRowValues();

    /** Tracks generated values of UNIQUE constraints to avoid duplicates (real impl in IT-4). */
    UniquenessTracker uniquenessTracker();

    /**
     * Minimal uniqueness-tracker contract (stub allowed until IT-4).
     * A value list is positionally aligned with the constraint's column list.
     */
    interface UniquenessTracker {

        /** Whether the value combination has not been used yet for the constraint. */
        boolean isUnique(String constraintName, List<Object> values);

        /** Registers the value combination as used for the constraint. */
        void register(String constraintName, List<Object> values);
    }
}
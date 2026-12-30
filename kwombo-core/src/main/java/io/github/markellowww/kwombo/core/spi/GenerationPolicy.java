package io.github.markellowww.kwombo.core.spi;

import java.util.Map;
import java.util.Objects;

/**
 * Immutable knobs driving graph resolution, generation and planning (plan §5.1).
 * Lives in {@code core.spi} because graph, generation and planner all need it.
 *
 * <p>{@code columnOverrides} maps a column name of the <em>target</em> table to a
 * user-supplied generator. {@code randomSeed} may be {@code null} (non-deterministic
 * generation); a fixed seed makes runs reproducible (AC-18).
 */
public record GenerationPolicy(
    boolean skipNullableForeignKeys,
    boolean preferDefaultsOverGeneration,
    boolean wrapInDeferredTransaction,
    ParentRowStrategy parentRowStrategy,
    Map<String, ValueGenerator> columnOverrides,
    Long randomSeed
) {

    public GenerationPolicy {
        Objects.requireNonNull(parentRowStrategy, "parentRowStrategy");
        Objects.requireNonNull(columnOverrides, "columnOverrides");
        columnOverrides = Map.copyOf(columnOverrides);
        // randomSeed may be null: no fixed seed requested.
    }

    /** Defaults (plan §5.1): generate everything, no deferring, one shared parent, no seed. */
    public static GenerationPolicy defaults() {
        return new GenerationPolicy(false, false, false, ParentRowStrategy.ONE_SHARED, Map.of(), null);
    }
}
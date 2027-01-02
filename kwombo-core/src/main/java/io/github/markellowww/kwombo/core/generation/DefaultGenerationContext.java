package io.github.markellowww.kwombo.core.generation;

import io.github.markellowww.kwombo.core.spi.GenerationContext;
import io.github.markellowww.kwombo.core.spi.GenerationPolicy;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Random;

/**
 * Default {@link GenerationContext} of a generation run (IT-4): the values of the row
 * being generated (deterministic insertion order, lesson №7), the shared
 * {@link UniquenessTracker} and ONE random source for the whole run.
 *
 * <p>With {@link GenerationPolicy#randomSeed()} set, the random is seeded and the value
 * sequence is reproducible (AC-18); without a seed each run is non-deterministic.
 * The planner (IT-5) creates one context per run and clears {@link #currentRowValues()}
 * between rows; the tracker lives across rows.
 */
public final class DefaultGenerationContext implements GenerationContext {

    private final Map<String, Object> rowValues = new LinkedHashMap<>();
    private final UniquenessTracker tracker;
    private final Random random;

    public DefaultGenerationContext(GenerationPolicy policy) {
        // qualified: the simple name "UniquenessTracker" resolves to the inherited
        // nested SPI interface, not to the same-package implementation class
        this(policy, new io.github.markellowww.kwombo.core.generation.UniquenessTracker());
    }

    public DefaultGenerationContext(GenerationPolicy policy, UniquenessTracker tracker) {
        Objects.requireNonNull(policy, "policy");
        this.tracker = Objects.requireNonNull(tracker, "tracker");
        this.random = policy.randomSeed() == null ? new Random() : new Random(policy.randomSeed());
    }

    /** Mutable, insertion-ordered view of the current row; the planner fills it column by column. */
    @Override
    public Map<String, Object> currentRowValues() {
        return rowValues;
    }

    @Override
    public UniquenessTracker uniquenessTracker() {
        return tracker;
    }

    @Override
    public Random random() {
        return random;
    }
}
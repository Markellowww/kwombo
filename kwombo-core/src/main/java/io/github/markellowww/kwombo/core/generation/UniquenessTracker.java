package io.github.markellowww.kwombo.core.generation;

import io.github.markellowww.kwombo.core.spi.GenerationContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Real uniqueness tracker (plan §7 IT-4, replaces the IT-3 stub): per constraint name
 * a set of already-used value combinations ({@code Set<List<Object>>}); a combination
 * is positionally aligned with the constraint's column list, so composite UNIQUE works
 * the same as single-column UNIQUE.
 *
 * <p>The retry budget ({@value #MAX_ATTEMPTS} attempts, plan R7) is enforced by
 * {@link GeneratorRegistry#generate}: on collision the value is regenerated; when the
 * budget is exhausted a {@link UniquenessExhaustedException} is thrown — never an
 * infinite loop (AC-15: UNIQUE + CHECK of 2 values fails on the 3rd row).
 *
 * <p>Not thread-safe: one tracker belongs to one generation run (the planner owns it).
 */
public final class UniquenessTracker implements GenerationContext.UniquenessTracker {

    /** Maximum generation attempts per UNIQUE-constrained value (plan R7). */
    public static final int MAX_ATTEMPTS = 20;

    private final Map<String, Set<List<Object>>> usedValues = new HashMap<>();

    @Override
    public boolean isUnique(String constraintName, List<Object> values) {
        Objects.requireNonNull(constraintName, "constraintName");
        Objects.requireNonNull(values, "values");
        return !usedValues.getOrDefault(constraintName, Set.of()).contains(values);
    }

    @Override
    public void register(String constraintName, List<Object> values) {
        Objects.requireNonNull(constraintName, "constraintName");
        Objects.requireNonNull(values, "values");
        // null-tolerant copy: a nullable member of a composite UNIQUE (or a column not
        // yet generated) contributes null — List.copyOf would throw NPE on such elements
        usedValues.computeIfAbsent(constraintName, name -> new HashSet<>())
                .add(Collections.unmodifiableList(new ArrayList<>(values)));
    }
}
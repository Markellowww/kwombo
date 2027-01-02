package io.github.markellowww.kwombo.core.generation;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * Parsed constraint of a single column (plan §3.3: sealed {@code CheckRange} with
 * {@code Range} / {@code InList} variants). Bounds are inclusive and represented as
 * {@link BigDecimal} so both integer and decimal CHECKs share one shape; an
 * {@code InList} holds the raw literal values (numbers as BigDecimal, strings as String).
 *
 * <p>Produced by {@link SimpleCheckParser}; consumed by {@link ByTypeGenerators} to
 * narrow the generated domain. Variants are immutable (IT-1 defensive-copy convention).
 */
public sealed interface CheckRange permits CheckRange.Range, CheckRange.InList {

    /** Inclusive numeric bounds; a {@code null} bound means unbounded on that side. */
    record Range(BigDecimal min, BigDecimal max) implements CheckRange {

        public Range {
            if (min != null && max != null && min.compareTo(max) > 0) {
                throw new IllegalArgumentException("Empty CHECK range: min " + min + " > max " + max);
            }
        }
    }

    /** Non-empty list of allowed literal values (IN (...) / = ANY (ARRAY[...]) / col = literal). */
    record InList(List<Object> values) implements CheckRange {

        public InList {
            Objects.requireNonNull(values, "values");
            if (values.isEmpty()) {
                throw new IllegalArgumentException("IN list must not be empty");
            }
            values = List.copyOf(values);
        }
    }
}
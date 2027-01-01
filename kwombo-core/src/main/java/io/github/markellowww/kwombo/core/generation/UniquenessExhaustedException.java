package io.github.markellowww.kwombo.core.generation;

/**
 * Thrown when a UNIQUE constraint cannot be satisfied within the bounded retry budget
 * (plan R7 / AC-15): e.g. UNIQUE over a CHECK domain of two values on the third row.
 * The message names the constraint, the columns and the attempt limit — no row data.
 */
public class UniquenessExhaustedException extends RuntimeException {

    public UniquenessExhaustedException(String message) {
        super(message);
    }
}
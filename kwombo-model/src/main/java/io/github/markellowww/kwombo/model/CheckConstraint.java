package io.github.markellowww.kwombo.model;

import java.util.Objects;

/**
 * Raw CHECK constraint as returned by the DBMS: constraint name (for logs and error
 * messages) and the unmodified expression text, e.g. {@code "(age >= 18)"}.
 * Parsing is done later by the generation layer, not here.
 */
public record CheckConstraint(String name, String rawExpression) {

    public CheckConstraint {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(rawExpression, "rawExpression");
    }
}
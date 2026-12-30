package io.github.markellowww.kwombo.core.graph;

/**
 * A NOT NULL foreign-key cycle cannot be resolved without deferred constraint
 * checking (plan §4.3): thrown when {@code wrapInDeferredTransaction} is off.
 * The message lists the participating tables and constraint names.
 */
public class UnresolvableCycleException extends RuntimeException {

    public UnresolvableCycleException(String message) {
        super(message);
    }
}
package io.github.markellowww.kwombo.core.generation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * UniquenessTracker: per-constraint combination sets, positional composite values,
 * null-tolerant registration (nullable members / not-yet-generated columns).
 */
class UniquenessTrackerTest {

    @Test
    void unseenCombinationIsUnique() {
        UniquenessTracker tracker = new UniquenessTracker();
        assertTrue(tracker.isUnique("uq", List.of("a")));
    }

    @Test
    void registeredCombinationIsNoLongerUnique() {
        UniquenessTracker tracker = new UniquenessTracker();
        tracker.register("uq", List.of("a"));
        assertFalse(tracker.isUnique("uq", List.of("a")));
        assertTrue(tracker.isUnique("uq", List.of("b")));
    }

    @Test
    void constraintsAreTrackedIndependently() {
        UniquenessTracker tracker = new UniquenessTracker();
        tracker.register("uq_one", List.of("a"));
        assertTrue(tracker.isUnique("uq_two", List.of("a")));
    }

    @Test
    void compositeCombinationsArePositional() {
        UniquenessTracker tracker = new UniquenessTracker();
        tracker.register("uq", List.of("A", 1));
        assertFalse(tracker.isUnique("uq", List.of("A", 1)));
        assertTrue(tracker.isUnique("uq", List.of(1, "A")), "order matters");
        assertTrue(tracker.isUnique("uq", List.of("A", 2)));
    }

    @Test
    void nullMembersAreAllowed() {
        // a nullable member of a composite UNIQUE contributes null — List.copyOf
        // would NPE here; the tracker must accept and compare such combinations
        UniquenessTracker tracker = new UniquenessTracker();
        tracker.register("uq", Arrays.asList("A", null));
        assertFalse(tracker.isUnique("uq", Arrays.asList("A", null)));
        assertTrue(tracker.isUnique("uq", Arrays.asList("B", null)));
    }

    @Test
    void registeredCombinationIsDefensivelyCopied() {
        UniquenessTracker tracker = new UniquenessTracker();
        List<Object> values = new ArrayList<>(List.of("a"));
        tracker.register("uq", values);
        values.set(0, "b");
        assertFalse(tracker.isUnique("uq", List.of("a")), "mutation of the caller list must not affect the tracker");
        assertTrue(tracker.isUnique("uq", List.of("b")));
    }

    @Test
    void attemptLimitIsTwenty() {
        org.junit.jupiter.api.Assertions.assertEquals(20, UniquenessTracker.MAX_ATTEMPTS);
    }

    @Test
    void nullArgumentsAreRejected() {
        UniquenessTracker tracker = new UniquenessTracker();
        org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class,
                () -> tracker.isUnique(null, List.of("a")));
        org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class,
                () -> tracker.isUnique("uq", null));
        org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class,
                () -> tracker.register(null, List.of("a")));
        org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class,
                () -> tracker.register("uq", null));
    }

    @Test
    void reRegisteringTheSameCombinationIsIdempotent() {
        UniquenessTracker tracker = new UniquenessTracker();
        tracker.register("uq", List.of("a"));
        tracker.register("uq", List.of("a"));
        assertFalse(tracker.isUnique("uq", List.of("a")));
        assertTrue(tracker.isUnique("uq", List.of("b")));
    }
}
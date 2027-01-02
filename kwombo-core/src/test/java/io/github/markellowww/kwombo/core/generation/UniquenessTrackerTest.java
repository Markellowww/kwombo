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

    // ------------------------------------------------------------------
    // review cycle 2 MAJOR-1: BigDecimal.equals is scale-sensitive, SQL UNIQUE is not
    // ------------------------------------------------------------------

    @Test
    void bigDecimalsOfDifferentScaleRepresentTheSameUniqueValue() {
        UniquenessTracker tracker = new UniquenessTracker();
        tracker.register("uq_amount", List.of(new java.math.BigDecimal("1.0")));
        assertFalse(tracker.isUnique("uq_amount", List.of(new java.math.BigDecimal("1.00"))),
                "1.0 and 1.00 are the SAME number — SQL UNIQUE on NUMERIC must collide");
        assertFalse(tracker.isUnique("uq_amount", List.of(new java.math.BigDecimal("1"))));
        assertTrue(tracker.isUnique("uq_amount", List.of(new java.math.BigDecimal("1.01"))));
    }

    @Test
    void scaleNormalizationAppliesToCompositeMembersAndBothDirections() {
        UniquenessTracker tracker = new UniquenessTracker();
        // registration with scale 2, lookup with scale 1 (range draw vs IN literal)
        tracker.register("uq_pair", List.of("A", new java.math.BigDecimal("2.00")));
        assertFalse(tracker.isUnique("uq_pair", List.of("A", new java.math.BigDecimal("2.0"))));
        assertTrue(tracker.isUnique("uq_pair", List.of("B", new java.math.BigDecimal("2.0"))));
        // trailing-zero integers normalize too (100 vs 1E+2 after stripping)
        tracker.register("uq_int", List.of(new java.math.BigDecimal("100")));
        assertFalse(tracker.isUnique("uq_int", List.of(new java.math.BigDecimal("1E+2"))));
    }
}
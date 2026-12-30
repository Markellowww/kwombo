package io.github.markellowww.kwombo.core.graph;

import io.github.markellowww.kwombo.core.spi.GenerationPolicy;
import io.github.markellowww.kwombo.core.spi.ParentRowStrategy;
import io.github.markellowww.kwombo.model.SchemaModel;
import io.github.markellowww.kwombo.model.TableMeta;
import io.github.markellowww.kwombo.model.TableRef;
import io.github.markellowww.kwombo.testkit.SchemaFixtures;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AC-9…AC-13 (plan §7 IT-3) on pure SchemaModel fixtures — no database.
 * Plus determinism (lesson №7), findCycles on all fixtures and the
 * wrapInDeferredTransaction opt-in for NOT NULL cycles.
 */
class DependencyGraphTest {

    private static final GenerationPolicy DEFAULTS = GenerationPolicy.defaults();

    // ------------------------------------------------------------------
    // AC-9: linear chain — parents before children, target last
    // ------------------------------------------------------------------

    @Test
    void ac9LinearChainParentsComeBeforeChildrenAndTargetIsLast() {
        SchemaModel schema = SchemaFixtures.linearChain();
        InsertOrderResult result = DependencyGraph.from(schema)
                .resolveInsertOrder(SchemaFixtures.ref("order_items"), DEFAULTS);

        // DFS post-order: order_items' FKs sorted by constraint name visit orders first
        // (fk_order_items_order_product), whose customer FK is followed before products.
        List<TableRef> expected = List.of(
                SchemaFixtures.ref("customers"),
                SchemaFixtures.ref("categories"),
                SchemaFixtures.ref("products"),
                SchemaFixtures.ref("orders"),
                SchemaFixtures.ref("order_items"));
        assertEquals(expected, result.order(), "exact deterministic parents-first order");
        assertTrue(result.deferred().isEmpty(), "no cycles, no self-refs — nothing deferred");
    }

    // ------------------------------------------------------------------
    // AC-10: self-reference — table once in order + one DeferredFk
    // ------------------------------------------------------------------

    @Test
    void ac10SelfReferenceAppearsOnceInOrderWithOneDeferredFk() {
        InsertOrderResult result = DependencyGraph.from(SchemaFixtures.selfReference())
                .resolveInsertOrder(SchemaFixtures.ref("employees"), DEFAULTS);

        assertEquals(List.of(SchemaFixtures.ref("employees")), result.order());
        assertEquals(1, result.deferred().size());
        DeferredFk deferred = result.deferred().get(0);
        assertEquals(SchemaFixtures.ref("employees"), deferred.table());
        assertEquals("fk_employees_manager", deferred.fk().constraintName());
        assertEquals(SchemaFixtures.ref("employees"), deferred.fk().targetTable());
    }

    // ------------------------------------------------------------------
    // AC-11: nullable cycle — broken via deferred, no exception
    // ------------------------------------------------------------------

    @Test
    void ac11NullableCycleIsBrokenViaDeferredWithoutException() {
        InsertOrderResult result = DependencyGraph.from(SchemaFixtures.nullableCycle())
                .resolveInsertOrder(SchemaFixtures.ref("cycle_a_nullable"), DEFAULTS);

        // Both edges nullable: the target's own edge is deferred, so the target is inserted
        // first and cycle_b's rows (needed by the deferred UPDATE) come after it.
        assertEquals(List.of(SchemaFixtures.ref("cycle_a_nullable"), SchemaFixtures.ref("cycle_b_nullable")),
                result.order());
        assertEquals(1, result.deferred().size());
        assertEquals("fk_cycle_a_nullable_b", result.deferred().get(0).fk().constraintName());
        assertEquals(SchemaFixtures.ref("cycle_a_nullable"), result.deferred().get(0).table());
    }

    /**
     * Regression for the "defer on the fly" trap: the DFS closes the cycle through the
     * NOT NULL edge, but the NULLABLE edge (already traversed) must be the deferred one,
     * otherwise the insert order would violate the NOT NULL FK.
     */
    @Test
    void mixedCycleDefersTheNullableEdgeEvenWhenCycleClosesThroughNotNullEdge() {
        InsertOrderResult result = DependencyGraph.from(SchemaFixtures.mixedCycle())
                .resolveInsertOrder(SchemaFixtures.ref("mixed_a"), DEFAULTS);

        // mixed_b.a_id is NOT NULL -> mixed_a must be inserted first.
        assertEquals(List.of(SchemaFixtures.ref("mixed_a"), SchemaFixtures.ref("mixed_b")), result.order());
        assertEquals(1, result.deferred().size());
        assertEquals("fk_mixed_a_b", result.deferred().get(0).fk().constraintName());
    }

    // ------------------------------------------------------------------
    // AC-12: NOT NULL cycle — UnresolvableCycleException with tables + constraints
    // ------------------------------------------------------------------

    @Test
    void ac12NotNullCycleThrowsWithTableAndConstraintNames() {
        DependencyGraph graph = DependencyGraph.from(SchemaFixtures.requiredCycle());
        UnresolvableCycleException e = assertThrows(UnresolvableCycleException.class,
                () -> graph.resolveInsertOrder(SchemaFixtures.ref("cycle_a_required"), DEFAULTS));

        String message = e.getMessage();
        assertTrue(message.contains("cycle_a_required"), message);
        assertTrue(message.contains("cycle_b_required"), message);
        assertTrue(message.contains("fk_cycle_a_required_b"), message);
        assertTrue(message.contains("fk_cycle_b_required_a"), message);
    }

    @Test
    void notNullCycleWithWrapInDeferredTransactionIsBrokenViaDeferred() {
        GenerationPolicy policy = new GenerationPolicy(false, false, true,
                ParentRowStrategy.ONE_SHARED, Map.of(), null);
        InsertOrderResult result = DependencyGraph.from(SchemaFixtures.requiredCycle())
                .resolveInsertOrder(SchemaFixtures.ref("cycle_a_required"), policy);

        // wrapInDeferredTransaction defers the first edge of the cycle (the target's own);
        // DB-level DEFERRABLE validation is the export layer's concern (IT-6).
        assertEquals(List.of(SchemaFixtures.ref("cycle_a_required"), SchemaFixtures.ref("cycle_b_required")),
                result.order());
        assertEquals(1, result.deferred().size());
        assertEquals("fk_cycle_a_required_b", result.deferred().get(0).fk().constraintName());
    }

    // ------------------------------------------------------------------
    // AC-13: skipNullableForeignKeys — nullable parent not pulled into order
    // ------------------------------------------------------------------

    @Test
    void ac13SkipNullableForeignKeysLeavesParentOutOfOrder() {
        GenerationPolicy policy = new GenerationPolicy(true, false, false,
                ParentRowStrategy.ONE_SHARED, Map.of(), null);
        InsertOrderResult result = DependencyGraph.from(SchemaFixtures.selfReference())
                .resolveInsertOrder(SchemaFixtures.ref("employees"), policy);
        assertEquals(List.of(SchemaFixtures.ref("employees")), result.order());

        // Nullable cycle: the skipped edge disappears entirely (no deferred needed).
        InsertOrderResult cycleResult = DependencyGraph.from(SchemaFixtures.nullableCycle())
                .resolveInsertOrder(SchemaFixtures.ref("cycle_a_nullable"), policy);
        assertEquals(List.of(SchemaFixtures.ref("cycle_a_nullable")), cycleResult.order());
        assertTrue(cycleResult.deferred().isEmpty(), "skipped nullable edge needs no deferred UPDATE");
    }

    @Test
    void skipNullableForeignKeysDoesNotSkipNotNullParents() {
        GenerationPolicy policy = new GenerationPolicy(true, false, false,
                ParentRowStrategy.ONE_SHARED, Map.of(), null);
        InsertOrderResult result = DependencyGraph.from(SchemaFixtures.linearChain())
                .resolveInsertOrder(SchemaFixtures.ref("order_items"), policy);
        assertEquals(5, result.order().size(), "all chain FKs are NOT NULL — nothing skipped");
    }

    // ------------------------------------------------------------------
    // Determinism (lesson №7): identical results across runs and map orders
    // ------------------------------------------------------------------

    @Test
    void resolveInsertOrderIsDeterministicAcrossRunsAndMapIterationOrders() {
        SchemaModel schema = SchemaFixtures.linearChain();
        InsertOrderResult first = DependencyGraph.from(schema)
                .resolveInsertOrder(SchemaFixtures.ref("order_items"), DEFAULTS);
        for (int i = 0; i < 5; i++) {
            assertEquals(first, DependencyGraph.from(schema)
                    .resolveInsertOrder(SchemaFixtures.ref("order_items"), DEFAULTS));
        }
        // Rebuild the same schema with a different Map iteration order (Map.copyOf is unordered).
        Map<TableRef, TableMeta> shuffled = new LinkedHashMap<>();
        List<TableRef> refs = new ArrayList<>(schema.tables().keySet());
        Collections.reverse(refs);
        for (TableRef ref : refs) {
            shuffled.put(ref, schema.get(ref));
        }
        assertEquals(first, DependencyGraph.from(new SchemaModel(shuffled))
                .resolveInsertOrder(SchemaFixtures.ref("order_items"), DEFAULTS));
    }

    @Test
    void findCyclesIsDeterministicAcrossRuns() {
        DependencyGraph graph = DependencyGraph.from(SchemaFixtures.nullableCycle());
        List<List<TableRef>> first = graph.findCycles();
        for (int i = 0; i < 5; i++) {
            assertEquals(first, graph.findCycles());
        }
    }

    // ------------------------------------------------------------------
    // findCycles on all fixtures
    // ------------------------------------------------------------------

    @Test
    void findCyclesOnAcyclicFixturesReturnsEmptyList() {
        assertTrue(DependencyGraph.from(SchemaFixtures.linearChain()).findCycles().isEmpty());
    }

    @Test
    void findCyclesDetectsSelfReferenceAsOneTableCycle() {
        assertEquals(List.of(List.of(SchemaFixtures.ref("employees"))),
                DependencyGraph.from(SchemaFixtures.selfReference()).findCycles());
    }

    @Test
    void findCyclesDetectsBothCycleVariantsAsCanonicalTwoTableCycles() {
        assertEquals(List.of(List.of(SchemaFixtures.ref("cycle_a_nullable"), SchemaFixtures.ref("cycle_b_nullable"))),
                DependencyGraph.from(SchemaFixtures.nullableCycle()).findCycles());
        assertEquals(List.of(List.of(SchemaFixtures.ref("cycle_a_required"), SchemaFixtures.ref("cycle_b_required"))),
                DependencyGraph.from(SchemaFixtures.requiredCycle()).findCycles());
        assertEquals(List.of(List.of(SchemaFixtures.ref("mixed_a"), SchemaFixtures.ref("mixed_b"))),
                DependencyGraph.from(SchemaFixtures.mixedCycle()).findCycles());
    }

    // ------------------------------------------------------------------
    // FK to a table outside the schema (IT-2 review risk №1)
    // ------------------------------------------------------------------

    @Test
    void nullableFkOutsideSchemaIsSkippedWithoutPullingMissingParent() {
        InsertOrderResult result = DependencyGraph.from(SchemaFixtures.nullableFkOutsideSchema())
                .resolveInsertOrder(SchemaFixtures.ref("orders"), DEFAULTS);
        assertEquals(List.of(SchemaFixtures.ref("orders")), result.order());
        assertTrue(result.deferred().isEmpty(), "nothing to update: the parent row will never exist");
    }

    @Test
    void notNullFkOutsideSchemaFailsFastWithClearMessage() {
        DependencyGraph graph = DependencyGraph.from(SchemaFixtures.requiredFkOutsideSchema());
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> graph.resolveInsertOrder(SchemaFixtures.ref("orders"), DEFAULTS));
        assertTrue(e.getMessage().contains("fk_orders_coupon"), e.getMessage());
        assertTrue(e.getMessage().contains("coupons"), e.getMessage());
    }

    // ------------------------------------------------------------------
    // Contract edges
    // ------------------------------------------------------------------

    @Test
    void unknownTargetTableIsRejected() {
        DependencyGraph graph = DependencyGraph.from(SchemaFixtures.linearChain());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> graph.resolveInsertOrder(SchemaFixtures.ref("missing"), DEFAULTS));
        assertTrue(e.getMessage().contains("missing"), e.getMessage());
    }

    @Test
    void insertOrderResultAndDeferredFkAreImmutable() {
        InsertOrderResult result = DependencyGraph.from(SchemaFixtures.selfReference())
                .resolveInsertOrder(SchemaFixtures.ref("employees"), DEFAULTS);
        assertThrows(UnsupportedOperationException.class, () -> result.order().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.deferred().clear());
        assertFalse(result.order().isEmpty());
    }
}
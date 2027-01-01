package io.github.markellowww.kwombo.core.graph;

import io.github.markellowww.kwombo.core.spi.GenerationPolicy;
import io.github.markellowww.kwombo.core.spi.ParentRowStrategy;
import io.github.markellowww.kwombo.model.ForeignKeyMeta;
import io.github.markellowww.kwombo.model.SchemaModel;
import io.github.markellowww.kwombo.model.TableMeta;
import io.github.markellowww.kwombo.model.TableRef;
import io.github.markellowww.kwombo.testkit.SchemaFixtures;
import org.junit.jupiter.api.Test;

import java.sql.JDBCType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Edge cases beyond AC-9…AC-13 (tester pass over IT-3): longer cycles, two independent
 * cycles, NOT NULL self-reference, diamond shared ancestor, shuffled FK order determinism,
 * composite-FK nullability inside a cycle, duplicate FKs, out-of-schema FK under skip,
 * null/empty contracts and concurrent resolution on a shared graph.
 *
 * <p>Assertions check observable behavior (topological validity, completeness, deferred
 * contract), not the internal DFS traversal order.
 */
class DependencyGraphEdgeCasesTest {

    private static final GenerationPolicy DEFAULTS = GenerationPolicy.defaults();
    private static final GenerationPolicy SKIP = new GenerationPolicy(true, false, false,
            ParentRowStrategy.ONE_SHARED, Map.of(), null);
    private static final GenerationPolicy WRAP = new GenerationPolicy(false, false, true,
            ParentRowStrategy.ONE_SHARED, Map.of(), null);

    // ------------------------------------------------------------------
    // Behavioral invariants shared by several tests
    // ------------------------------------------------------------------

    /**
     * For a default (non-skip) policy: order has no duplicates; every non-deferred FK
     * whose parent is inside the schema points to a parent inserted strictly earlier;
     * every deferred FK's owner AND its target are present in order (the deferred
     * UPDATE needs rows on both sides).
     */
    private static void assertTopologicalAndComplete(SchemaModel schema, InsertOrderResult result) {
        List<TableRef> order = result.order();
        assertEquals(order.size(), new HashSet<>(order).size(), "no table may appear twice in order");
        Set<ForeignKeyMeta> deferredFks = result.deferred().stream()
                .map(DeferredFk::fk).collect(Collectors.toSet());
        for (DeferredFk deferred : result.deferred()) {
            assertTrue(order.contains(deferred.table()),
                    "deferred FK owner must be in order: " + deferred.fk().constraintName());
            assertTrue(order.contains(deferred.fk().targetTable()),
                    "deferred FK target rows are needed by the UPDATE: " + deferred.fk().constraintName());
        }
        for (TableRef table : order) {
            for (ForeignKeyMeta fk : schema.get(table).outgoingFks()) {
                if (deferredFks.contains(fk)) {
                    continue;
                }
                TableRef parent = fk.targetTable();
                if (schema.get(parent) == null) {
                    continue; // nullable out-of-schema edge: legitimately dropped
                }
                int parentIndex = order.indexOf(parent);
                assertTrue(parentIndex >= 0,
                        "required parent " + parent + " of " + table + " must be in order");
                assertTrue(parentIndex < order.indexOf(table),
                        "parent " + parent + " must be inserted before " + table);
            }
        }
    }

    private static SchemaFixtures.TableBuilder plainTable(String name) {
        return SchemaFixtures.table(SchemaFixtures.ref(name)).column(SchemaFixtures.idColumn());
    }

    private static SchemaFixtures.TableBuilder withFkColumn(SchemaFixtures.TableBuilder table,
                                                            String column, boolean nullable,
                                                            String constraintName, TableRef target) {
        return table.column(SchemaFixtures.column(column, JDBCType.BIGINT, nullable))
                .fk(SchemaFixtures.fk(constraintName, table.ref(), column, target));
    }

    /** A -> B -> C -> A; only the closing edge C -> A is nullable. */
    private static SchemaModel threeTableCycle(boolean closingEdgeNullable) {
        TableRef a = SchemaFixtures.ref("t_a");
        TableRef b = SchemaFixtures.ref("t_b");
        TableRef c = SchemaFixtures.ref("t_c");
        return SchemaFixtures.assemble(
                withFkColumn(plainTable("t_a"), "b_id", false, "fk3_a_b", b),
                withFkColumn(plainTable("t_b"), "c_id", false, "fk3_b_c", c),
                withFkColumn(plainTable("t_c"), "a_id", closingEdgeNullable, "fk3_c_a", a));
    }

    // ------------------------------------------------------------------
    // Longer cycle A -> B -> C -> A
    // ------------------------------------------------------------------

    @Test
    void threeTableCycleDefersItsOnlyNullableEdge() {
        SchemaModel schema = threeTableCycle(true);
        InsertOrderResult result = DependencyGraph.from(schema)
                .resolveInsertOrder(SchemaFixtures.ref("t_a"), DEFAULTS);

        assertEquals(3, result.order().size(), "no cycle member may be lost");
        assertEquals(1, result.deferred().size());
        assertEquals("fk3_c_a", result.deferred().get(0).fk().constraintName());
        assertEquals(SchemaFixtures.ref("t_c"), result.deferred().get(0).table());
        assertTopologicalAndComplete(schema, result);
    }

    @Test
    void threeTableRequiredCycleThrowsNamingAllTablesAndConstraints() {
        DependencyGraph graph = DependencyGraph.from(threeTableCycle(false));
        UnresolvableCycleException e = assertThrows(UnresolvableCycleException.class,
                () -> graph.resolveInsertOrder(SchemaFixtures.ref("t_a"), DEFAULTS));
        String message = e.getMessage();
        for (String name : List.of("t_a", "t_b", "t_c", "fk3_a_b", "fk3_b_c", "fk3_c_a")) {
            assertTrue(message.contains(name), "message must mention " + name + ": " + message);
        }
    }

    @Test
    void findCyclesReturnsCanonicalThreeTableCycle() {
        assertEquals(List.of(List.of(SchemaFixtures.ref("t_a"), SchemaFixtures.ref("t_b"), SchemaFixtures.ref("t_c"))),
                DependencyGraph.from(threeTableCycle(true)).findCycles());
    }

    // ------------------------------------------------------------------
    // Two independent cycles
    // ------------------------------------------------------------------

    @Test
    void twoIndependentCyclesAreBothBrokenWithAllTablesExactlyOnce() {
        TableRef x = SchemaFixtures.ref("x_target");
        TableRef p = SchemaFixtures.ref("cyc_p");
        TableRef q = SchemaFixtures.ref("cyc_q");
        TableRef r = SchemaFixtures.ref("cyc_r");
        TableRef s = SchemaFixtures.ref("cyc_s");
        SchemaModel schema = SchemaFixtures.assemble(
                withFkColumn(withFkColumn(plainTable("x_target"), "p_id", false, "fk_x_p", p),
                        "r_id", false, "fk_x_r", r),
                withFkColumn(plainTable("cyc_p"), "q_id", true, "fk_p_q", q),
                withFkColumn(plainTable("cyc_q"), "p_id", true, "fk_q_p", p),
                withFkColumn(plainTable("cyc_r"), "s_id", true, "fk_r_s", s),
                withFkColumn(plainTable("cyc_s"), "r_id", true, "fk_s_r", r));

        InsertOrderResult result = DependencyGraph.from(schema).resolveInsertOrder(x, DEFAULTS);

        assertEquals(5, result.order().size(), "target + both cycles, each table exactly once");
        assertEquals(2, result.deferred().size(), "one breaking edge per cycle");
        Set<String> deferredNames = result.deferred().stream()
                .map(d -> d.fk().constraintName()).collect(Collectors.toSet());
        assertEquals(Set.of("fk_p_q", "fk_r_s"), deferredNames);
        assertTopologicalAndComplete(schema, result);
    }

    @Test
    void unrelatedRequiredCycleDoesNotAffectUnrelatedTarget() {
        // employees (self-ref) + a NOT NULL cycle elsewhere in the same schema:
        // resolving employees must neither throw nor pull the cycle tables into order.
        Map<TableRef, TableMeta> merged = new LinkedHashMap<>();
        merged.putAll(SchemaFixtures.selfReference().tables());
        merged.putAll(SchemaFixtures.requiredCycle().tables());
        SchemaModel schema = new SchemaModel(merged);

        InsertOrderResult result = DependencyGraph.from(schema)
                .resolveInsertOrder(SchemaFixtures.ref("employees"), DEFAULTS);
        assertEquals(List.of(SchemaFixtures.ref("employees")), result.order());
        assertEquals(1, result.deferred().size());

        assertEquals(2, DependencyGraph.from(schema).findCycles().size(),
                "findCycles still sees both cycles of the whole schema");
    }

    // ------------------------------------------------------------------
    // NOT NULL self-reference: roadmap says self-refs are ALWAYS deferred
    // ------------------------------------------------------------------

    @Test
    void notNullSelfReferenceIsDeferredInsteadOfRejected() {
        TableRef employees = SchemaFixtures.ref("employees");
        SchemaModel schema = SchemaFixtures.assemble(
                withFkColumn(plainTable("employees"), "manager_id", false, "fk_employees_manager", employees));

        InsertOrderResult result = DependencyGraph.from(schema).resolveInsertOrder(employees, DEFAULTS);
        assertEquals(List.of(employees), result.order());
        assertEquals(1, result.deferred().size());
        assertEquals("fk_employees_manager", result.deferred().get(0).fk().constraintName());
    }

    // ------------------------------------------------------------------
    // Diamond: shared ancestor of two parents must not be duplicated
    // ------------------------------------------------------------------

    @Test
    void diamondSharedAncestorIsInsertedExactlyOnceBeforeBothParents() {
        TableRef root = SchemaFixtures.ref("d_root");
        TableRef left = SchemaFixtures.ref("d_left");
        TableRef right = SchemaFixtures.ref("d_right");
        TableRef leaf = SchemaFixtures.ref("d_leaf");
        SchemaModel schema = SchemaFixtures.assemble(
                plainTable("d_root"),
                withFkColumn(plainTable("d_left"), "root_id", false, "fk_left_root", root),
                withFkColumn(plainTable("d_right"), "root_id", false, "fk_right_root", root),
                withFkColumn(withFkColumn(plainTable("d_leaf"), "left_id", false, "fk_leaf_left", left),
                        "right_id", false, "fk_leaf_right", right));

        InsertOrderResult result = DependencyGraph.from(schema).resolveInsertOrder(leaf, DEFAULTS);
        assertEquals(4, result.order().size());
        assertEquals(root, result.order().get(0), "shared ancestor inserted once, first");
        assertEquals(leaf, result.order().get(result.order().size() - 1), "acyclic: target last");
        assertTrue(result.deferred().isEmpty());
        assertTopologicalAndComplete(schema, result);
    }

    // ------------------------------------------------------------------
    // Determinism: FK list order inside tables must not matter (FK_ORDER)
    // ------------------------------------------------------------------

    @Test
    void reversedFkListsProduceIdenticalResults() {
        Map<SchemaModel, TableRef> cases = new LinkedHashMap<>();
        cases.put(SchemaFixtures.linearChain(), SchemaFixtures.ref("order_items"));
        cases.put(SchemaFixtures.mixedCycle(), SchemaFixtures.ref("mixed_a"));
        cases.forEach((original, target) -> {
            InsertOrderResult expected = DependencyGraph.from(original).resolveInsertOrder(target, DEFAULTS);
            assertEquals(expected, DependencyGraph.from(withReversedFkOrder(original))
                    .resolveInsertOrder(target, DEFAULTS),
                    "reversed outgoing FK lists must not change the result");
        });
    }

    private static SchemaModel withReversedFkOrder(SchemaModel schema) {
        Map<TableRef, TableMeta> rebuilt = new LinkedHashMap<>();
        for (TableMeta table : schema.tables().values()) {
            List<ForeignKeyMeta> reversed = new ArrayList<>(table.outgoingFks());
            Collections.reverse(reversed);
            rebuilt.put(table.ref(), new TableMeta(table.ref(), table.columns(),
                    table.primaryKeyColumns(), reversed, table.incomingFks(), table.uniqueConstraints()));
        }
        return new SchemaModel(rebuilt);
    }

    // ------------------------------------------------------------------
    // Composite FK inside a cycle: nullable only if ALL source columns are nullable
    // ------------------------------------------------------------------

    private static SchemaModel compositeCycle() {
        TableRef a = SchemaFixtures.ref("comp_a");
        TableRef b = SchemaFixtures.ref("comp_b");
        SchemaFixtures.TableBuilder aTable = plainTable("comp_a")
                .column(SchemaFixtures.column("b_opt_id", JDBCType.BIGINT, true))
                .column(SchemaFixtures.column("b_req_id", JDBCType.BIGINT, false))
                .fk(new ForeignKeyMeta("fk_comp_a_b", a, List.of("b_opt_id", "b_req_id"), b, List.of("id", "id2")));
        SchemaFixtures.TableBuilder bTable = plainTable("comp_b")
                .column(SchemaFixtures.column("id2", JDBCType.BIGINT, false));
        withFkColumn(bTable, "a_id", false, "fk_comp_b_a", a);
        return SchemaFixtures.assemble(aTable, bTable);
    }

    @Test
    void compositeFkWithAnyNotNullColumnMakesCycleUnresolvable() {
        DependencyGraph graph = DependencyGraph.from(compositeCycle());
        UnresolvableCycleException e = assertThrows(UnresolvableCycleException.class,
                () -> graph.resolveInsertOrder(SchemaFixtures.ref("comp_a"), DEFAULTS));
        assertTrue(e.getMessage().contains("fk_comp_a_b"), e.getMessage());
        assertTrue(e.getMessage().contains("fk_comp_b_a"), e.getMessage());
    }

    @Test
    void compositeFkCycleResolvesWithWrapInDeferredTransaction() {
        SchemaModel schema = compositeCycle();
        InsertOrderResult result = DependencyGraph.from(schema)
                .resolveInsertOrder(SchemaFixtures.ref("comp_a"), WRAP);
        assertEquals(2, result.order().size());
        assertEquals(1, result.deferred().size());
        assertTopologicalAndComplete(schema, result);
    }

    // ------------------------------------------------------------------
    // Duplicate FK entries (same constraint listed twice by a sloppy introspection)
    // ------------------------------------------------------------------

    @Test
    void duplicateSelfReferenceFkYieldsSingleDeferredEntry() {
        TableRef employees = SchemaFixtures.ref("employees");
        ForeignKeyMeta managerFk = SchemaFixtures.fk("fk_employees_manager", employees, "manager_id", employees);
        SchemaModel schema = SchemaFixtures.assemble(plainTable("employees")
                .column(SchemaFixtures.column("manager_id", JDBCType.BIGINT, true))
                .fk(managerFk).fk(managerFk));

        InsertOrderResult result = DependencyGraph.from(schema).resolveInsertOrder(employees, DEFAULTS);
        assertEquals(List.of(employees), result.order());
        assertEquals(1, result.deferred().size(), "duplicate FK must not double the deferred UPDATE");
    }

    // ------------------------------------------------------------------
    // Out-of-schema NOT NULL FK: skip flag must not mask the failure
    // ------------------------------------------------------------------

    @Test
    void skipFlagDoesNotMaskRequiredOutOfSchemaFk() {
        DependencyGraph graph = DependencyGraph.from(SchemaFixtures.requiredFkOutsideSchema());
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> graph.resolveInsertOrder(SchemaFixtures.ref("orders"), SKIP));
        assertTrue(e.getMessage().contains("fk_orders_coupon"), e.getMessage());
    }

    // ------------------------------------------------------------------
    // Mixed cycle with an extra required parent on the far side:
    // no table lost, no table doubled (developer decision №2/№4)
    // ------------------------------------------------------------------

    @Test
    void mixedCycleWithExtraRequiredParentKeepsAllTablesExactlyOnce() {
        TableRef a = SchemaFixtures.ref("mixed_a");
        TableRef b = SchemaFixtures.ref("mixed_b");
        TableRef base = SchemaFixtures.ref("mixed_base");
        SchemaFixtures.TableBuilder bTable = plainTable("mixed_b");
        withFkColumn(bTable, "a_id", false, "fk_mixed_b_a", a);
        withFkColumn(bTable, "base_id", false, "fk_mixed_b_base", base);
        SchemaModel schema = SchemaFixtures.assemble(
                withFkColumn(plainTable("mixed_a"), "b_id", true, "fk_mixed_a_b", b),
                bTable,
                plainTable("mixed_base"));

        InsertOrderResult result = DependencyGraph.from(schema).resolveInsertOrder(a, DEFAULTS);

        assertEquals(3, result.order().size(), "a, b and the far-side parent base — none lost");
        assertEquals(1, result.deferred().size());
        assertEquals("fk_mixed_a_b", result.deferred().get(0).fk().constraintName());
        assertTrue(result.order().indexOf(base) < result.order().indexOf(b),
                "NOT NULL parent base must precede mixed_b");
        assertTopologicalAndComplete(schema, result);
    }

    // ------------------------------------------------------------------
    // Parallel FKs: a nullable parallel edge does NOT dissolve a required cycle
    // (the NOT NULL parallel edge keeps the cycle alive)
    // ------------------------------------------------------------------

    @Test
    void parallelNullableFkDoesNotDissolveRequiredCycle() {
        SchemaModel schema = parallelPairCycle(true, false, false);
        // Deferring only the nullable parallel edge leaves the NOT NULL a->b edge in place;
        // with wrap off the surviving NOT NULL cycle is unresolvable — an exception, not a hang
        // (regression for review BLOCKER-1: re-selecting an already removed min-FK_ORDER edge).
        DependencyGraph graph = DependencyGraph.from(schema);
        UnresolvableCycleException e = assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> assertThrows(UnresolvableCycleException.class,
                        () -> graph.resolveInsertOrder(SchemaFixtures.ref("par_a"), DEFAULTS)));
        assertFalse(e.getMessage().contains("fk_par_a_b_opt"),
                "already deferred FK must not be listed in the exception: " + e.getMessage());
        assertTrue(e.getMessage().contains("fk_par_a_b_req"), e.getMessage());
        assertTrue(e.getMessage().contains("fk_par_b_a"), e.getMessage());
    }

    // ------------------------------------------------------------------
    // Review BLOCKER-1 regressions: parallel FKs must not stall cycle breaking.
    // All run under assertTimeoutPreemptively — a hang would otherwise hang CI.
    // ------------------------------------------------------------------

    /**
     * Cycle par_a <-> par_b where par_a has TWO parallel FKs to par_b:
     * {@code fk_par_a_b_opt} (nullable, sorts FIRST by constraint name) and
     * {@code fk_par_a_b_req} (NOT NULL unless {@code secondNullable}); the back
     * edge {@code fk_par_b_a} is NOT NULL.
     */
    private static SchemaModel parallelPairCycle(boolean firstNullable, boolean secondNullable,
                                                 boolean backEdgeNullable) {
        TableRef a = SchemaFixtures.ref("par_a");
        TableRef b = SchemaFixtures.ref("par_b");
        SchemaFixtures.TableBuilder aTable = plainTable("par_a");
        withFkColumn(aTable, "b_opt_id", firstNullable, "fk_par_a_b_opt", b);
        withFkColumn(aTable, "b_req_id", secondNullable, "fk_par_a_b_req", b);
        return SchemaFixtures.assemble(aTable,
                withFkColumn(plainTable("par_b"), "a_id", backEdgeNullable, "fk_par_b_a", a));
    }

    @Test
    void twoNullableParallelFksInCycleAreBrokenViaDeferredWithoutHang() {
        SchemaModel schema = parallelPairCycle(true, true, false);
        InsertOrderResult result = assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> DependencyGraph.from(schema).resolveInsertOrder(SchemaFixtures.ref("par_a"), DEFAULTS));

        assertEquals(2, result.order().size(), "both cycle members present exactly once");
        // Deferring the min-FK_ORDER nullable edge leaves the cycle alive through the
        // second parallel edge — it must be deferred too (fresh live candidate, no hang).
        Set<String> deferredNames = result.deferred().stream()
                .map(d -> d.fk().constraintName()).collect(Collectors.toSet());
        assertEquals(Set.of("fk_par_a_b_opt", "fk_par_a_b_req"), deferredNames);
        assertTopologicalAndComplete(schema, result);
    }

    @Test
    void wrapWithParallelFksDefersRemainingRequiredEdgeWithoutHang() {
        SchemaModel schema = parallelPairCycle(true, false, false);
        InsertOrderResult result = assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> DependencyGraph.from(schema).resolveInsertOrder(SchemaFixtures.ref("par_a"), WRAP));

        assertEquals(2, result.order().size());
        Set<String> deferredNames = result.deferred().stream()
                .map(d -> d.fk().constraintName()).collect(Collectors.toSet());
        // Nullable min edge first, then the live NOT NULL parallel edge via wrap;
        // with both a->b edges deferred the back edge b->a stays live (no cycle left).
        assertEquals(Set.of("fk_par_a_b_opt", "fk_par_a_b_req"), deferredNames);
        assertTopologicalAndComplete(schema, result);
    }

    @Test
    void wrapWithAllNotNullParallelFksDefersEveryForwardEdgeWithoutHang() {
        SchemaModel schema = parallelPairCycle(false, false, false);
        InsertOrderResult result = assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> DependencyGraph.from(schema).resolveInsertOrder(SchemaFixtures.ref("par_a"), WRAP));

        assertEquals(2, result.order().size());
        Set<String> deferredNames = result.deferred().stream()
                .map(d -> d.fk().constraintName()).collect(Collectors.toSet());
        assertEquals(Set.of("fk_par_a_b_opt", "fk_par_a_b_req"), deferredNames,
                "both parallel forward edges must be deferred; the back edge keeps the order valid");
        assertTopologicalAndComplete(schema, result);
    }

    /**
     * NOT NULL edge sorts FIRST by FK_ORDER, nullable parallel sibling sorts second.
     * Without wrap the cycle is unresolvable no matter which edge is deferred: the
     * NOT NULL parallel edge of the same hop keeps the cycle alive even if the nullable
     * sibling were deferred. An exception (not a hang, not a bogus success) is the only
     * correct outcome — mirrors {@code parallelNullableFkDoesNotDissolveRequiredCycle}
     * with the opposite naming order.
     */
    @Test
    void notNullMinParallelWithNullableSiblingStillThrowsWithoutWrap() {
        TableRef a = SchemaFixtures.ref("par_a");
        TableRef b = SchemaFixtures.ref("par_b");
        SchemaFixtures.TableBuilder aTable = plainTable("par_a");
        withFkColumn(aTable, "b_req_id", false, "fk_par_a_b_1req", b);
        withFkColumn(aTable, "b_opt_id", true, "fk_par_a_b_2opt", b);
        SchemaModel schema = SchemaFixtures.assemble(aTable,
                withFkColumn(plainTable("par_b"), "a_id", false, "fk_par_b_a", a));

        DependencyGraph graph = DependencyGraph.from(schema);
        UnresolvableCycleException e = assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> assertThrows(UnresolvableCycleException.class,
                        () -> graph.resolveInsertOrder(a, DEFAULTS)));
        assertTrue(e.getMessage().contains("fk_par_a_b_1req"), e.getMessage());
        assertTrue(e.getMessage().contains("fk_par_b_a"), e.getMessage());
    }

    /**
     * Three-table NOT NULL cycle where one hop has TWO parallel required edges:
     * under wrap the phase-2 loop must defer both edges of that hop in successive
     * iterations (fresh live candidate each time) and keep all three tables in order.
     */
    @Test
    void threeTableCycleWithParallelRequiredHopResolvesUnderWrap() {
        TableRef a = SchemaFixtures.ref("t_a");
        TableRef b = SchemaFixtures.ref("t_b");
        TableRef c = SchemaFixtures.ref("t_c");
        SchemaFixtures.TableBuilder aTable = plainTable("t_a");
        withFkColumn(aTable, "b1_id", false, "fk3_a_b1", b);
        withFkColumn(aTable, "b2_id", false, "fk3_a_b2", b);
        SchemaModel schema = SchemaFixtures.assemble(aTable,
                withFkColumn(plainTable("t_b"), "c_id", false, "fk3_b_c", c),
                withFkColumn(plainTable("t_c"), "a_id", false, "fk3_c_a", a));

        InsertOrderResult result = assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> DependencyGraph.from(schema).resolveInsertOrder(a, WRAP));

        assertEquals(3, result.order().size(), "no cycle member may be lost");
        Set<String> deferredNames = result.deferred().stream()
                .map(d -> d.fk().constraintName()).collect(Collectors.toSet());
        assertEquals(Set.of("fk3_a_b1", "fk3_a_b2"), deferredNames,
                "both parallel edges of the broken hop must be deferred");
        assertTopologicalAndComplete(schema, result);
    }

    // ------------------------------------------------------------------
    // Null / empty contracts
    // ------------------------------------------------------------------

    @Test
    void nullArgumentsAreRejected() {
        assertThrows(NullPointerException.class, () -> DependencyGraph.from(null));
        DependencyGraph graph = DependencyGraph.from(SchemaFixtures.selfReference());
        assertThrows(NullPointerException.class, () -> graph.resolveInsertOrder(null, DEFAULTS));
        assertThrows(NullPointerException.class,
                () -> graph.resolveInsertOrder(SchemaFixtures.ref("employees"), null));
    }

    @Test
    void emptySchemaRejectsAnyTarget() {
        DependencyGraph graph = DependencyGraph.from(new SchemaModel(Map.of()));
        assertTrue(graph.findCycles().isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> graph.resolveInsertOrder(SchemaFixtures.ref("anything"), DEFAULTS));
    }

    // ------------------------------------------------------------------
    // Concurrent resolution on one shared graph (immutability contract)
    // ------------------------------------------------------------------

    @Test
    void concurrentResolutionOnSharedGraphIsConsistent() throws Exception {
        SchemaModel schema = SchemaFixtures.linearChain();
        DependencyGraph graph = DependencyGraph.from(schema);
        TableRef target = SchemaFixtures.ref("order_items");
        InsertOrderResult expected = graph.resolveInsertOrder(target, DEFAULTS);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<InsertOrderResult>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                tasks.add(() -> graph.resolveInsertOrder(target, DEFAULTS));
            }
            for (Future<InsertOrderResult> future : pool.invokeAll(tasks)) {
                assertEquals(expected, future.get(), "concurrent runs must match the sequential result");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * The BLOCKER-1 multi-iteration cycle-breaking path (parallel FKs, deferred/removed
     * sets mutated per resolve call) must also be safe under concurrent resolve on one
     * shared graph: the cyclic case was previously only exercised single-threaded.
     */
    @Test
    void concurrentResolutionOfParallelFkCycleIsConsistent() throws Exception {
        SchemaModel schema = parallelPairCycle(true, true, false);
        DependencyGraph graph = DependencyGraph.from(schema);
        TableRef target = SchemaFixtures.ref("par_a");
        InsertOrderResult expected = assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> graph.resolveInsertOrder(target, DEFAULTS));

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<InsertOrderResult>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                tasks.add(() -> graph.resolveInsertOrder(target, DEFAULTS));
            }
            for (Future<InsertOrderResult> future : pool.invokeAll(tasks, 20, TimeUnit.SECONDS)) {
                assertFalse(future.isCancelled(), "concurrent resolve must not hang on the cyclic path");
                assertEquals(expected, future.get(), "concurrent cyclic runs must match the sequential result");
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
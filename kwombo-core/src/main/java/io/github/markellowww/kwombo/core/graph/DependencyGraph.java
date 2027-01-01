package io.github.markellowww.kwombo.core.graph;

import io.github.markellowww.kwombo.core.spi.GenerationPolicy;
import io.github.markellowww.kwombo.model.ForeignKeyMeta;
import io.github.markellowww.kwombo.model.SchemaModel;
import io.github.markellowww.kwombo.model.TableMeta;
import io.github.markellowww.kwombo.model.TableRef;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * FK dependency graph of a {@link SchemaModel} (plan §3.3, §7 IT-3).
 *
 * <p>{@link #findCycles()} runs a white/gray/black DFS over the whole schema
 * (self-references included). {@link #resolveInsertOrder(TableRef, GenerationPolicy)}
 * walks only the transitive parents of the target and produces a parents-first
 * insert order plus {@link DeferredFk}s (self-refs, cycle-breaking edges).
 *
 * <p>Resolution strategy: self-references always become deferred; a cycle is broken
 * by deferring its first nullable edge (deterministic order); a cycle with no nullable
 * edge is unresolvable unless {@code wrapInDeferredTransaction} is set — then its first
 * edge is deferred (DB-level DEFERRABLE validation happens at export time, IT-6).
 * After all breaking edges are removed the remaining graph is acyclic and a
 * post-order DFS yields the insert order. Deferring on the fly during a single DFS
 * would be wrong: the nullable edge of a cycle may already be traversed when the
 * cycle closes, so breaking is a separate phase.
 *
 * <p>Determinism (lesson №7): {@code SchemaModel.tables} is a {@code Map.copyOf} with
 * unspecified iteration order — every traversal here sorts tables by
 * {@link #TABLE_ORDER} and FKs by {@link #FK_ORDER}, so repeated runs are identical.
 *
 * <p>FK to a table outside the schema ({@code SchemaModel.get → null}): a NOT NULL FK
 * fails fast with {@link IllegalStateException} (required parent data cannot be
 * generated); a nullable FK is skipped without pulling the parent into the order
 * (regardless of {@code skipNullableForeignKeys} — there is nothing to generate).
 */
public final class DependencyGraph {

    /** Stable table ordering: schema, then name. */
    public static final Comparator<TableRef> TABLE_ORDER =
            Comparator.comparing(TableRef::schema).thenComparing(TableRef::name);

    /** Stable FK ordering: constraint name, then source/target tables (names may repeat across schemas). */
    public static final Comparator<ForeignKeyMeta> FK_ORDER =
            Comparator.comparing(ForeignKeyMeta::constraintName)
                    .thenComparing(ForeignKeyMeta::sourceTable, TABLE_ORDER)
                    .thenComparing(ForeignKeyMeta::targetTable, TABLE_ORDER);

    private final SchemaModel schema;
    private final Map<TableRef, List<ForeignKeyMeta>> outgoingFks;

    private DependencyGraph(SchemaModel schema) {
        this.schema = schema;
        Map<TableRef, List<ForeignKeyMeta>> sorted = new TreeMap<>(TABLE_ORDER);
        for (TableMeta table : schema.tables().values()) {
            List<ForeignKeyMeta> fks = new ArrayList<>(table.outgoingFks());
            fks.sort(FK_ORDER);
            sorted.put(table.ref(), List.copyOf(fks));
        }
        this.outgoingFks = Map.copyOf(sorted);
    }

    public static DependencyGraph from(SchemaModel schema) {
        Objects.requireNonNull(schema, "schema");
        return new DependencyGraph(schema);
    }

    /** The schema this graph was built from. */
    public SchemaModel schema() {
        return schema;
    }

    /**
     * Dependency cycles found by DFS back-edges, including self-references (a one-table
     * cycle); not necessarily all elementary cycles of the graph — some may be missed
     * depending on the traversal forest. Each cycle is a table path in traversal order;
     * the closing edge back to the first table is implied. Cycles are canonicalized
     * (smallest table first) and deduplicated; the returned list is sorted for determinism.
     */
    public List<List<TableRef>> findCycles() {
        Set<TableRef> white = new TreeSet<>(TABLE_ORDER);
        white.addAll(outgoingFks.keySet());
        Set<TableRef> gray = new LinkedHashSet<>();
        Set<TableRef> black = new TreeSet<>(TABLE_ORDER);
        Deque<TableRef> path = new ArrayDeque<>();
        Set<List<TableRef>> cycles = new TreeSet<>(DependencyGraph::comparePaths);
        for (TableRef root : new ArrayList<>(white)) {
            if (white.contains(root)) {
                visitForCycles(root, white, gray, black, path, cycles);
            }
        }
        return List.copyOf(cycles);
    }

    private void visitForCycles(TableRef table, Set<TableRef> white, Set<TableRef> gray,
                                Set<TableRef> black, Deque<TableRef> path, Set<List<TableRef>> cycles) {
        white.remove(table);
        gray.add(table);
        path.addLast(table);
        for (ForeignKeyMeta fk : outgoingFks.get(table)) {
            TableRef target = fk.targetTable();
            if (!outgoingFks.containsKey(target)) {
                continue; // outside the schema: no edge in this graph
            }
            if (gray.contains(target)) {
                cycles.add(canonicalize(extractCycle(path, target)));
            } else if (white.contains(target)) {
                visitForCycles(target, white, gray, black, path, cycles);
            }
        }
        path.removeLast();
        gray.remove(table);
        black.add(table);
    }

    /** Cycle path from the first occurrence of {@code cycleStart} on the DFS stack to the top. */
    private static List<TableRef> extractCycle(Deque<TableRef> path, TableRef cycleStart) {
        List<TableRef> cycle = new ArrayList<>();
        boolean started = false;
        for (TableRef table : path) {
            if (table.equals(cycleStart)) {
                started = true;
            }
            if (started) {
                cycle.add(table);
            }
        }
        return cycle;
    }

    /** Rotates the cycle so its smallest table comes first (same cycle → same representation). */
    private static List<TableRef> canonicalize(List<TableRef> cycle) {
        int min = 0;
        for (int i = 1; i < cycle.size(); i++) {
            if (TABLE_ORDER.compare(cycle.get(i), cycle.get(min)) < 0) {
                min = i;
            }
        }
        List<TableRef> rotated = new ArrayList<>(cycle.size());
        for (int i = 0; i < cycle.size(); i++) {
            rotated.add(cycle.get((min + i) % cycle.size()));
        }
        return List.copyOf(rotated);
    }

    private static int comparePaths(List<TableRef> a, List<TableRef> b) {
        int len = Math.min(a.size(), b.size());
        for (int i = 0; i < len; i++) {
            int cmp = TABLE_ORDER.compare(a.get(i), b.get(i));
            if (cmp != 0) {
                return cmp;
            }
        }
        return Integer.compare(a.size(), b.size());
    }

    /**
     * Parents-first insert order for the target table plus deferred FKs. Without cycles
     * the target is always last. When a cycle is broken, the table on the receiving end
     * of the deferred edge may have to be inserted BEFORE the target (its NOT NULL FK
     * still points back) — the order stays topologically valid for the remaining edges.
     *
     * @throws IllegalArgumentException if the target is not present in the schema
     * @throws IllegalStateException    if a NOT NULL FK points to a table outside the schema
     * @throws UnresolvableCycleException if a NOT NULL cycle exists and
     *         {@code wrapInDeferredTransaction} is off (message lists tables and constraints)
     */
    public InsertOrderResult resolveInsertOrder(TableRef target, GenerationPolicy policy) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(policy, "policy");
        if (schema.get(target) == null) {
            throw new IllegalArgumentException("Target table " + qualified(target) + " is not present in the schema");
        }

        Set<ForeignKeyMeta> deferred = new TreeSet<>(FK_ORDER);
        Set<ForeignKeyMeta> removed = new TreeSet<>(FK_ORDER);

        // Phase 1: self-references are always deferred; nullable FKs with the skip flag,
        // and nullable FKs to tables outside the schema, drop the parent edge entirely.
        for (TableRef table : reachableTables(target)) {
            for (ForeignKeyMeta fk : outgoingFks.get(table)) {
                if (fk.targetTable().equals(table)) {
                    deferred.add(fk);
                    removed.add(fk);
                } else if (fk.isNullable(schema.get(table))
                        && (policy.skipNullableForeignKeys() || schema.get(fk.targetTable()) == null)) {
                    removed.add(fk);
                }
            }
        }

        // Phase 2: break remaining cycles by deferring one edge per cycle. Roots include
        // the targets of already deferred cycle edges: they are no longer reachable from
        // the target but may still close further cycles.
        List<TableRef> cycleMembers = new ArrayList<>();
        Set<TableRef> roots = new TreeSet<>(TABLE_ORDER);
        roots.add(target);
        while (true) {
            List<TableRef> cycle = null;
            for (TableRef root : roots) {
                cycle = findCycleAmong(root, removed);
                if (cycle != null) {
                    break;
                }
            }
            if (cycle == null) {
                break;
            }
            ForeignKeyMeta toDefer = chooseBreakingEdge(cycle, policy, removed);
            deferred.add(toDefer);
            // Progress guarantee: cycleEdges only returns live edges, so every iteration
            // removes a new one (at most |E| iterations). Fail fast instead of hanging
            // if this invariant is ever violated.
            if (!removed.add(toDefer)) {
                throw new IllegalStateException("Cycle breaking made no progress: FK '"
                        + toDefer.constraintName() + "' on " + qualified(toDefer.sourceTable())
                        + " was already removed");
            }
            cycleMembers.addAll(cycle);
            roots.add(toDefer.targetTable());
        }

        // Phase 3: post-order DFS over the now-acyclic graph — parents before children.
        // Tables left unreachable by a broken cycle are still needed: the deferred UPDATE
        // must reference their rows, so they are seeded as extra roots (sorted order).
        List<TableRef> order = new ArrayList<>();
        Set<TableRef> visited = new TreeSet<>(TABLE_ORDER);
        visitInPostOrder(target, removed, visited, order);
        Set<TableRef> sortedMembers = new TreeSet<>(TABLE_ORDER);
        sortedMembers.addAll(cycleMembers);
        for (TableRef member : sortedMembers) {
            visitInPostOrder(member, removed, visited, order);
        }

        List<DeferredFk> deferredFks = new ArrayList<>();
        for (ForeignKeyMeta fk : deferred) { // TreeSet iterates in FK_ORDER
            deferredFks.add(new DeferredFk(fk.sourceTable(), fk));
        }
        return new InsertOrderResult(order, deferredFks);
    }

    /** Tables reachable from the target by following FK edges (target included), sorted. */
    private List<TableRef> reachableTables(TableRef target) {
        Set<TableRef> reachable = reachableSet(target, Set.of());
        return new ArrayList<>(reachable);
    }

    /** Reachable tables ignoring the given (removed) edges; TreeSet keeps iteration deterministic. */
    private Set<TableRef> reachableSet(TableRef target, Set<ForeignKeyMeta> removed) {
        Set<TableRef> reachable = new TreeSet<>(TABLE_ORDER);
        Deque<TableRef> stack = new ArrayDeque<>();
        stack.push(target);
        while (!stack.isEmpty()) {
            TableRef table = stack.pop();
            if (!reachable.add(table)) {
                continue;
            }
            for (ForeignKeyMeta fk : outgoingFks.get(table)) {
                if (!removed.contains(fk) && outgoingFks.containsKey(fk.targetTable())) {
                    stack.push(fk.targetTable());
                }
            }
        }
        return reachable;
    }

    /** One cycle among the target's reachable tables ignoring removed edges, or {@code null}. */
    private List<TableRef> findCycleAmong(TableRef target, Set<ForeignKeyMeta> removed) {
        // White = ALL schema tables, not only currently reachable ones: after an edge is
        // removed its endpoint may become unreachable, yet a path back can still close a cycle.
        Set<TableRef> white = new TreeSet<>(TABLE_ORDER);
        white.addAll(outgoingFks.keySet());
        Set<TableRef> gray = new LinkedHashSet<>();
        Deque<TableRef> path = new ArrayDeque<>();
        return searchCycle(target, white, gray, path, removed);
    }

    private List<TableRef> searchCycle(TableRef table, Set<TableRef> white, Set<TableRef> gray,
                                       Deque<TableRef> path, Set<ForeignKeyMeta> removed) {
        white.remove(table);
        gray.add(table);
        path.addLast(table);
        for (ForeignKeyMeta fk : outgoingFks.get(table)) {
            if (removed.contains(fk)) {
                continue;
            }
            TableRef next = fk.targetTable();
            if (!white.contains(next) && !gray.contains(next)) {
                continue; // outside the schema or already black
            }
            if (gray.contains(next)) {
                return extractCycle(path, next);
            }
            List<TableRef> cycle = searchCycle(next, white, gray, path, removed);
            if (cycle != null) {
                return cycle;
            }
        }
        path.removeLast();
        gray.remove(table);
        return null;
    }

    /**
     * Picks the edge to defer: the first nullable LIVE edge of the cycle in deterministic
     * (path) order; with no nullable edge — the first live edge, but only when the policy
     * opts into a deferred transaction. Otherwise the cycle is unresolvable. Already
     * removed edges are not candidates: returning one would make no progress in phase 2.
     */
    private ForeignKeyMeta chooseBreakingEdge(List<TableRef> cycle, GenerationPolicy policy,
                                              Set<ForeignKeyMeta> removed) {
        List<ForeignKeyMeta> edges = cycleEdges(cycle, removed);
        ForeignKeyMeta firstNullable = null;
        for (ForeignKeyMeta fk : edges) {
            if (fk.isNullable(schema.get(fk.sourceTable()))) {
                firstNullable = fk;
                break;
            }
        }
        if (firstNullable != null) {
            return firstNullable;
        }
        if (policy.wrapInDeferredTransaction()) {
            return edges.get(0); // deferrable check is a DB-level concern of the export layer (IT-6)
        }
        throw new UnresolvableCycleException("Unresolvable NOT NULL foreign key cycle: tables "
                + cycle.stream().map(DependencyGraph::qualified).toList()
                + ", constraints " + edges.stream().map(ForeignKeyMeta::constraintName).toList()
                + ". Make at least one FK column nullable or enable wrapInDeferredTransaction.");
    }

    /**
     * Live edges of the cycle path in traversal order, including the closing edge
     * (smallest per FK_ORDER among the non-removed parallel edges of each hop).
     * With parallel FKs between the same pair of tables the removed filter guarantees
     * each call returns a fresh candidate; a hop with no live edge is a bug (the cycle
     * was found ignoring removed edges).
     */
    private List<ForeignKeyMeta> cycleEdges(List<TableRef> cycle, Set<ForeignKeyMeta> removed) {
        List<ForeignKeyMeta> edges = new ArrayList<>();
        for (int i = 0; i < cycle.size(); i++) {
            TableRef from = cycle.get(i);
            TableRef to = cycle.get((i + 1) % cycle.size());
            edges.add(outgoingFks.get(from).stream()
                    .filter(fk -> fk.targetTable().equals(to) && !removed.contains(fk))
                    .min(FK_ORDER)
                    .orElseThrow(() -> new IllegalStateException(
                            "No live FK edge from " + qualified(from) + " to " + qualified(to) + " in cycle")));
        }
        return edges;
    }

    private void visitInPostOrder(TableRef table, Set<ForeignKeyMeta> removed,
                                  Set<TableRef> visited, List<TableRef> order) {
        if (!visited.add(table)) {
            return;
        }
        for (ForeignKeyMeta fk : outgoingFks.get(table)) {
            if (removed.contains(fk)) {
                continue;
            }
            TableRef parent = fk.targetTable();
            if (schema.get(parent) == null) {
                // Reachable only for nullable FKs (phase 1 removed nullable out-of-schema edges);
                // a NOT NULL FK to a missing table cannot be satisfied — fail fast.
                throw new IllegalStateException("Foreign key '" + fk.constraintName() + "' on "
                        + qualified(table) + " references " + qualified(parent)
                        + " which is not present in the schema; required parent data cannot be generated");
            }
            visitInPostOrder(parent, removed, visited, order);
        }
        order.add(table);
    }

    private static String qualified(TableRef table) {
        return table.schema() + "." + table.name();
    }
}
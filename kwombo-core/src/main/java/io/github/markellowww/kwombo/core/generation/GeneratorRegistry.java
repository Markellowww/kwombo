package io.github.markellowww.kwombo.core.generation;

import io.github.markellowww.kwombo.core.spi.GenerationContext;
import io.github.markellowww.kwombo.core.spi.GenerationPolicy;
import io.github.markellowww.kwombo.core.spi.ValueGenerator;
import io.github.markellowww.kwombo.model.CheckConstraint;
import io.github.markellowww.kwombo.model.ColumnMeta;
import io.github.markellowww.kwombo.model.TableMeta;
import io.github.markellowww.kwombo.model.UniqueConstraintMeta;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.sql.JDBCType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Resolves the generator for a column with the priority chain of plan §7 IT-4:
 * <b>override</b> ({@link GenerationPolicy#columnOverrides()}) → <b>name heuristic</b>
 * (DataFaker) → <b>type-based</b> generator. CHECK narrowing ({@link SimpleCheckParser})
 * feeds the type generator; an unrecognized CHECK logs a WARN and falls back to the
 * plain type domain (AC-16).
 *
 * <p>{@link #generate(TableMeta, ColumnMeta, GenerationContext)} additionally enforces
 * UNIQUE constraints of the table (single-column and composite): on collision the value
 * is regenerated, at most {@link UniquenessTracker#MAX_ATTEMPTS} attempts, then a
 * {@link UniquenessExhaustedException} is thrown (AC-15, plan R7 — never a hang).
 *
 * <p>Scope boundaries (IT-5 planner): FK columns are NOT generated here; NOT NULL +
 * DEFAULT + {@code preferDefaultsOverGeneration} is a planner decision — this layer
 * always can generate a value. Overrides are trusted user code: their result is used
 * as-is (only uniqueness is enforced).
 */
public final class GeneratorRegistry {

    private static final Logger log = LoggerFactory.getLogger(GeneratorRegistry.class);

    private final GenerationPolicy policy;
    // keyed by the whole ColumnMeta (record equality includes checks): same-named columns
    // of different tables may carry different CHECKs — a name-keyed cache would leak the
    // narrowing across tables when the planner (IT-5) reuses one registry for the run
    private final Map<ColumnMeta, CheckRange> checkRanges = new HashMap<>();
    private final Map<ColumnMeta, ValueGenerator> heuristics = new HashMap<>();
    private final Set<JDBCType> warnedUnsupportedTypes = new HashSet<>();

    public GeneratorRegistry(GenerationPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    /**
     * Resolves the generator for the column: override → heuristic → type-based.
     * CHECK parsing happens once per distinct column metadata and is cached.
     */
    public ValueGenerator generatorFor(ColumnMeta column) {
        Objects.requireNonNull(column, "column");
        ValueGenerator override = policy.columnOverrides().get(column.name());
        if (override != null) {
            return override;
        }
        CheckRange range = checkRangeFor(column);
        // computeIfAbsent would NPE on a null mapping result — plain get/put keeps "no heuristic" cacheable
        if (!heuristics.containsKey(column)) {
            heuristics.put(column, HeuristicGenerators.forColumn(column, range));
        }
        ValueGenerator heuristic = heuristics.get(column);
        if (heuristic != null) {
            return heuristic;
        }
        warnUnsupportedTypeOnce(column);
        return (col, context) -> ByTypeGenerators.generate(col, context, range);
    }

    /**
     * Generates one value for the column, enforcing every UNIQUE constraint of the table
     * that covers it (composite constraints included). Colliding values are regenerated
     * within the attempt budget; exhaustion throws {@link UniquenessExhaustedException}.
     *
     * <p>Composite semantics: the combination is checked and registered against the
     * values already present in {@link GenerationContext#currentRowValues()}; a member
     * not yet generated contributes {@code null}. The caller (planner, IT-5) MUST
     * generate constraint members in constraint-column order and clear the row view
     * between rows — then the LAST member's generation checks and registers the
     * complete combination exactly once per row. The accepted value is also put into
     * the row view so later members see it without a manual put.
     */
    public Object generate(TableMeta table, ColumnMeta column, GenerationContext context) {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(context, "context");
        ValueGenerator generator = generatorFor(column);
        List<UniqueConstraintMeta> constraints = uniqueConstraintsCovering(table, column);
        if (constraints.isEmpty()) {
            Object value = generator.generate(column, context);
            context.currentRowValues().put(column.name(), value);
            return value;
        }
        GenerationContext.UniquenessTracker tracker = context.uniquenessTracker();
        for (int attempt = 1; attempt <= UniquenessTracker.MAX_ATTEMPTS; attempt++) {
            Object value = generator.generate(column, context);
            if (allUnique(tracker, constraints, column, value, context)) {
                // keep the row view in sync BEFORE registering: the combination reads
                // the other members from the row, this column's slot takes the new value
                context.currentRowValues().put(column.name(), value);
                registerAll(tracker, constraints, column, value, context);
                return value;
            }
        }
        throw new UniquenessExhaustedException("Cannot generate a unique value for column '"
                + column.name() + "' of table " + table.ref().schema() + "." + table.ref().name()
                + " within " + UniquenessTracker.MAX_ATTEMPTS + " attempts (constraints: "
                + constraintNames(constraints) + ")");
    }

    // ------------------------------------------------------------------
    // CHECK narrowing
    // ------------------------------------------------------------------

    private CheckRange checkRangeFor(ColumnMeta column) {
        // present-with-null marks "already parsed, nothing recognized" — parse once per column
        if (checkRanges.containsKey(column)) {
            return checkRanges.get(column);
        }
        CheckRange merged = null;
        for (CheckConstraint check : column.checks()) {
            CheckRange parsed = SimpleCheckParser.parse(check.rawExpression());
            if (parsed == null) {
                log.warn("CHECK constraint '{}' on column '{}' is not a supported simple pattern — "
                        + "falling back to type-based generation", check.name(), column.name());
                continue;
            }
            merged = merge(merged, parsed, check.name(), column.name());
        }
        if (merged != null && isTemporalWithAmbiguousCheckUnits(column.sqlType())) {
            // AC-16: a recognized CHECK must be honored OR dropped with a WARN. Numeric
            // bounds on TIMESTAMP/TIME have no unambiguous unit (epoch days? seconds of
            // day? millis?) — unlike DATE, where epoch-day semantics is documented.
            // Consistent decision for BOTH types: ignore the narrowing with one WARN
            // per column (this method runs once per ColumnMeta thanks to the cache).
            log.warn("CHECK on column '{}' of type {} is recognized but not interpreted "
                    + "(numeric bounds on TIMESTAMP/TIME are unit-ambiguous) — "
                    + "falling back to type-based generation", column.name(), column.sqlType());
            merged = null;
        }
        checkRanges.put(column, merged);
        return merged;
    }

    /** TIMESTAMP/TIME families: the type generator does not interpret CHECK narrowings. */
    private static boolean isTemporalWithAmbiguousCheckUnits(JDBCType type) {
        return type == JDBCType.TIMESTAMP || type == JDBCType.TIMESTAMP_WITH_TIMEZONE
                || type == JDBCType.TIME || type == JDBCType.TIME_WITH_TIMEZONE;
    }

    /** One WARN per unsupported JDBC type: the fallback is a size-bounded string / UUID token. */
    private void warnUnsupportedTypeOnce(ColumnMeta column) {
        if (!ByTypeGenerators.isSupportedType(column.sqlType())
                && warnedUnsupportedTypes.add(column.sqlType())) {
            log.warn("No dedicated generator for JDBC type {} (column '{}') — "
                    + "best-effort fallback value will be used", column.sqlType(), column.name());
        }
    }

    /** Intersects parsed constraints of one column; mixed kinds intersect too (review MINOR-3). */
    private static CheckRange merge(CheckRange accumulated, CheckRange next, String constraintName, String column) {
        if (accumulated == null) {
            return next;
        }
        if (accumulated instanceof CheckRange.Range a && next instanceof CheckRange.Range b) {
            BigDecimal min = a.min() == null ? b.min()
                    : b.min() == null ? a.min() : a.min().max(b.min());
            BigDecimal max = a.max() == null ? b.max()
                    : b.max() == null ? a.max() : a.max().min(b.max());
            if (min != null && max != null && min.compareTo(max) > 0) {
                throw new IllegalStateException("Conflicting CHECK constraints on column '" + column
                        + "': empty range [" + min + ", " + max + "] (constraint '" + constraintName + "')");
            }
            return new CheckRange.Range(min, max);
        }
        if (accumulated instanceof CheckRange.InList a && next instanceof CheckRange.InList b) {
            List<Object> common = new ArrayList<>(a.values());
            common.retainAll(b.values());
            if (common.isEmpty()) {
                throw new IllegalStateException("Conflicting CHECK constraints on column '" + column
                        + "': IN lists have no common value (constraint '" + constraintName + "')");
            }
            return new CheckRange.InList(common);
        }
        // Range + InList: filter the list by the bounds instead of dropping BOTH checks
        // (review MINOR-3 — returning null silently discarded the recognized narrowing).
        CheckRange.Range range = accumulated instanceof CheckRange.Range r
                ? r : (CheckRange.Range) next;
        CheckRange.InList inList = accumulated instanceof CheckRange.InList l
                ? l : (CheckRange.InList) next;
        List<Object> within = new ArrayList<>();
        for (Object value : inList.values()) {
            if (value instanceof BigDecimal number
                    && (range.min() == null || number.compareTo(range.min()) >= 0)
                    && (range.max() == null || number.compareTo(range.max()) <= 0)) {
                within.add(value);
            }
        }
        if (within.isEmpty()) {
            throw new IllegalStateException("Conflicting CHECK constraints on column '" + column
                    + "': IN list has no value within range [" + range.min() + ", " + range.max()
                    + "] (constraint '" + constraintName + "')");
        }
        return new CheckRange.InList(within);
    }

    // ------------------------------------------------------------------
    // UNIQUE enforcement
    // ------------------------------------------------------------------

    private static List<UniqueConstraintMeta> uniqueConstraintsCovering(TableMeta table, ColumnMeta column) {
        List<UniqueConstraintMeta> covering = new ArrayList<>();
        for (UniqueConstraintMeta constraint : table.uniqueConstraints()) {
            if (constraint.columns().contains(column.name())) {
                covering.add(constraint);
            }
        }
        return covering;
    }

    private static boolean allUnique(GenerationContext.UniquenessTracker tracker,
                                     List<UniqueConstraintMeta> constraints, ColumnMeta column,
                                     Object value, GenerationContext context) {
        for (UniqueConstraintMeta constraint : constraints) {
            if (!otherMembersPresent(constraint, column, context)) {
                // incomplete combination: nothing to compare against yet — the check
                // (and registration) happens when the LAST member is generated
                continue;
            }
            if (!tracker.isUnique(constraint.name(), combination(constraint, column, value, context))) {
                return false;
            }
        }
        return true;
    }

    private static void registerAll(GenerationContext.UniquenessTracker tracker,
                                    List<UniqueConstraintMeta> constraints, ColumnMeta column,
                                    Object value, GenerationContext context) {
        for (UniqueConstraintMeta constraint : constraints) {
            // register only COMPLETE combinations: a (value, null) placeholder for a
            // not-yet-generated member would occupy a domain slot and cause premature
            // exhaustion. With constraint-order generation the LAST member registers
            // the full combination exactly once per row.
            if (otherMembersPresent(constraint, column, context)) {
                tracker.register(constraint.name(), combination(constraint, column, value, context));
            }
        }
    }

    private static boolean otherMembersPresent(UniqueConstraintMeta constraint, ColumnMeta column,
                                               GenerationContext context) {
        for (String name : constraint.columns()) {
            if (!name.equals(column.name()) && !context.currentRowValues().containsKey(name)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Value combination positionally aligned with the constraint columns: the freshly
     * generated value for the current column, already-generated row values for the rest.
     * A not-yet-generated member contributes null; registration is deferred until all
     * members are present ({@link #registerAll}). A present-but-null member (nullable
     * column) is a legitimate combination part.
     */
    private static List<Object> combination(UniqueConstraintMeta constraint, ColumnMeta column,
                                            Object value, GenerationContext context) {
        List<Object> values = new ArrayList<>(constraint.columns().size());
        for (String name : constraint.columns()) {
            values.add(name.equals(column.name()) ? value : context.currentRowValues().get(name));
        }
        return values;
    }

    private static String constraintNames(List<UniqueConstraintMeta> constraints) {
        return constraints.stream().map(UniqueConstraintMeta::name).reduce((a, b) -> a + ", " + b).orElse("");
    }
}
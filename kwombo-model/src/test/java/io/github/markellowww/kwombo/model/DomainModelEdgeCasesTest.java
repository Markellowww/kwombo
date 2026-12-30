package io.github.markellowww.kwombo.model;

import java.sql.JDBCType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boundary and negative cases for the pure domain records, complementing
 * {@link DomainModelTest} (AC-3 / AC-4): single-column FK, duplicate names,
 * null guards, defensive copies of every collection, value semantics as map
 * keys and concurrent reads of the immutable model. No database involved.
 */
class DomainModelEdgeCasesTest {

    private static final TableRef ORDERS = new TableRef("public", "orders");
    private static final TableRef ORDER_ITEMS = new TableRef("public", "order_items");

    private static ColumnMeta column(String name, boolean nullable) {
        return new ColumnMeta(name, JDBCType.BIGINT, "int8", 19, 0,
            nullable, false, null, List.of());
    }

    private static TableMeta table(TableRef ref, ColumnMeta... columns) {
        return new TableMeta(ref, List.of(columns), List.of(), List.of(), List.of(), List.of());
    }

    @Nested
    class ColumnByNameBoundaries {

        @Test
        void throwsOnTableWithEmptyColumnList() { // AC-3 boundary: empty list
            TableMeta empty = table(ORDER_ITEMS);
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> empty.columnByName("anything"));
            assertTrue(ex.getMessage().contains("anything"));
        }

        @Test
        void lookupIsCaseSensitive() {
            TableMeta t = table(ORDER_ITEMS, column("order_id", false));
            assertThrows(IllegalArgumentException.class, () -> t.columnByName("ORDER_ID"));
        }

        @Test
        void nullNameThrowsNullPointerException() {
            TableMeta t = table(ORDER_ITEMS, column("order_id", false));
            assertThrows(NullPointerException.class, () -> t.columnByName(null));
        }

        @Test
        void duplicateNamesReturnFirstOccurrence() {
            // Documents current behavior: the model does not reject duplicate column
            // names (a real DB cannot produce them); columnByName returns the first match.
            ColumnMeta first = column("id", false);
            ColumnMeta second = column("id", true);
            TableMeta t = table(ORDER_ITEMS, first, second);

            assertSame(first, t.columnByName("id"));
        }
    }

    @Nested
    class SingleColumnFkNullability {

        private ForeignKeyMeta singleFk(String sourceColumn) {
            return new ForeignKeyMeta("fk_items_orders", ORDER_ITEMS,
                List.of(sourceColumn), ORDERS, List.of("id"));
        }

        @Test
        void nullableSingleColumnFkIsNullable() { // AC-4 boundary: single-column FK
            TableMeta t = table(ORDER_ITEMS, column("order_id", true));
            assertTrue(singleFk("order_id").isNullable(t));
        }

        @Test
        void notNullSingleColumnFkIsNotNullable() { // AC-4 boundary: single-column FK
            TableMeta t = table(ORDER_ITEMS, column("order_id", false));
            assertFalse(singleFk("order_id").isNullable(t));
        }

        @Test
        void nullabilityIsDecidedBySourceColumnsNotTargetColumns() {
            // Source column "order_id" is nullable; a same-named-as-target column "id"
            // in the same table is NOT NULL and must not affect the result.
            TableMeta t = table(ORDER_ITEMS, column("order_id", true), column("id", false));
            assertTrue(singleFk("order_id").isNullable(t));
        }

        @Test
        void missingSourceColumnPropagatesColumnByNameException() {
            TableMeta t = table(ORDER_ITEMS, column("other", true));
            ForeignKeyMeta fk = singleFk("order_id");
            assertThrows(IllegalArgumentException.class, () -> fk.isNullable(t));
        }

        @Test
        void nullTableMetaThrowsNullPointerException() {
            ForeignKeyMeta fk = singleFk("order_id");
            assertThrows(NullPointerException.class, () -> fk.isNullable(null));
        }

        @Test
        void emptySourceColumnsYieldVacuousTrue() {
            // Documents current behavior for degenerate input: an empty FK is not a
            // valid domain object (introspection never produces it); allMatch on an
            // empty stream is vacuously true. See test report, "Risks and questions".
            ForeignKeyMeta emptyFk = new ForeignKeyMeta("fk_empty", ORDER_ITEMS,
                List.of(), ORDERS, List.of());
            assertTrue(emptyFk.isNullable(table(ORDER_ITEMS)));
        }
    }

    @Nested
    class NullGuards {

        @Test
        void tableRefRejectsNullSchemaAndName() {
            assertThrows(NullPointerException.class, () -> new TableRef(null, "orders"));
            assertThrows(NullPointerException.class, () -> new TableRef("public", null));
        }

        @Test
        void checkConstraintRejectsNullFields() {
            assertThrows(NullPointerException.class, () -> new CheckConstraint(null, "(x > 0)"));
            assertThrows(NullPointerException.class, () -> new CheckConstraint("ck", null));
        }

        @Test
        void columnMetaRejectsNullNameTypeAndChecks() {
            assertThrows(NullPointerException.class, () -> new ColumnMeta(
                null, JDBCType.INTEGER, "int4", 10, 0, true, false, null, List.of()));
            assertThrows(NullPointerException.class, () -> new ColumnMeta(
                "id", null, "int4", 10, 0, true, false, null, List.of()));
            assertThrows(NullPointerException.class, () -> new ColumnMeta(
                "id", JDBCType.INTEGER, "int4", 10, 0, true, false, null, null));
        }

        @Test
        void columnMetaAllowsNullNativeTypeAndDefault() {
            // Documented deviation: JDBC may not report a native type / DEFAULT clause.
            ColumnMeta c = new ColumnMeta("id", JDBCType.INTEGER, null, 10, 0,
                false, false, null, List.of());
            assertNull(c.nativeTypeName());
            assertNull(c.defaultValueExpr());
        }

        @Test
        void foreignKeyMetaRejectsNullFields() {
            assertThrows(NullPointerException.class, () -> new ForeignKeyMeta(
                null, ORDER_ITEMS, List.of("a"), ORDERS, List.of("id")));
            assertThrows(NullPointerException.class, () -> new ForeignKeyMeta(
                "fk", null, List.of("a"), ORDERS, List.of("id")));
            assertThrows(NullPointerException.class, () -> new ForeignKeyMeta(
                "fk", ORDER_ITEMS, null, ORDERS, List.of("id")));
            assertThrows(NullPointerException.class, () -> new ForeignKeyMeta(
                "fk", ORDER_ITEMS, List.of("a"), null, List.of("id")));
            assertThrows(NullPointerException.class, () -> new ForeignKeyMeta(
                "fk", ORDER_ITEMS, List.of("a"), ORDERS, null));
        }

        @Test
        void uniqueConstraintMetaRejectsNullFields() {
            assertThrows(NullPointerException.class,
                () -> new UniqueConstraintMeta(null, List.of("email")));
            assertThrows(NullPointerException.class,
                () -> new UniqueConstraintMeta("uq", null));
        }

        @Test
        void tableMetaRejectsNullRefAndLists() {
            assertThrows(NullPointerException.class, () -> new TableMeta(
                null, List.of(), List.of(), List.of(), List.of(), List.of()));
            assertThrows(NullPointerException.class, () -> new TableMeta(
                ORDER_ITEMS, null, List.of(), List.of(), List.of(), List.of()));
            assertThrows(NullPointerException.class, () -> new TableMeta(
                ORDER_ITEMS, List.of(), null, List.of(), List.of(), List.of()));
            assertThrows(NullPointerException.class, () -> new TableMeta(
                ORDER_ITEMS, List.of(), List.of(), null, List.of(), List.of()));
            assertThrows(NullPointerException.class, () -> new TableMeta(
                ORDER_ITEMS, List.of(), List.of(), List.of(), null, List.of()));
            assertThrows(NullPointerException.class, () -> new TableMeta(
                ORDER_ITEMS, List.of(), List.of(), List.of(), List.of(), null));
        }

        @Test
        void schemaModelRejectsNullMap() {
            assertThrows(NullPointerException.class, () -> new SchemaModel(null));
        }

        @Test
        void listsRejectNullElements() {
            List<ColumnMeta> withNull = new ArrayList<>();
            withNull.add(null);
            assertThrows(NullPointerException.class, () -> new TableMeta(
                ORDER_ITEMS, withNull, List.of(), List.of(), List.of(), List.of()));
        }
    }

    @Nested
    class DefensiveCopiesOfRemainingCollections {

        @Test
        void fkColumnListsAreCopiedFromMutableSources() {
            List<String> source = new ArrayList<>(List.of("order_id"));
            List<String> target = new ArrayList<>(List.of("id"));
            ForeignKeyMeta fk = new ForeignKeyMeta("fk", ORDER_ITEMS, source, ORDERS, target);
            source.add("injected");
            target.clear();

            assertEquals(List.of("order_id"), fk.sourceColumns());
            assertEquals(List.of("id"), fk.targetColumns());
        }

        @Test
        void uniqueConstraintColumnsAreCopiedFromMutableSource() {
            List<String> columns = new ArrayList<>(List.of("email"));
            UniqueConstraintMeta unique = new UniqueConstraintMeta("uq_email", columns);
            columns.add("login");

            assertEquals(List.of("email"), unique.columns());
        }

        @Test
        void allTableMetaListsAreCopiedFromMutableSources() {
            List<String> pk = new ArrayList<>(List.of("id"));
            List<ForeignKeyMeta> outgoing = new ArrayList<>();
            List<ForeignKeyMeta> incoming = new ArrayList<>();
            List<UniqueConstraintMeta> uniques =
                new ArrayList<>(List.of(new UniqueConstraintMeta("uq", List.of("id"))));
            TableMeta t = new TableMeta(ORDERS, List.of(column("id", false)),
                pk, outgoing, incoming, uniques);

            pk.clear();
            outgoing.add(new ForeignKeyMeta("fk", ORDER_ITEMS, List.of("x"), ORDERS, List.of("id")));
            incoming.add(new ForeignKeyMeta("fk2", ORDER_ITEMS, List.of("y"), ORDERS, List.of("id")));
            uniques.clear();

            assertEquals(List.of("id"), t.primaryKeyColumns());
            assertTrue(t.outgoingFks().isEmpty());
            assertTrue(t.incomingFks().isEmpty());
            assertEquals(1, t.uniqueConstraints().size());
        }

        @Test
        void remainingTableMetaListsRejectModification() {
            TableMeta t = table(ORDERS, column("id", false));
            assertThrows(UnsupportedOperationException.class,
                () -> t.primaryKeyColumns().add("id"));
            assertThrows(UnsupportedOperationException.class, () -> t.outgoingFks().clear());
            assertThrows(UnsupportedOperationException.class, () -> t.incomingFks().clear());
            assertThrows(UnsupportedOperationException.class, () -> t.uniqueConstraints().clear());
        }
    }

    @Nested
    class ValueSemanticsAsKeys {

        @Test
        void valueEqualTableRefsHaveEqualHashCodesAndCollapseInHashMap() {
            TableRef a = new TableRef("public", "orders");
            TableRef b = new TableRef("public", "orders");
            assertEquals(a, b);
            assertEquals(a.hashCode(), b.hashCode());
            assertNotEquals(a, new TableRef("archive", "orders"));
            assertNotEquals(a, new TableRef("public", "customers"));

            Map<TableRef, TableMeta> map = new HashMap<>();
            TableMeta orders = table(ORDERS, column("id", false));
            map.put(a, orders);
            assertSame(orders, map.get(b));
        }

        @Test
        void valueEqualUniqueConstraintsCollapseInHashSet() {
            // UniqueConstraintMeta is a key in the future UniquenessTracker.
            Set<UniqueConstraintMeta> set = new HashSet<>();
            set.add(new UniqueConstraintMeta("uq", List.of("user_id", "product_id")));
            set.add(new UniqueConstraintMeta("uq", List.of("user_id", "product_id")));
            assertEquals(1, set.size());

            // Column order is significant: (a,b) and (b,a) are different constraints.
            set.add(new UniqueConstraintMeta("uq", List.of("product_id", "user_id")));
            assertEquals(2, set.size());
        }

        @Test
        void schemaModelGetNullThrowsNpeDueToImmutableMap() {
            // Documents behavior: Map.copyOf rejects null keys even for lookups.
            // A null TableRef is invalid input; callers must never pass it.
            SchemaModel schema = new SchemaModel(Map.of());
            assertThrows(NullPointerException.class, () -> schema.get(null));
        }
    }

    @Nested
    class ConcurrentReads {

        @Test
        void immutableModelSupportsParallelLookups() {
            // Records are immutable and safely shared: hammer lookups from a parallel
            // stream; no sleeps, no ordering assumptions.
            ColumnMeta orderId = column("order_id", true);
            ColumnMeta productId = column("product_id", true);
            ForeignKeyMeta fk = new ForeignKeyMeta("fk", ORDER_ITEMS,
                List.of("order_id", "product_id"), ORDERS, List.of("id", "product_id"));
            TableMeta items = new TableMeta(ORDER_ITEMS, List.of(orderId, productId),
                List.of(), List.of(fk), List.of(), List.of());
            SchemaModel schema = new SchemaModel(Map.of(ORDER_ITEMS, items));

            IntStream.range(0, 1_000).parallel().forEach(i -> {
                assertSame(orderId, items.columnByName("order_id"));
                assertSame(items, schema.get(new TableRef("public", "order_items")));
                assertTrue(fk.isNullable(items));
                assertThrows(IllegalArgumentException.class,
                    () -> items.columnByName("missing_" + i));
            });
        }
    }
}
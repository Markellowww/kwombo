package io.github.markellowww.kwombo.model;

import java.sql.JDBCType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests of the pure domain records (no database). Covers plan AC-3 and AC-4. */
class DomainModelTest {

    private static final TableRef ORDERS = new TableRef("public", "orders");
    private static final TableRef ORDER_ITEMS = new TableRef("public", "order_items");

    private static ColumnMeta column(String name, boolean nullable) {
        return new ColumnMeta(name, JDBCType.BIGINT, "int8", 19, 0,
            nullable, false, null, List.of());
    }

    private static TableMeta orderItemsTable(boolean orderIdNullable, boolean productIdNullable) {
        ForeignKeyMeta compositeFk = new ForeignKeyMeta(
            "fk_order_items_order_product", ORDER_ITEMS,
            List.of("order_id", "product_id"), ORDERS, List.of("id", "product_id"));
        return new TableMeta(
            ORDER_ITEMS,
            List.of(column("order_id", orderIdNullable), column("product_id", productIdNullable)),
            List.of("order_id", "product_id"),
            List.of(compositeFk),
            List.of(),
            List.of());
    }

    @Nested
    class ColumnByName {

        @Test
        void returnsTheSameColumnWhenNameExists() { // AC-3
            ColumnMeta orderId = column("order_id", false);
            TableMeta table = new TableMeta(ORDER_ITEMS,
                List.of(orderId, column("product_id", true)),
                List.of("order_id"), List.of(), List.of(), List.of());

            assertSame(orderId, table.columnByName("order_id"));
        }

        @Test
        void throwsWhenColumnIsMissing() { // AC-3
            TableMeta table = orderItemsTable(false, false);

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> table.columnByName("missing"));
            assertTrue(ex.getMessage().contains("missing"));
            assertTrue(ex.getMessage().contains("order_items"));
        }
    }

    @Nested
    class ForeignKeyNullability {

        private ForeignKeyMeta fkOf(TableMeta table) {
            return table.outgoingFks().get(0);
        }

        @Test
        void compositeFkIsNotNullableWhenOneColumnIsNotNull() { // AC-4
            TableMeta table = orderItemsTable(false, true);
            assertFalse(fkOf(table).isNullable(table));

            TableMeta mirrored = orderItemsTable(true, false);
            assertFalse(fkOf(mirrored).isNullable(mirrored));
        }

        @Test
        void compositeFkIsNullableWhenAllColumnsAreNullable() { // AC-4
            TableMeta table = orderItemsTable(true, true);
            assertTrue(fkOf(table).isNullable(table));
        }
    }

    @Nested
    class SchemaLookup {

        @Test
        void getReturnsTableByRef() {
            TableMeta orders = new TableMeta(ORDERS, List.of(column("id", false)),
                List.of("id"), List.of(), List.of(), List.of());
            SchemaModel schema = new SchemaModel(Map.of(ORDERS, orders));

            assertSame(orders, schema.get(ORDERS));
            assertSame(orders, schema.get(new TableRef("public", "orders")));
        }

        @Test
        void getReturnsNullForUnknownRef() {
            SchemaModel schema = new SchemaModel(Map.of());
            assertNull(schema.get(new TableRef("public", "unknown")));
        }

        @Test
        void tableRefWorksAsMapKeyByValueEquality() {
            Map<TableRef, String> byRef = new HashMap<>();
            byRef.put(new TableRef("public", "orders"), "first");
            byRef.put(new TableRef("public", "orders"), "second");

            assertEquals(1, byRef.size());
            assertEquals("second", byRef.get(new TableRef("public", "orders")));
            assertNull(byRef.get(new TableRef("archive", "orders")));
        }
    }

    @Nested
    class Immutability {

        @Test
        void returnedColumnListRejectsModification() {
            TableMeta table = orderItemsTable(false, false);
            assertThrows(UnsupportedOperationException.class,
                () -> table.columns().add(column("extra", true)));
        }

        @Test
        void returnedFkColumnListRejectsModification() {
            ForeignKeyMeta fk = orderItemsTable(false, false).outgoingFks().get(0);
            assertThrows(UnsupportedOperationException.class,
                () -> fk.sourceColumns().add("extra"));
            assertThrows(UnsupportedOperationException.class,
                () -> fk.targetColumns().clear());
        }

        @Test
        void returnedTablesMapRejectsModification() {
            SchemaModel schema = new SchemaModel(Map.of());
            assertThrows(UnsupportedOperationException.class,
                () -> schema.tables().put(ORDERS, orderItemsTable(false, false)));
        }

        @Test
        void mutatingSourceCollectionsDoesNotAffectRecords() {
            List<ColumnMeta> columns = new ArrayList<>(List.of(column("order_id", false)));
            TableMeta table = new TableMeta(ORDER_ITEMS, columns,
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
            columns.add(column("injected", true));

            assertEquals(1, table.columns().size());
            assertThrows(IllegalArgumentException.class, () -> table.columnByName("injected"));

            Map<TableRef, TableMeta> tables = new HashMap<>(Map.of(ORDER_ITEMS, table));
            SchemaModel schema = new SchemaModel(tables);
            tables.clear();

            assertSame(table, schema.get(ORDER_ITEMS));
        }

        @Test
        void checksListIsCopiedAndImmutable() {
            List<CheckConstraint> checks =
                new ArrayList<>(List.of(new CheckConstraint("ck_age", "(age >= 18)")));
            ColumnMeta age = new ColumnMeta("age", JDBCType.INTEGER, "int4", 10, 0,
                false, false, null, checks);
            checks.clear();

            assertEquals(1, age.checks().size());
            assertThrows(UnsupportedOperationException.class, () -> age.checks().clear());
        }

        @Test
        void uniqueConstraintColumnsAreImmutable() {
            UniqueConstraintMeta unique =
                new UniqueConstraintMeta("uq_email", List.of("email"));
            assertThrows(UnsupportedOperationException.class,
                () -> unique.columns().add("login"));
        }
    }
}
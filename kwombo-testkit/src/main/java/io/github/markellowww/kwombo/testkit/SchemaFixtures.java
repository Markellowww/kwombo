package io.github.markellowww.kwombo.testkit;

import io.github.markellowww.kwombo.model.ColumnMeta;
import io.github.markellowww.kwombo.model.ForeignKeyMeta;
import io.github.markellowww.kwombo.model.SchemaModel;
import io.github.markellowww.kwombo.model.TableMeta;
import io.github.markellowww.kwombo.model.TableRef;

import java.sql.JDBCType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure {@link SchemaModel} fixtures for unit tests (plan §3.3 testkit): linear chain,
 * self-reference, nullable / NOT NULL cycles — no database involved.
 *
 * <p>Mirrors the shapes of the sandbox DDL (plan §6) with the same table and constraint
 * names, so unit expectations match the integration sandbox. {@code incomingFks} are
 * mirrored from outgoing FKs exactly like {@code JdbcSchemaIntrospector} does.
 */
public final class SchemaFixtures {

    /** Schema name used by all fixtures (matches the PG sandbox convention). */
    public static final String SCHEMA = "public";

    private SchemaFixtures() {
    }

    /** Ref inside the fixture schema {@value #SCHEMA}. */
    public static TableRef ref(String name) {
        return new TableRef(SCHEMA, name);
    }

    /** BIGINT PK column named {@code id} (no autoincrement flag needed by graph tests). */
    public static ColumnMeta idColumn() {
        return column("id", JDBCType.BIGINT, false);
    }

    /** Plain column with the given nullability (VARCHAR(100) by default shape). */
    public static ColumnMeta column(String name, JDBCType type, boolean nullable) {
        return new ColumnMeta(name, type, type.getName().toLowerCase(), 100, 0, nullable, false, null, List.of());
    }

    /** Single-column FK {@code source(fkColumn) -> target("id")} with the given constraint name. */
    public static ForeignKeyMeta fk(String constraintName, TableRef source, String fkColumn, TableRef target) {
        return new ForeignKeyMeta(constraintName, source, List.of(fkColumn), target, List.of("id"));
    }

    /**
     * Linear chain: {@code order_items -> orders -> customers},
     * {@code order_items -> products -> categories} (composite FK order_items -> orders
     * included, like the sandbox). Five tables, no cycles.
     */
    public static SchemaModel linearChain() {
        TableRef categories = ref("categories");
        TableRef products = ref("products");
        TableRef customers = ref("customers");
        TableRef orders = ref("orders");
        TableRef orderItems = ref("order_items");

        TableBuilder categoriesTable = table(categories).column(idColumn()).column(varchar("name"));
        TableBuilder productsTable = table(products).column(idColumn()).column(bigint("category_id", false))
                .fk(fk("fk_products_category", products, "category_id", categories));
        TableBuilder customersTable = table(customers).column(idColumn()).column(varchar("email"));
        TableBuilder ordersTable = table(orders).column(idColumn())
                .column(bigint("customer_id", false)).column(bigint("product_id", false))
                .fk(fk("fk_orders_customer", orders, "customer_id", customers))
                .fk(fk("fk_orders_product", orders, "product_id", products));
        TableBuilder orderItemsTable = table(orderItems).column(idColumn())
                .column(bigint("order_id", false)).column(bigint("product_id", false))
                .fk(new ForeignKeyMeta("fk_order_items_order_product", orderItems,
                        List.of("order_id", "product_id"), orders, List.of("id", "product_id")))
                .fk(fk("fk_order_items_product", orderItems, "product_id", products));

        return assemble(categoriesTable, productsTable, customersTable, ordersTable, orderItemsTable);
    }

    /** {@code employees} with a nullable self-referencing {@code manager_id} (sandbox shape). */
    public static SchemaModel selfReference() {
        TableRef employees = ref("employees");
        return assemble(table(employees).column(idColumn()).column(varchar("full_name"))
                .column(bigint("manager_id", true))
                .fk(fk("fk_employees_manager", employees, "manager_id", employees)));
    }

    /** Cycle {@code cycle_a_nullable <-> cycle_b_nullable}: BOTH FK columns nullable. */
    public static SchemaModel nullableCycle() {
        return cycle("cycle_a_nullable", "cycle_b_nullable", "b_id", "a_id",
                "fk_cycle_a_nullable_b", "fk_cycle_b_nullable_a", true, true);
    }

    /** Cycle {@code cycle_a_required <-> cycle_b_required}: BOTH FK columns NOT NULL. */
    public static SchemaModel requiredCycle() {
        return cycle("cycle_a_required", "cycle_b_required", "b_id", "a_id",
                "fk_cycle_a_required_b", "fk_cycle_b_required_a", false, false);
    }

    /**
     * Mixed cycle {@code mixed_a <-> mixed_b}: {@code mixed_a.b_id} nullable,
     * {@code mixed_b.a_id} NOT NULL. Breaking must defer the nullable edge even when
     * the DFS closes the cycle through the NOT NULL one.
     */
    public static SchemaModel mixedCycle() {
        return cycle("mixed_a", "mixed_b", "b_id", "a_id",
                "fk_mixed_a_b", "fk_mixed_b_a", true, false);
    }

    /**
     * {@code orders} with an additional nullable FK {@code coupon_id -> coupons} where
     * {@code coupons} is NOT part of the returned schema (out-of-schema FK case).
     */
    public static SchemaModel nullableFkOutsideSchema() {
        TableRef orders = ref("orders");
        TableRef coupons = ref("coupons"); // deliberately absent from the schema map
        TableMeta ordersMeta = table(orders).column(idColumn()).column(bigint("coupon_id", true))
                .fk(fk("fk_orders_coupon", orders, "coupon_id", coupons))
                .build(List.of());
        return new SchemaModel(Map.of(orders, ordersMeta));
    }

    /** Same as {@link #nullableFkOutsideSchema()} but the FK column is NOT NULL. */
    public static SchemaModel requiredFkOutsideSchema() {
        TableRef orders = ref("orders");
        TableRef coupons = ref("coupons");
        TableMeta ordersMeta = table(orders).column(idColumn()).column(bigint("coupon_id", false))
                .fk(fk("fk_orders_coupon", orders, "coupon_id", coupons))
                .build(List.of());
        return new SchemaModel(Map.of(orders, ordersMeta));
    }

    // ------------------------------------------------------------------
    // builders
    // ------------------------------------------------------------------

    /** Mutable builder of a {@link TableMeta}; incoming FKs are supplied at {@link #build(List)}. */
    public static TableBuilder table(TableRef ref) {
        return new TableBuilder(ref);
    }

    /** Builder collecting columns and outgoing FKs; PK defaults to {@code ["id"]} when present. */
    public static final class TableBuilder {

        private final TableRef ref;
        private final List<ColumnMeta> columns = new ArrayList<>();
        private final List<ForeignKeyMeta> outgoing = new ArrayList<>();

        private TableBuilder(TableRef ref) {
            this.ref = ref;
        }

        public TableBuilder column(ColumnMeta column) {
            columns.add(column);
            return this;
        }

        public TableBuilder fk(ForeignKeyMeta fk) {
            outgoing.add(fk);
            return this;
        }

        public TableRef ref() {
            return ref;
        }

        public List<ForeignKeyMeta> outgoingFks() {
            return List.copyOf(outgoing);
        }

        /** Builds the table with the given incoming FKs (mirrored by {@code assemble}). */
        public TableMeta build(List<ForeignKeyMeta> incoming) {
            List<String> pk = columns.stream().anyMatch(c -> c.name().equals("id")) ? List.of("id") : List.of();
            return new TableMeta(ref, columns, pk, outgoing, incoming, List.of());
        }
    }

    /** Assembles a schema, mirroring every outgoing FK into the target's incomingFks. */
    public static SchemaModel assemble(TableBuilder... tables) {
        Map<TableRef, List<ForeignKeyMeta>> incoming = new LinkedHashMap<>();
        for (TableBuilder table : tables) {
            for (ForeignKeyMeta fk : table.outgoingFks()) {
                incoming.computeIfAbsent(fk.targetTable(), k -> new ArrayList<>()).add(fk);
            }
        }
        Map<TableRef, TableMeta> byRef = new LinkedHashMap<>();
        for (TableBuilder table : tables) {
            byRef.put(table.ref(), table.build(incoming.getOrDefault(table.ref(), List.of())));
        }
        return new SchemaModel(byRef);
    }

    private static SchemaModel cycle(String aName, String bName, String aFkColumn, String bFkColumn,
                                     String aFkName, String bFkName, boolean aNullable, boolean bNullable) {
        TableRef a = ref(aName);
        TableRef b = ref(bName);
        TableBuilder aTable = table(a).column(idColumn()).column(varchar("name"))
                .column(bigint(aFkColumn, aNullable))
                .fk(fk(aFkName, a, aFkColumn, b));
        TableBuilder bTable = table(b).column(idColumn()).column(varchar("name"))
                .column(bigint(bFkColumn, bNullable))
                .fk(fk(bFkName, b, bFkColumn, a));
        return assemble(aTable, bTable);
    }

    private static ColumnMeta varchar(String name) {
        return column(name, JDBCType.VARCHAR, false);
    }

    private static ColumnMeta bigint(String name, boolean nullable) {
        return column(name, JDBCType.BIGINT, nullable);
    }
}
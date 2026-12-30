package io.github.markellowww.kwombo.dialect.postgres;

import io.github.markellowww.kwombo.core.introspection.JdbcSchemaIntrospector;
import io.github.markellowww.kwombo.core.spi.DialectRegistry;
import io.github.markellowww.kwombo.model.CheckConstraint;
import io.github.markellowww.kwombo.model.ColumnMeta;
import io.github.markellowww.kwombo.model.ForeignKeyMeta;
import io.github.markellowww.kwombo.model.SchemaModel;
import io.github.markellowww.kwombo.model.TableMeta;
import io.github.markellowww.kwombo.model.TableRef;
import io.github.markellowww.kwombo.model.UniqueConstraintMeta;
import io.github.markellowww.kwombo.testkit.SandboxScripts;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.JDBCType;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * IT-2 acceptance criteria on Testcontainers PostgreSQL with the sandbox DDL (plan §7):
 * AC-5 (tables/columns/types/size/scale/nullable/autoIncrement/default),
 * AC-6 (composite FK as ONE ForeignKeyMeta, self-ref, mirrored incomingFks),
 * AC-7 (CHECK attribution to columns, no NOT NULL checks),
 * AC-8 (GenericDialect fallback: empty CHECK lists, no failure).
 *
 * <p>Requires Docker — tagged {@code integration}, run via {@code gradlew integrationTest}.
 * Each test applies the DDL into its OWN fresh schema (random name + search_path),
 * same pattern as {@code PostgresSandboxIT} (testkit).
 */
@Tag("integration")
@Testcontainers
class PostgresIntrospectionIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("postgres:16-alpine"));

    private static final Set<String> SANDBOX_TABLES = Set.of(
            "categories", "products", "customers", "orders", "order_items", "employees",
            "cycle_a_nullable", "cycle_b_nullable", "cycle_a_required", "cycle_b_required",
            "profiles");

    /** Opens a connection to a fresh schema with the sandbox DDL applied. */
    private static Connection connectWithSandbox() throws SQLException {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setServerNames(new String[]{POSTGRES.getHost()});
        ds.setPortNumbers(new int[]{POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)});
        ds.setDatabaseName(POSTGRES.getDatabaseName());
        ds.setUser(POSTGRES.getUsername());
        ds.setPassword(POSTGRES.getPassword());
        Connection connection = ds.getConnection();
        String schema = "sandbox_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        execute(connection, "CREATE SCHEMA " + schema);
        execute(connection, "SET search_path TO " + schema);
        applyDdl(connection);
        return connection;
    }

    /** Applies the sandbox DDL (strip full-line comments BEFORE splitting on ';', lesson №4). */
    private static void applyDdl(Connection connection) throws SQLException {
        StringBuilder ddl = new StringBuilder();
        for (String line : SandboxScripts.load("postgres").split("\n")) {
            if (!line.stripLeading().startsWith("--")) {
                ddl.append(line).append('\n');
            }
        }
        try (Statement statement = connection.createStatement()) {
            for (String sql : ddl.toString().split(";")) {
                String trimmed = sql.trim();
                if (!trimmed.isBlank()) {
                    statement.execute(trimmed);
                }
            }
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static SchemaModel introspect(Connection connection) throws SQLException {
        return new JdbcSchemaIntrospector().introspect(connection, connection.getSchema());
    }

    private static TableMeta table(SchemaModel model, String name) throws SQLException {
        TableMeta meta = model.tables().values().stream()
                .filter(t -> t.ref().name().equals(name))
                .findFirst().orElse(null);
        assertNotNull(meta, "table not introspected: " + name);
        return meta;
    }

    // ------------------------------------------------------------------
    // AC-5: all tables / columns / types / size / scale / nullable / autoIncrement / default
    // ------------------------------------------------------------------

    @Test
    void ac5AllTablesAndColumnsRecognized() throws Exception {
        try (Connection connection = connectWithSandbox()) {
            SchemaModel model = introspect(connection);
            assertEquals(SANDBOX_TABLES,
                    model.tables().keySet().stream().map(TableRef::name).collect(Collectors.toSet()),
                    "all sandbox tables must be introspected");

            // categories: id BIGSERIAL, name VARCHAR(100) NOT NULL, description TEXT NULL,
            // created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
            TableMeta categories = table(model, "categories");
            assertEquals(List.of("created_at", "description", "id", "name"),
                    categories.columns().stream().map(ColumnMeta::name).toList());
            assertColumn(categories.columnByName("id"), JDBCType.BIGINT, 19, 0, false, true);
            assertTrue(categories.columnByName("id").defaultValueExpr().startsWith("nextval("),
                    "BIGSERIAL default must be visible");
            assertColumn(categories.columnByName("name"), JDBCType.VARCHAR, 100, 0, false, false);
            assertNull(categories.columnByName("name").defaultValueExpr());
            ColumnMeta description = categories.columnByName("description");
            assertEquals(JDBCType.VARCHAR, description.sqlType(), "PG TEXT maps to JDBC VARCHAR");
            assertEquals("text", description.nativeTypeName());
            assertTrue(description.nullable());
            assertFalse(description.autoIncrement());
            ColumnMeta createdAt = categories.columnByName("created_at");
            assertEquals(JDBCType.TIMESTAMP, createdAt.sqlType());
            assertFalse(createdAt.nullable());
            assertEquals("CURRENT_TIMESTAMP", createdAt.defaultValueExpr());

            // products: price NUMERIC(10,2) NOT NULL DEFAULT 0.00, active BOOLEAN NOT NULL DEFAULT TRUE
            TableMeta products = table(model, "products");
            assertColumn(products.columnByName("id"), JDBCType.BIGINT, 19, 0, false, true);
            assertColumn(products.columnByName("category_id"), JDBCType.BIGINT, 19, 0, false, false);
            assertColumn(products.columnByName("name"), JDBCType.VARCHAR, 200, 0, false, false);
            ColumnMeta price = products.columnByName("price");
            assertEquals(JDBCType.NUMERIC, price.sqlType());
            assertEquals(10, price.size());
            assertEquals(2, price.scale());
            assertFalse(price.nullable());
            assertEquals("0.00", price.defaultValueExpr());
            ColumnMeta active = products.columnByName("active");
            assertEquals("bool", active.nativeTypeName());
            assertFalse(active.nullable());
            assertEquals("true", active.defaultValueExpr());

            // customers: email VARCHAR(255), age INTEGER NOT NULL
            TableMeta customers = table(model, "customers");
            assertColumn(customers.columnByName("email"), JDBCType.VARCHAR, 255, 0, false, false);
            assertColumn(customers.columnByName("first_name"), JDBCType.VARCHAR, 100, 0, false, false);
            assertColumn(customers.columnByName("last_name"), JDBCType.VARCHAR, 100, 0, false, false);
            assertColumn(customers.columnByName("age"), JDBCType.INTEGER, 10, 0, false, false);
            assertNull(customers.columnByName("age").defaultValueExpr());

            // orders: status VARCHAR(10) NOT NULL DEFAULT 'NEW'
            TableMeta orders = table(model, "orders");
            ColumnMeta status = orders.columnByName("status");
            assertEquals(JDBCType.VARCHAR, status.sqlType());
            assertEquals(10, status.size());
            assertFalse(status.nullable());
            assertTrue(status.defaultValueExpr().startsWith("'NEW'"),
                    "default 'NEW' must be visible, got: " + status.defaultValueExpr());
            assertEquals("CURRENT_TIMESTAMP", orders.columnByName("created_at").defaultValueExpr());

            // order_items: quantity INTEGER NOT NULL DEFAULT 1
            TableMeta orderItems = table(model, "order_items");
            ColumnMeta quantity = orderItems.columnByName("quantity");
            assertColumn(quantity, JDBCType.INTEGER, 10, 0, false, false);
            assertEquals("1", quantity.defaultValueExpr());

            // employees: manager_id BIGINT NULL (self-ref)
            TableMeta employees = table(model, "employees");
            assertColumn(employees.columnByName("manager_id"), JDBCType.BIGINT, 19, 0, true, false);

            // profiles: nickname VARCHAR(50), score INTEGER DEFAULT 0, birth_date DATE NULL
            TableMeta profiles = table(model, "profiles");
            assertColumn(profiles.columnByName("nickname"), JDBCType.VARCHAR, 50, 0, false, false);
            ColumnMeta score = profiles.columnByName("score");
            assertColumn(score, JDBCType.INTEGER, 10, 0, false, false);
            assertEquals("0", score.defaultValueExpr());
            ColumnMeta birthDate = profiles.columnByName("birth_date");
            assertEquals(JDBCType.DATE, birthDate.sqlType());
            assertTrue(birthDate.nullable());
            assertNull(birthDate.defaultValueExpr());

            // cycles: nullable pair vs NOT NULL pair
            assertTrue(table(model, "cycle_a_nullable").columnByName("b_id").nullable());
            assertTrue(table(model, "cycle_b_nullable").columnByName("a_id").nullable());
            assertFalse(table(model, "cycle_a_required").columnByName("b_id").nullable());
            assertFalse(table(model, "cycle_b_required").columnByName("a_id").nullable());

            // every SERIAL/BIGSERIAL id is auto-increment with a nextval default
            for (String name : List.of("categories", "products", "customers", "orders",
                    "order_items", "employees", "profiles",
                    "cycle_a_nullable", "cycle_b_nullable", "cycle_a_required", "cycle_b_required")) {
                ColumnMeta id = table(model, name).columnByName("id");
                assertTrue(id.autoIncrement(), name + ".id must be auto-increment");
                assertFalse(id.nullable(), name + ".id must be NOT NULL");
                assertNotNull(id.defaultValueExpr(), name + ".id must expose the sequence default");
            }

            // primary keys
            assertEquals(List.of("id"), categories.primaryKeyColumns());
            assertEquals(List.of("id"), orders.primaryKeyColumns());
        }
    }

    /**
     * Tester addition (AC-5 "assert per EVERY column"): exhaustive matrix of all
     * 44 sandbox columns — type/size/scale/nullable/autoIncrement/default for each,
     * so no column can silently change without a failing assert. Expected values
     * verified against a live PostgreSQL 16 + pgjdbc 42.7.5 metadata probe
     * (BIGSERIAL -> nativeTypeName "bigserial", TEXT -> VARCHAR/"text" size MAX_INT,
     * bool -> BIT size 1, TIMESTAMP size 29 scale 6, DATE size 13).
     */
    @Test
    void ac5EveryColumnMatchesFullExpectedMatrix() throws Exception {
        try (Connection connection = connectWithSandbox()) {
            SchemaModel model = introspect(connection);

            // name | sqlType | nativeTypeName | size | scale | nullable | autoIncrement
            Map<String, List<String[]>> expected = Map.ofEntries(
                    Map.entry("categories", List.of(
                            new String[]{"id", "BIGINT", "bigserial", "19", "0", "false", "true"},
                            new String[]{"name", "VARCHAR", "varchar", "100", "0", "false", "false"},
                            new String[]{"description", "VARCHAR", "text", "2147483647", "0", "true", "false"},
                            new String[]{"created_at", "TIMESTAMP", "timestamp", "29", "6", "false", "false"})),
                    Map.entry("products", List.of(
                            new String[]{"id", "BIGINT", "bigserial", "19", "0", "false", "true"},
                            new String[]{"category_id", "BIGINT", "int8", "19", "0", "false", "false"},
                            new String[]{"name", "VARCHAR", "varchar", "200", "0", "false", "false"},
                            new String[]{"price", "NUMERIC", "numeric", "10", "2", "false", "false"},
                            new String[]{"active", "BIT", "bool", "1", "0", "false", "false"})),
                    Map.entry("customers", List.of(
                            new String[]{"id", "BIGINT", "bigserial", "19", "0", "false", "true"},
                            new String[]{"email", "VARCHAR", "varchar", "255", "0", "false", "false"},
                            new String[]{"first_name", "VARCHAR", "varchar", "100", "0", "false", "false"},
                            new String[]{"last_name", "VARCHAR", "varchar", "100", "0", "false", "false"},
                            new String[]{"age", "INTEGER", "int4", "10", "0", "false", "false"})),
                    Map.entry("orders", List.of(
                            new String[]{"id", "BIGINT", "bigserial", "19", "0", "false", "true"},
                            new String[]{"customer_id", "BIGINT", "int8", "19", "0", "false", "false"},
                            new String[]{"product_id", "BIGINT", "int8", "19", "0", "false", "false"},
                            new String[]{"status", "VARCHAR", "varchar", "10", "0", "false", "false"},
                            new String[]{"created_at", "TIMESTAMP", "timestamp", "29", "6", "false", "false"})),
                    Map.entry("order_items", List.of(
                            new String[]{"id", "BIGINT", "bigserial", "19", "0", "false", "true"},
                            new String[]{"order_id", "BIGINT", "int8", "19", "0", "false", "false"},
                            new String[]{"product_id", "BIGINT", "int8", "19", "0", "false", "false"},
                            new String[]{"quantity", "INTEGER", "int4", "10", "0", "false", "false"})),
                    Map.entry("employees", List.of(
                            new String[]{"id", "BIGINT", "bigserial", "19", "0", "false", "true"},
                            new String[]{"full_name", "VARCHAR", "varchar", "200", "0", "false", "false"},
                            new String[]{"manager_id", "BIGINT", "int8", "19", "0", "true", "false"})),
                    Map.entry("cycle_a_nullable", List.of(
                            new String[]{"id", "BIGINT", "bigserial", "19", "0", "false", "true"},
                            new String[]{"name", "VARCHAR", "varchar", "100", "0", "false", "false"},
                            new String[]{"b_id", "BIGINT", "int8", "19", "0", "true", "false"})),
                    Map.entry("cycle_b_nullable", List.of(
                            new String[]{"id", "BIGINT", "bigserial", "19", "0", "false", "true"},
                            new String[]{"name", "VARCHAR", "varchar", "100", "0", "false", "false"},
                            new String[]{"a_id", "BIGINT", "int8", "19", "0", "true", "false"})),
                    Map.entry("cycle_a_required", List.of(
                            new String[]{"id", "BIGINT", "bigserial", "19", "0", "false", "true"},
                            new String[]{"name", "VARCHAR", "varchar", "100", "0", "false", "false"},
                            new String[]{"b_id", "BIGINT", "int8", "19", "0", "false", "false"})),
                    Map.entry("cycle_b_required", List.of(
                            new String[]{"id", "BIGINT", "bigserial", "19", "0", "false", "true"},
                            new String[]{"name", "VARCHAR", "varchar", "100", "0", "false", "false"},
                            new String[]{"a_id", "BIGINT", "int8", "19", "0", "false", "false"})),
                    Map.entry("profiles", List.of(
                            new String[]{"id", "BIGINT", "bigserial", "19", "0", "false", "true"},
                            new String[]{"user_id", "BIGINT", "int8", "19", "0", "false", "false"},
                            new String[]{"tenant_id", "BIGINT", "int8", "19", "0", "false", "false"},
                            new String[]{"nickname", "VARCHAR", "varchar", "50", "0", "false", "false"},
                            new String[]{"score", "INTEGER", "int4", "10", "0", "false", "false"},
                            new String[]{"birth_date", "DATE", "date", "13", "0", "true", "false"})));

            // defaults: "table.column" -> exact expression; absent entry = must be null;
            // auto-increment ids checked separately via nextval( prefix
            Map<String, String> defaults = Map.ofEntries(
                    Map.entry("categories.created_at", "CURRENT_TIMESTAMP"),
                    Map.entry("products.price", "0.00"),
                    Map.entry("products.active", "true"),
                    Map.entry("orders.status", "'NEW'::character varying"),
                    Map.entry("orders.created_at", "CURRENT_TIMESTAMP"),
                    Map.entry("order_items.quantity", "1"),
                    Map.entry("profiles.score", "0"));

            int assertedColumns = 0;
            for (Map.Entry<String, List<String[]>> tableEntry : expected.entrySet()) {
                TableMeta meta = table(model, tableEntry.getKey());
                assertEquals(tableEntry.getValue().size(), meta.columns().size(),
                        tableEntry.getKey() + ": column count");
                for (String[] spec : tableEntry.getValue()) {
                    ColumnMeta column = meta.columnByName(spec[0]);
                    String where = tableEntry.getKey() + "." + spec[0];
                    assertEquals(JDBCType.valueOf(spec[1]), column.sqlType(), where + " sqlType");
                    assertEquals(spec[2], column.nativeTypeName(), where + " nativeTypeName");
                    assertEquals(Integer.parseInt(spec[3]), column.size(), where + " size");
                    assertEquals(Integer.parseInt(spec[4]), column.scale(), where + " scale");
                    assertEquals(Boolean.parseBoolean(spec[5]), column.nullable(), where + " nullable");
                    assertEquals(Boolean.parseBoolean(spec[6]), column.autoIncrement(),
                            where + " autoIncrement");
                    String expectedDefault = defaults.get(where);
                    if (Boolean.parseBoolean(spec[6])) {
                        assertNotNull(column.defaultValueExpr(), where + " sequence default");
                        assertTrue(column.defaultValueExpr().startsWith("nextval("),
                                where + " default: " + column.defaultValueExpr());
                    } else if (expectedDefault != null) {
                        assertEquals(expectedDefault, column.defaultValueExpr(), where + " default");
                    } else {
                        assertNull(column.defaultValueExpr(), where + " must have no default");
                    }
                    assertedColumns++;
                }
            }
            assertEquals(44, assertedColumns, "every sandbox column asserted exactly once");
            // every table's PK is the single id column
            for (String name : SANDBOX_TABLES) {
                assertEquals(List.of("id"), table(model, name).primaryKeyColumns(), name + " PK");
            }
        }
    }

    private static void assertColumn(ColumnMeta column, JDBCType type, int size, int scale,
                                     boolean nullable, boolean autoIncrement) {
        assertEquals(type, column.sqlType(), column.name() + " sqlType");
        assertEquals(size, column.size(), column.name() + " size");
        assertEquals(scale, column.scale(), column.name() + " scale");
        assertEquals(nullable, column.nullable(), column.name() + " nullable");
        assertEquals(autoIncrement, column.autoIncrement(), column.name() + " autoIncrement");
    }

    // ------------------------------------------------------------------
    // AC-6: composite FK is ONE meta with ordered columns; self-ref; mirrored incomingFks
    // ------------------------------------------------------------------

    @Test
    void ac6CompositeForeignKeyIsSingleMetaWithOrderedColumns() throws Exception {
        try (Connection connection = connectWithSandbox()) {
            SchemaModel model = introspect(connection);
            TableMeta orderItems = table(model, "order_items");
            List<ForeignKeyMeta> composite = orderItems.outgoingFks().stream()
                    .filter(fk -> fk.constraintName().equals("fk_order_items_order_product"))
                    .toList();
            assertEquals(1, composite.size(), "composite FK must be exactly ONE ForeignKeyMeta");
            ForeignKeyMeta fk = composite.get(0);
            assertEquals(List.of("order_id", "product_id"), fk.sourceColumns(),
                    "source columns in KEY_SEQ order");
            assertEquals(List.of("id", "product_id"), fk.targetColumns(),
                    "target columns in KEY_SEQ order");
            assertEquals("orders", fk.targetTable().name());
            // the second, single-column FK to products stays separate
            assertTrue(orderItems.outgoingFks().stream()
                    .anyMatch(f -> f.constraintName().equals("fk_order_items_product")
                            && f.sourceColumns().equals(List.of("product_id"))
                            && f.targetTable().name().equals("products")));
            assertEquals(2, orderItems.outgoingFks().size());
        }
    }

    @Test
    void ac6SelfReferenceAndMirroredIncomingFks() throws Exception {
        try (Connection connection = connectWithSandbox()) {
            SchemaModel model = introspect(connection);
            TableMeta employees = table(model, "employees");
            ForeignKeyMeta selfRef = employees.outgoingFks().stream()
                    .filter(fk -> fk.constraintName().equals("fk_employees_manager"))
                    .findFirst().orElseThrow();
            assertEquals(employees.ref(), selfRef.targetTable(), "self-ref points to employees");
            assertEquals(List.of("manager_id"), selfRef.sourceColumns());
            assertTrue(employees.incomingFks().contains(selfRef), "self-ref mirrored into incomingFks");

            // every outgoing FK appears in the target's incomingFks (same instance)
            int totalFks = 0;
            for (TableMeta source : model.tables().values()) {
                for (ForeignKeyMeta fk : source.outgoingFks()) {
                    totalFks++;
                    TableMeta target = model.get(fk.targetTable());
                    assertNotNull(target, "FK target must be in the model: " + fk.targetTable());
                    assertTrue(target.incomingFks().contains(fk),
                            "incomingFks of " + target.ref().name() + " must mirror " + fk.constraintName());
                    // FK invariant (lesson №8): non-empty, equal sizes — validated by the introspector
                    assertFalse(fk.sourceColumns().isEmpty());
                    assertEquals(fk.sourceColumns().size(), fk.targetColumns().size());
                }
            }
            int totalIncoming = model.tables().values().stream()
                    .mapToInt(t -> t.incomingFks().size()).sum();
            assertEquals(totalFks, totalIncoming, "incoming/outgoing FK counts must match");
            // sandbox FKs: products 1, orders 2, order_items 2, employees 1, nullable cycle 2, required cycle 2
            assertEquals(10, totalFks);
        }
    }

    // ------------------------------------------------------------------
    // AC-7: CHECK attribution; NOT NULL checks excluded
    // ------------------------------------------------------------------

    @Test
    void ac7ChecksAttributedToColumnsAndNoNotNullChecks() throws Exception {
        try (Connection connection = connectWithSandbox()) {
            SchemaModel model = introspect(connection);

            CheckConstraint ageCheck = singleCheck(table(model, "customers").columnByName("age"));
            assertEquals("chk_customers_age", ageCheck.name());
            assertTrue(ageCheck.rawExpression().contains("age")
                    && ageCheck.rawExpression().contains("18"), ageCheck.rawExpression());

            CheckConstraint statusCheck = singleCheck(table(model, "orders").columnByName("status"));
            assertEquals("chk_orders_status", statusCheck.name());
            assertTrue(statusCheck.rawExpression().contains("NEW")
                    && statusCheck.rawExpression().contains("DONE"), statusCheck.rawExpression());

            // BETWEEN checks (PG normalizes to AND / keeps BETWEEN) also attributed
            assertEquals("chk_order_items_quantity",
                    singleCheck(table(model, "order_items").columnByName("quantity")).name());
            assertEquals("chk_profiles_score",
                    singleCheck(table(model, "profiles").columnByName("score")).name());
            assertEquals("chk_products_price",
                    singleCheck(table(model, "products").columnByName("price")).name());

            // NOT NULL checks (contype='n') never appear; exactly the 5 sandbox CHECKs in total
            int totalChecks = 0;
            for (TableMeta t : model.tables().values()) {
                for (ColumnMeta column : t.columns()) {
                    for (CheckConstraint check : column.checks()) {
                        totalChecks++;
                        assertFalse(check.rawExpression().toUpperCase().contains("IS NOT NULL"),
                                "NOT NULL check leaked into checks: " + check);
                    }
                }
            }
            assertEquals(5, totalChecks, "all 5 sandbox CHECKs attributed, nothing else");
        }
    }

    private static CheckConstraint singleCheck(ColumnMeta column) {
        assertEquals(1, column.checks().size(),
                "expected exactly one CHECK on " + column.name() + ", got: " + column.checks());
        return column.checks().get(0);
    }

    // ------------------------------------------------------------------
    // Unique constraints (getIndexInfo, PK index excluded)
    // ------------------------------------------------------------------

    @Test
    void uniqueConstraintsExcludePrimaryKeyIndex() throws Exception {
        try (Connection connection = connectWithSandbox()) {
            SchemaModel model = introspect(connection);
            Map<String, List<String>> customersUniques = table(model, "customers").uniqueConstraints()
                    .stream().collect(Collectors.toMap(UniqueConstraintMeta::name, UniqueConstraintMeta::columns));
            assertEquals(List.of("email"), customersUniques.get("uq_customers_email"));
            assertEquals(1, customersUniques.size(), "PK index must be excluded");

            Map<String, List<String>> ordersUniques = table(model, "orders").uniqueConstraints()
                    .stream().collect(Collectors.toMap(UniqueConstraintMeta::name, UniqueConstraintMeta::columns));
            assertEquals(List.of("id", "product_id"), ordersUniques.get("uq_orders_id_product"),
                    "composite UNIQUE columns in ordinal order");

            Map<String, List<String>> profilesUniques = table(model, "profiles").uniqueConstraints()
                    .stream().collect(Collectors.toMap(UniqueConstraintMeta::name, UniqueConstraintMeta::columns));
            assertEquals(List.of("user_id", "tenant_id"), profilesUniques.get("uq_profiles_user_tenant"));

            // tables with only a PK have no unique constraints
            assertTrue(table(model, "employees").uniqueConstraints().isEmpty());
            assertTrue(table(model, "order_items").uniqueConstraints().isEmpty());
        }
    }

    // ------------------------------------------------------------------
    // AC-8: GenericDialect fallback on a real connection — empty CHECKs, no failure
    // ------------------------------------------------------------------

    @Test
    void ac8GenericDialectProducesEmptyChecksOnRealDatabase() throws Exception {
        try (Connection connection = connectWithSandbox()) {
            // Empty registry: PostgreSQL is "unsupported" -> GenericDialect + NoOp reader (WARN).
            SchemaModel model = new JdbcSchemaIntrospector(new DialectRegistry(List.of()))
                    .introspect(connection, connection.getSchema());
            assertEquals(SANDBOX_TABLES,
                    model.tables().keySet().stream().map(TableRef::name).collect(Collectors.toSet()));
            for (TableMeta t : model.tables().values()) {
                for (ColumnMeta column : t.columns()) {
                    assertTrue(column.checks().isEmpty(),
                            "GenericDialect must not read CHECKs: " + t.ref().name() + "." + column.name());
                }
                // the rest of introspection still works
                assertFalse(t.columns().isEmpty());
            }
        }
    }
}
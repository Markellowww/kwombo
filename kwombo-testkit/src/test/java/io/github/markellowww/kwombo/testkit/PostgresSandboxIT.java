package io.github.markellowww.kwombo.testkit;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AC-2 (plan §7 IT-0): the PostgreSQL sandbox DDL applies to a fresh Testcontainers
 * PostgreSQL database without errors. Additionally verifies via JDBC metadata and
 * live constraint violations that the schema really provides everything plan §6
 * requires (composite FK, self-ref, nullable/non-nullable cycles, composite UNIQUE,
 * CHECK >= / IN / BETWEEN, auto-increment PKs, DEFAULT columns).
 *
 * <p>Requires Docker — tagged {@code integration}, excluded from {@code build},
 * run via {@code gradlew integrationTest}.
 *
 * <p>Connects through {@link PGSimpleDataSource} fed with the container's plain
 * host/port/db: the Testcontainers JDBC URL scheme ({@code jdbc:tc:postgresql:...})
 * requires the {@code testcontainers-jdbc} driver module, which is intentionally
 * NOT on the classpath.
 *
 * <p>Each test applies the DDL into its OWN fresh schema (random name, search_path)
 * so tests are order-independent and share no state. Constraint names are
 * schema-scoped in PostgreSQL, so the same DDL works in every schema.
 */
@Tag("integration")
@Testcontainers
class PostgresSandboxIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("postgres:16-alpine"));

    /** Opens a connection to a fresh empty schema; caller closes it (schema dies with the container). */
    private static Connection connectToFreshSchema() throws SQLException {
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
        return connection;
    }

    /** Applies the sandbox DDL statement-by-statement (scripts are plain SQL, ';' separators). */
    private static void applyDdl(Connection connection) throws SQLException {
        // Strip comment lines BEFORE splitting on ';': comment lines may contain ';'
        // (e.g. "... products; order_items ..."), which would otherwise cut a comment
        // in half and glue its tail to the next statement.
        String ddl = stripComments(SandboxScripts.load("postgres"));
        try (Statement statement = connection.createStatement()) {
            for (String sql : ddl.split(";")) {
                String trimmed = sql.trim();
                if (!trimmed.isBlank()) {
                    statement.execute(trimmed);
                }
            }
        }
    }

    /**
     * Removes full-line {@code --} comments. The sandbox scripts guarantee '--'
     * appears only at line starts (no string literals containing '--').
     */
    private static String stripComments(String sql) {
        StringBuilder result = new StringBuilder();
        for (String line : sql.split("\n")) {
            if (!line.stripLeading().startsWith("--")) {
                result.append(line).append('\n');
            }
        }
        return result.toString().trim();
    }

    private static String currentSchema(Connection connection) throws SQLException {
        return queryString(connection, "SELECT current_schema()");
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            assertTrue(rs.next(), "no result row for: " + sql);
            return rs.getLong(1);
        }
    }

    private static String queryString(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            assertTrue(rs.next(), "no result row for: " + sql);
            return rs.getString(1);
        }
    }

    /** SQLSTATE 23xxx = integrity constraint violation (CHECK / UNIQUE / FK / NOT NULL). */
    private static void assertConstraintViolation(Connection connection, String sql) {
        SQLException ex = assertThrows(SQLException.class, () -> execute(connection, sql),
                "expected constraint violation for: " + sql);
        assertTrue(ex.getSQLState() != null && ex.getSQLState().startsWith("23"),
                "expected SQLSTATE 23xxx, got " + ex.getSQLState() + " for: " + sql);
    }

    // ------------------------------------------------------------------
    // AC-2: DDL applies without errors, all §6 tables exist
    // ------------------------------------------------------------------

    @Test
    void sandboxDdlAppliesWithoutErrorsAndCreatesAllTables() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            applyDdl(connection);
            String schema = currentSchema(connection);
            Set<String> tables = new HashSet<>();
            try (ResultSet rs = connection.getMetaData().getTables(null, schema, "%", new String[]{"TABLE"})) {
                while (rs.next()) {
                    tables.add(rs.getString("TABLE_NAME"));
                }
            }
            assertTrue(tables.containsAll(List.of(
                            "categories", "products", "customers", "orders", "order_items", "employees",
                            "cycle_a_nullable", "cycle_b_nullable", "cycle_a_required", "cycle_b_required",
                            "profiles")),
                    "missing sandbox tables, found: " + tables);
        }
    }

    // ------------------------------------------------------------------
    // Schema shape per plan §6, asserted via JDBC metadata (behavior of the DDL)
    // ------------------------------------------------------------------

    @Test
    void compositeForeignKeyHasBothColumnsInOrder() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            applyDdl(connection);
            DatabaseMetaData md = connection.getMetaData();
            String schema = currentSchema(connection);
            List<String> fkColumns = new ArrayList<>();
            List<String> pkColumns = new ArrayList<>();
            try (ResultSet rs = md.getImportedKeys(null, schema, "order_items")) {
                while (rs.next()) {
                    if ("fk_order_items_order_product".equals(rs.getString("FK_NAME"))) {
                        assertEquals("orders", rs.getString("PKTABLE_NAME"));
                        int keySeq = rs.getInt("KEY_SEQ");
                        while (fkColumns.size() < keySeq) {
                            fkColumns.add(null);
                            pkColumns.add(null);
                        }
                        fkColumns.set(keySeq - 1, rs.getString("FKCOLUMN_NAME"));
                        pkColumns.set(keySeq - 1, rs.getString("PKCOLUMN_NAME"));
                    }
                }
            }
            assertEquals(List.of("order_id", "product_id"), fkColumns, "composite FK source columns");
            assertEquals(List.of("id", "product_id"), pkColumns, "composite FK target columns");
        }
    }

    @Test
    void employeesSelfReferenceIsNullable() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            applyDdl(connection);
            String schema = currentSchema(connection);
            boolean found = false;
            try (ResultSet rs = connection.getMetaData().getImportedKeys(null, schema, "employees")) {
                while (rs.next()) {
                    if ("fk_employees_manager".equals(rs.getString("FK_NAME"))) {
                        assertEquals("employees", rs.getString("PKTABLE_NAME"), "self-reference target");
                        assertEquals("manager_id", rs.getString("FKCOLUMN_NAME"));
                        found = true;
                    }
                }
            }
            assertTrue(found, "fk_employees_manager not found");
            try (ResultSet rs = connection.getMetaData().getColumns(null, schema, "employees", "manager_id")) {
                assertTrue(rs.next());
                assertEquals(DatabaseMetaData.columnNullable, rs.getInt("NULLABLE"),
                        "manager_id must be nullable (self-ref insert-with-NULL strategy)");
            }
            // behavior: NULL manager allowed, dangling manager rejected
            execute(connection, "INSERT INTO employees (full_name, manager_id) VALUES ('root', NULL)");
            assertConstraintViolation(connection,
                    "INSERT INTO employees (full_name, manager_id) VALUES ('bad', 999999)");
        }
    }

    @Test
    void cyclePairsHaveExpectedNullabilityAndDeferrability() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            applyDdl(connection);
            // nullable pair: both FK columns nullable
            assertEquals("YES", queryString(connection,
                    "SELECT is_nullable FROM information_schema.columns "
                            + "WHERE table_schema = current_schema() "
                            + "AND table_name = 'cycle_a_nullable' AND column_name = 'b_id'"));
            assertEquals("YES", queryString(connection,
                    "SELECT is_nullable FROM information_schema.columns "
                            + "WHERE table_schema = current_schema() "
                            + "AND table_name = 'cycle_b_nullable' AND column_name = 'a_id'"));
            // required pair: both FK columns NOT NULL and DEFERRABLE (wrapInDeferredTransaction opt-in)
            assertEquals("NO", queryString(connection,
                    "SELECT is_nullable FROM information_schema.columns "
                            + "WHERE table_schema = current_schema() "
                            + "AND table_name = 'cycle_a_required' AND column_name = 'b_id'"));
            assertEquals("NO", queryString(connection,
                    "SELECT is_nullable FROM information_schema.columns "
                            + "WHERE table_schema = current_schema() "
                            + "AND table_name = 'cycle_b_required' AND column_name = 'a_id'"));
            assertEquals(2, queryLong(connection,
                    "SELECT count(*) FROM pg_constraint c "
                            + "JOIN pg_namespace n ON n.oid = c.connamespace "
                            + "WHERE n.nspname = current_schema() AND c.contype = 'f' AND c.condeferrable "
                            + "AND c.conname IN ('fk_cycle_a_required_b', 'fk_cycle_b_required_a')"),
                    "both required-cycle FKs must be DEFERRABLE");
        }
    }

    // ------------------------------------------------------------------
    // Constraint behavior: UNIQUE (single + composite), CHECK >= / IN / BETWEEN
    // ------------------------------------------------------------------

    @Test
    void uniqueConstraintsRejectDuplicates() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            applyDdl(connection);
            execute(connection, "INSERT INTO customers (email, first_name, last_name, age) "
                    + "VALUES ('a@example.com', 'A', 'A', 30)");
            // single-column UNIQUE(email)
            assertConstraintViolation(connection, "INSERT INTO customers (email, first_name, last_name, age) "
                    + "VALUES ('a@example.com', 'B', 'B', 30)");
            // composite UNIQUE(user_id, tenant_id) on profiles
            execute(connection, "INSERT INTO profiles (user_id, tenant_id, nickname) VALUES (1, 1, 'n1')");
            assertConstraintViolation(connection,
                    "INSERT INTO profiles (user_id, tenant_id, nickname) VALUES (1, 1, 'n2')");
            // same user in another tenant is allowed (composite, not per-column)
            execute(connection, "INSERT INTO profiles (user_id, tenant_id, nickname) VALUES (1, 2, 'n3')");
            assertEquals(2, queryLong(connection, "SELECT count(*) FROM profiles"));
        }
    }

    @Test
    void checkConstraintsRejectInvalidValues() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            applyDdl(connection);
            // CHECK age >= 18: 17 rejected, boundary 18 accepted
            assertConstraintViolation(connection, "INSERT INTO customers (email, first_name, last_name, age) "
                    + "VALUES ('young@example.com', 'Y', 'Y', 17)");
            execute(connection, "INSERT INTO customers (email, first_name, last_name, age) "
                    + "VALUES ('adult@example.com', 'A', 'A', 18)");
            long customerId = queryLong(connection,
                    "SELECT id FROM customers WHERE email = 'adult@example.com'");
            execute(connection, "INSERT INTO categories (name) VALUES ('c1')");
            long categoryId = queryLong(connection, "SELECT id FROM categories WHERE name = 'c1'");
            execute(connection, "INSERT INTO products (category_id, name) VALUES (" + categoryId + ", 'p1')");
            long productId = queryLong(connection, "SELECT id FROM products WHERE name = 'p1'");
            // CHECK status IN ('NEW','DONE'): unknown value rejected
            assertConstraintViolation(connection, "INSERT INTO orders (customer_id, product_id, status) "
                    + "VALUES (" + customerId + ", " + productId + ", 'CANCELLED')");
            // DEFAULT status = 'NEW'
            execute(connection, "INSERT INTO orders (customer_id, product_id) "
                    + "VALUES (" + customerId + ", " + productId + ")");
            assertEquals("NEW", queryString(connection, "SELECT status FROM orders"));
            long orderId = queryLong(connection, "SELECT id FROM orders");
            // CHECK quantity BETWEEN 1 AND 100: 0 and 101 rejected, boundaries 1 and 100 accepted
            assertConstraintViolation(connection, "INSERT INTO order_items (order_id, product_id, quantity) "
                    + "VALUES (" + orderId + ", " + productId + ", 0)");
            assertConstraintViolation(connection, "INSERT INTO order_items (order_id, product_id, quantity) "
                    + "VALUES (" + orderId + ", " + productId + ", 101)");
            execute(connection, "INSERT INTO order_items (order_id, product_id, quantity) "
                    + "VALUES (" + orderId + ", " + productId + ", 1)");
            execute(connection, "INSERT INTO order_items (order_id, product_id, quantity) "
                    + "VALUES (" + orderId + ", " + productId + ", 100)");
            // CHECK score BETWEEN 0 AND 100 on profiles
            assertConstraintViolation(connection,
                    "INSERT INTO profiles (user_id, tenant_id, nickname, score) VALUES (9, 9, 'bad', 101)");
        }
    }

    @Test
    void compositeForeignKeyRejectsMismatchedParentRow() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            applyDdl(connection);
            execute(connection, "INSERT INTO customers (email, first_name, last_name, age) "
                    + "VALUES ('c@example.com', 'C', 'C', 40)");
            long customerId = queryLong(connection, "SELECT id FROM customers");
            execute(connection, "INSERT INTO categories (name) VALUES ('cat')");
            long categoryId = queryLong(connection, "SELECT id FROM categories");
            execute(connection, "INSERT INTO products (category_id, name) VALUES (" + categoryId + ", 'p1')");
            execute(connection, "INSERT INTO products (category_id, name) VALUES (" + categoryId + ", 'p2')");
            long p1 = queryLong(connection, "SELECT id FROM products WHERE name = 'p1'");
            long p2 = queryLong(connection, "SELECT id FROM products WHERE name = 'p2'");
            execute(connection, "INSERT INTO orders (customer_id, product_id) VALUES (" + customerId + ", " + p1 + ")");
            long orderId = queryLong(connection, "SELECT id FROM orders");
            // valid: (order_id, p1) exists in orders(id, product_id)
            execute(connection, "INSERT INTO order_items (order_id, product_id) VALUES (" + orderId + ", " + p1 + ")");
            // invalid: order exists, product exists, but the PAIR (order_id, p2) does not —
            // a single-column FK would wrongly accept this
            assertConstraintViolation(connection,
                    "INSERT INTO order_items (order_id, product_id) VALUES (" + orderId + ", " + p2 + ")");
        }
    }

    // ------------------------------------------------------------------
    // Auto-increment PKs and DEFAULT columns
    // ------------------------------------------------------------------

    @Test
    void autoIncrementPksGenerateDistinctIds() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            applyDdl(connection);
            String schema = currentSchema(connection);
            // metadata: PK columns are auto-increment
            for (String table : List.of("categories", "products", "customers", "orders",
                    "order_items", "employees", "profiles")) {
                try (ResultSet rs = connection.getMetaData().getColumns(null, schema, table, "id")) {
                    assertTrue(rs.next(), table + ".id not found");
                    assertEquals("YES", rs.getString("IS_AUTOINCREMENT"), table + ".id must be auto-increment");
                }
            }
            // behavior: two inserts without explicit PK get distinct generated ids
            execute(connection, "INSERT INTO categories (name) VALUES ('auto1')");
            execute(connection, "INSERT INTO categories (name) VALUES ('auto2')");
            assertEquals(2, queryLong(connection, "SELECT count(DISTINCT id) FROM categories"));
        }
    }

    @Test
    void defaultColumnsAreAppliedOnInsert() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            applyDdl(connection);
            execute(connection, "INSERT INTO categories (name) VALUES ('defcat')");
            assertEquals(1, queryLong(connection,
                    "SELECT count(*) FROM categories WHERE created_at IS NOT NULL"),
                    "categories.created_at DEFAULT CURRENT_TIMESTAMP");
            long categoryId = queryLong(connection, "SELECT id FROM categories WHERE name = 'defcat'");
            execute(connection, "INSERT INTO products (category_id, name) VALUES (" + categoryId + ", 'defprod')");
            assertEquals(1, queryLong(connection,
                    "SELECT count(*) FROM products WHERE price = 0.00 AND active = TRUE"),
                    "products.price DEFAULT 0.00 / active DEFAULT TRUE");
            execute(connection, "INSERT INTO profiles (user_id, tenant_id, nickname) VALUES (7, 7, 'defprof')");
            assertEquals(1, queryLong(connection, "SELECT count(*) FROM profiles WHERE score = 0"),
                    "profiles.score DEFAULT 0");
        }
    }

    // ------------------------------------------------------------------
    // Deferred required cycle: DEFERRABLE opt-in actually works on PG
    // ------------------------------------------------------------------

    @Test
    void requiredCycleIsInsertableOnlyInsideDeferredTransaction() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            applyDdl(connection);
            // outside deferred mode the NOT NULL cycle cannot be filled
            assertConstraintViolation(connection,
                    "INSERT INTO cycle_a_required (id, name, b_id) VALUES (1, 'a', 1)");
            // with SET CONSTRAINTS ALL DEFERRED both rows commit together
            connection.setAutoCommit(false);
            try {
                execute(connection, "SET CONSTRAINTS ALL DEFERRED");
                execute(connection, "INSERT INTO cycle_a_required (id, name, b_id) VALUES (1, 'a', 1)");
                execute(connection, "INSERT INTO cycle_b_required (id, name, a_id) VALUES (1, 'b', 1)");
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(true);
            }
            assertEquals(1, queryLong(connection, "SELECT count(*) FROM cycle_a_required"));
            assertEquals(1, queryLong(connection, "SELECT count(*) FROM cycle_b_required"));
        }
    }
}
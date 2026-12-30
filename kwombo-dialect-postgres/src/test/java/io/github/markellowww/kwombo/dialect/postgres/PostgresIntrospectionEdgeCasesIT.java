package io.github.markellowww.kwombo.dialect.postgres;

import io.github.markellowww.kwombo.core.introspection.JdbcSchemaIntrospector;
import io.github.markellowww.kwombo.model.CheckConstraint;
import io.github.markellowww.kwombo.model.ColumnMeta;
import io.github.markellowww.kwombo.model.ForeignKeyMeta;
import io.github.markellowww.kwombo.model.SchemaModel;
import io.github.markellowww.kwombo.model.TableMeta;
import io.github.markellowww.kwombo.model.TableRef;
import io.github.markellowww.kwombo.model.UniqueConstraintMeta;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tester additions to IT-2 (beyond PostgresIntrospectionIT): boundary shapes the
 * sandbox DDL does not contain — table without PK, table without FKs, TWO named FKs
 * to the SAME target table, DEFAULT expressions, VIEW exclusion, complex/multi-column
 * CHECK not attributed (WARN path), CHECK reader schema isolation (§4.2 fix),
 * mirrored incomingFks content for a shared target, concurrent introspection of the
 * same schema on separate connections.
 *
 * <p>Requires Docker — tagged {@code integration}. Each test owns a fresh random
 * schema; no shared state, no ordering assumptions, no Thread.sleep.
 */
@Tag("integration")
@Testcontainers
class PostgresIntrospectionEdgeCasesIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("postgres:16-alpine"));

    /** Connection with a fresh empty schema set as search_path; caller closes it. */
    private static Connection connectToFreshSchema() throws SQLException {
        Connection connection = openConnection();
        String schema = freshSchema(connection);
        execute(connection, "SET search_path TO " + schema);
        return connection;
    }

    private static Connection openConnection() throws SQLException {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setServerNames(new String[]{POSTGRES.getHost()});
        ds.setPortNumbers(new int[]{POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)});
        ds.setDatabaseName(POSTGRES.getDatabaseName());
        ds.setUser(POSTGRES.getUsername());
        ds.setPassword(POSTGRES.getPassword());
        return ds.getConnection();
    }

    private static String freshSchema(Connection connection) throws SQLException {
        String schema = "edge_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        execute(connection, "CREATE SCHEMA " + schema);
        return schema;
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static SchemaModel introspect(Connection connection) throws SQLException {
        return new JdbcSchemaIntrospector().introspect(connection, connection.getSchema());
    }

    // ------------------------------------------------------------------
    // Table without PK / without FKs / DEFAULT expression / VIEW exclusion
    // ------------------------------------------------------------------

    @Test
    void tableWithoutPrimaryKeyAndWithoutFksIsIntrospected() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            execute(connection, "CREATE TABLE loose_log (payload TEXT, created_at TIMESTAMP DEFAULT now())");
            SchemaModel model = introspect(connection);
            TableMeta meta = model.get(new TableRef(connection.getSchema(), "loose_log"));
            assertNotNull(meta);
            assertTrue(meta.primaryKeyColumns().isEmpty(), "no PK -> empty list");
            assertTrue(meta.outgoingFks().isEmpty(), "no FKs -> empty lists");
            assertTrue(meta.incomingFks().isEmpty());
            assertTrue(meta.uniqueConstraints().isEmpty());
            assertEquals(2, meta.columns().size());
            // DEFAULT expression (function call) is exposed verbatim
            assertEquals("now()", meta.columnByName("created_at").defaultValueExpr());
            assertTrue(meta.columnByName("payload").nullable());
        }
    }

    @Test
    void viewIsNotReturnedAsTable() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            execute(connection, "CREATE TABLE base_t (id BIGSERIAL PRIMARY KEY, val INTEGER)");
            execute(connection, "CREATE VIEW v_base AS SELECT id, val FROM base_t");
            SchemaModel model = introspect(connection);
            assertEquals(List.of("base_t"),
                    model.tables().keySet().stream().map(TableRef::name).sorted().toList(),
                    "getTables must request TABLE only — the VIEW must not leak in");
        }
    }

    // ------------------------------------------------------------------
    // Two FKs to the SAME target table stay two separate ForeignKeyMeta
    // ------------------------------------------------------------------

    @Test
    void twoNamedFksToSameTargetStaySeparateAndMirrorIntoIncoming() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            execute(connection, "CREATE TABLE person (id BIGSERIAL PRIMARY KEY, name VARCHAR(50) NOT NULL)");
            execute(connection, "CREATE TABLE message ("
                    + "id BIGSERIAL PRIMARY KEY, "
                    + "sender_id BIGINT NOT NULL, "
                    + "recipient_id BIGINT NOT NULL, "
                    + "CONSTRAINT fk_message_sender FOREIGN KEY (sender_id) REFERENCES person (id), "
                    + "CONSTRAINT fk_message_recipient FOREIGN KEY (recipient_id) REFERENCES person (id))");
            SchemaModel model = introspect(connection);
            String schema = connection.getSchema();
            TableMeta message = model.get(new TableRef(schema, "message"));
            assertEquals(2, message.outgoingFks().size(), "two FKs, not merged");
            ForeignKeyMeta sender = message.outgoingFks().stream()
                    .filter(fk -> fk.constraintName().equals("fk_message_sender"))
                    .findFirst().orElseThrow();
            ForeignKeyMeta recipient = message.outgoingFks().stream()
                    .filter(fk -> fk.constraintName().equals("fk_message_recipient"))
                    .findFirst().orElseThrow();
            assertEquals(List.of("sender_id"), sender.sourceColumns());
            assertEquals(List.of("recipient_id"), recipient.sourceColumns());
            assertEquals(new TableRef(schema, "person"), sender.targetTable());
            assertEquals(new TableRef(schema, "person"), recipient.targetTable());

            TableMeta person = model.get(new TableRef(schema, "person"));
            assertEquals(2, person.incomingFks().size(), "both FKs mirrored into the shared target");
            assertTrue(person.incomingFks().contains(sender));
            assertTrue(person.incomingFks().contains(recipient));
            assertTrue(person.outgoingFks().isEmpty());
        }
    }

    // ------------------------------------------------------------------
    // UNIQUE composite distinct from PK; non-unique index ignored
    // ------------------------------------------------------------------

    @Test
    void compositeUniqueDifferentFromPkIsKeptAndNonUniqueIndexIgnored() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            execute(connection, "CREATE TABLE membership ("
                    + "id BIGSERIAL PRIMARY KEY, "
                    + "user_id BIGINT NOT NULL, "
                    + "group_id BIGINT NOT NULL, "
                    + "CONSTRAINT uq_membership_user_group UNIQUE (user_id, group_id))");
            execute(connection, "CREATE INDEX idx_membership_group ON membership (group_id)");
            SchemaModel model = introspect(connection);
            TableMeta meta = model.get(new TableRef(connection.getSchema(), "membership"));
            assertEquals(List.of("id"), meta.primaryKeyColumns());
            assertEquals(1, meta.uniqueConstraints().size(), "PK index excluded, plain index ignored");
            UniqueConstraintMeta unique = meta.uniqueConstraints().get(0);
            assertEquals("uq_membership_user_group", unique.name());
            assertEquals(List.of("user_id", "group_id"), unique.columns());
        }
    }

    // ------------------------------------------------------------------
    // AC-7 boundaries: complex CHECK not attributed; NOT NULL absent; schema isolation
    // ------------------------------------------------------------------

    @Test
    void complexCheckIsNotAttributedAndSimpleOnesLandOnlyOnTheirColumns() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            execute(connection, "CREATE TABLE guarded ("
                    + "id BIGSERIAL PRIMARY KEY, "
                    + "age INTEGER NOT NULL, "
                    + "score INTEGER NOT NULL, "
                    + "status VARCHAR(10) NOT NULL, "
                    + "CONSTRAINT chk_guarded_age CHECK (age >= 18), "
                    + "CONSTRAINT chk_guarded_status CHECK (status IN ('NEW', 'DONE')), "
                    + "CONSTRAINT chk_guarded_complex CHECK (age >= 18 AND score > 0), "
                    + "CONSTRAINT chk_guarded_or CHECK (score > 100 OR age > 90))");
            SchemaModel model = introspect(connection);
            TableMeta meta = model.get(new TableRef(connection.getSchema(), "guarded"));

            List<CheckConstraint> ageChecks = meta.columnByName("age").checks();
            assertEquals(1, ageChecks.size(), "only the simple age CHECK lands on age: " + ageChecks);
            assertEquals("chk_guarded_age", ageChecks.get(0).name());

            List<CheckConstraint> statusChecks = meta.columnByName("status").checks();
            assertEquals(1, statusChecks.size());
            assertEquals("chk_guarded_status", statusChecks.get(0).name());

            assertTrue(meta.columnByName("score").checks().isEmpty(),
                    "multi-column and OR checks must NOT be attributed to score");
            assertTrue(meta.columnByName("id").checks().isEmpty(),
                    "NOT NULL of the PK must not appear as a CHECK");
            int total = meta.columns().stream().mapToInt(c -> c.checks().size()).sum();
            assertEquals(2, total, "complex checks are skipped entirely (WARN), not misattributed");
        }
    }

    @Test
    void checkReaderDoesNotLeakSameNamedTableFromAnotherSchema() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            String schema = connection.getSchema();
            String otherSchema = freshSchema(connection);
            execute(connection, "CREATE TABLE customers (id BIGSERIAL PRIMARY KEY, age INTEGER NOT NULL, "
                    + "CONSTRAINT chk_customers_age CHECK (age >= 18))");
            execute(connection, "CREATE TABLE " + otherSchema + ".customers ("
                    + "id BIGSERIAL PRIMARY KEY, age INTEGER NOT NULL, "
                    + "CONSTRAINT chk_customers_age_other CHECK (age >= 99))");

            SchemaModel model = introspect(connection);
            List<CheckConstraint> checks =
                    model.get(new TableRef(schema, "customers")).columnByName("age").checks();
            assertEquals(1, checks.size(), "exactly own-schema CHECK, no leak: " + checks);
            assertEquals("chk_customers_age", checks.get(0).name());

            // introspecting the OTHER schema sees only its own CHECK
            SchemaModel otherModel = new JdbcSchemaIntrospector().introspect(connection, otherSchema);
            List<CheckConstraint> otherChecks =
                    otherModel.get(new TableRef(otherSchema, "customers")).columnByName("age").checks();
            assertEquals(1, otherChecks.size());
            assertEquals("chk_customers_age_other", otherChecks.get(0).name());
        }
    }

    // ------------------------------------------------------------------
    // Review F2 on live PG: multi-column BETWEEN / IN — not attributed, WARN logged
    // ------------------------------------------------------------------

    @Test
    void multiColumnBetweenAndInChecksAreNotAttributedAndWarnIsLogged() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            execute(connection, "CREATE TABLE priced ("
                    + "id BIGSERIAL PRIMARY KEY, "
                    + "price NUMERIC(10,2) NOT NULL, "
                    + "min_price NUMERIC(10,2) NOT NULL, "
                    + "max_price NUMERIC(10,2) NOT NULL, "
                    + "status VARCHAR(10) NOT NULL, "
                    + "a_status VARCHAR(10) NOT NULL, "
                    + "b_status VARCHAR(10) NOT NULL, "
                    + "CONSTRAINT chk_priced_range CHECK (price BETWEEN min_price AND max_price), "
                    + "CONSTRAINT chk_priced_status_cols CHECK (status IN (a_status, b_status)))");

            // slf4j-simple default output choice reads System.err dynamically — capture the WARN.
            java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
            java.io.PrintStream originalErr = System.err;
            SchemaModel model;
            System.setErr(new java.io.PrintStream(captured, true, java.nio.charset.StandardCharsets.UTF_8));
            try {
                model = introspect(connection);
            } finally {
                System.setErr(originalErr);
            }

            TableMeta meta = model.get(new TableRef(connection.getSchema(), "priced"));
            for (ColumnMeta column : meta.columns()) {
                assertTrue(column.checks().isEmpty(),
                        "multi-column CHECK must not be attributed to " + column.name()
                                + ": " + column.checks());
            }
            String log = captured.toString(java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(log.contains("not attributed") && log.contains("chk_priced_range"),
                    "WARN about unattributed chk_priced_range expected, got: " + log);
            assertTrue(log.contains("chk_priced_status_cols"),
                    "WARN about unattributed chk_priced_status_cols expected, got: " + log);
        }
    }

    // ------------------------------------------------------------------
    // Review F1 on live PG: '_' in table names is a LIKE wildcard — columns must not mix
    // ------------------------------------------------------------------

    @Test
    void underscoreTableNamesDoNotMixColumnsOnRealPostgres() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            execute(connection, "CREATE TABLE order_items ("
                    + "order_id BIGINT NOT NULL, quantity INTEGER NOT NULL)");
            // quoted: PG folds unquoted identifiers to lower case — we need a literal 'X' collision
            execute(connection, "CREATE TABLE \"orderXitems\" ("
                    + "other_col VARCHAR(10), amount NUMERIC(8,2))");
            SchemaModel model = introspect(connection);
            String schema = connection.getSchema();
            assertEquals(List.of("order_id", "quantity"),
                    model.get(new TableRef(schema, "order_items")).columns().stream()
                            .map(ColumnMeta::name).toList(),
                    "orderXitems columns must NOT leak into order_items (LIKE '_')");
            assertEquals(List.of("amount", "other_col"),
                    model.get(new TableRef(schema, "orderXitems")).columns().stream()
                            .map(ColumnMeta::name).toList(),
                    "order_items columns must NOT leak into orderXitems");
        }
    }

    // ------------------------------------------------------------------
    // Review F1 on live PG: '%' and the escape char in names are LIKE metachars too
    // ------------------------------------------------------------------

    @Test
    void percentAndEscapeCharTableNamesDoNotMixColumnsOnRealPostgres() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            // quoted: names keep the literal '%' / '\' characters
            execute(connection, "CREATE TABLE \"rate%limit\" (own_col INTEGER NOT NULL)");
            execute(connection, "CREATE TABLE \"rateXlimit\" (foreign_col VARCHAR(10))");
            execute(connection, "CREATE TABLE \"a\\b\" (bs_col INTEGER NOT NULL)");
            execute(connection, "CREATE TABLE ab (plain_col VARCHAR(10))");
            SchemaModel model = introspect(connection);
            String schema = connection.getSchema();
            assertEquals(List.of("own_col"),
                    model.get(new TableRef(schema, "rate%limit")).columns().stream()
                            .map(ColumnMeta::name).toList(),
                    "'%' in the table name must match literally, not as a LIKE wildcard");
            assertEquals(List.of("foreign_col"),
                    model.get(new TableRef(schema, "rateXlimit")).columns().stream()
                            .map(ColumnMeta::name).toList());
            assertEquals(List.of("bs_col"),
                    model.get(new TableRef(schema, "a\\b")).columns().stream()
                            .map(ColumnMeta::name).toList(),
                    "the LIKE escape char inside the name must be escaped itself");
            assertEquals(List.of("plain_col"),
                    model.get(new TableRef(schema, "ab")).columns().stream()
                            .map(ColumnMeta::name).toList());
        }
    }

    // ------------------------------------------------------------------
    // Review F4 on live PG: column "checkout" — CHECK prefix stripped only at word boundary
    // ------------------------------------------------------------------

    @Test
    void checkoutColumnCheckIsAttributedOnRealPostgres() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            execute(connection, "CREATE TABLE payments ("
                    + "id BIGSERIAL PRIMARY KEY, "
                    + "checkout INTEGER NOT NULL, "
                    + "CONSTRAINT chk_payments_checkout CHECK (checkout >= 0))");
            SchemaModel model = introspect(connection);
            TableMeta meta = model.get(new TableRef(connection.getSchema(), "payments"));
            List<CheckConstraint> checks = meta.columnByName("checkout").checks();
            assertEquals(1, checks.size(),
                    "CHECK (checkout >= 0) must land on checkout, not be mangled by prefix stripping");
            assertEquals("chk_payments_checkout", checks.get(0).name());
            assertTrue(meta.columnByName("id").checks().isEmpty());
        }
    }

    // ------------------------------------------------------------------
    // Review F5 on live PG: "Age" and age coexist — each CHECK lands on its EXACT column
    // ------------------------------------------------------------------

    @Test
    void caseDistinctColumnsEachGetTheirOwnExactCheckOnRealPostgres() throws Exception {
        try (Connection connection = connectToFreshSchema()) {
            execute(connection, "CREATE TABLE people ("
                    + "id BIGSERIAL PRIMARY KEY, "
                    + "\"Age\" INTEGER NOT NULL, "
                    + "age INTEGER NOT NULL, "
                    + "CONSTRAINT chk_people_upper_age CHECK (\"Age\" >= 21), "
                    + "CONSTRAINT chk_people_lower_age CHECK (age >= 18))");
            SchemaModel model = introspect(connection);
            TableMeta meta = model.get(new TableRef(connection.getSchema(), "people"));
            List<CheckConstraint> upper = meta.columnByName("Age").checks();
            assertEquals(1, upper.size(), "exact match: \"Age\" check must land on Age: " + upper);
            assertEquals("chk_people_upper_age", upper.get(0).name());
            List<CheckConstraint> lower = meta.columnByName("age").checks();
            assertEquals(1, lower.size(), "exact match: age check must land on age: " + lower);
            assertEquals("chk_people_lower_age", lower.get(0).name());
        }
    }

    // ------------------------------------------------------------------
    // AC-6 mirror content on the sandbox-like shared target + concurrency
    // ------------------------------------------------------------------

    @Test
    void concurrentIntrospectionsOfSameSchemaProduceEqualModels() throws Exception {
        try (Connection setup = connectToFreshSchema()) {
            String schema = setup.getSchema();
            execute(setup, "CREATE TABLE parent (id BIGSERIAL PRIMARY KEY, name VARCHAR(50) NOT NULL)");
            execute(setup, "CREATE TABLE child ("
                    + "id BIGSERIAL PRIMARY KEY, "
                    + "parent_id BIGINT NOT NULL, "
                    + "other_parent_id BIGINT, "
                    + "CONSTRAINT fk_child_parent FOREIGN KEY (parent_id) REFERENCES parent (id), "
                    + "CONSTRAINT fk_child_other FOREIGN KEY (other_parent_id) REFERENCES parent (id), "
                    + "CONSTRAINT chk_child_parent CHECK (parent_id > 0))");

            int tasks = 4;
            ExecutorService pool = Executors.newFixedThreadPool(tasks);
            try {
                List<Callable<SchemaModel>> jobs = new ArrayList<>();
                for (int i = 0; i < tasks; i++) {
                    jobs.add(() -> {
                        try (Connection connection = openConnection()) {
                            execute(connection, "SET search_path TO " + schema);
                            return new JdbcSchemaIntrospector().introspect(connection, schema);
                        }
                    });
                }
                List<Future<SchemaModel>> futures = pool.invokeAll(jobs, 60, TimeUnit.SECONDS);
                SchemaModel first = futures.get(0).get();
                assertFalse(first.tables().isEmpty());
                for (Future<SchemaModel> future : futures) {
                    assertFalse(future.isCancelled(), "concurrent introspection timed out");
                    assertEquals(first, future.get(),
                            "parallel introspections must produce identical immutable models");
                }
                // sanity: mirror content survived concurrency
                TableMeta parent = first.get(new TableRef(schema, "parent"));
                assertEquals(2, parent.incomingFks().size());
                ColumnMeta parentId = first.get(new TableRef(schema, "child")).columnByName("parent_id");
                assertEquals(1, parentId.checks().size());
            } finally {
                pool.shutdownNow();
            }
        }
    }
}
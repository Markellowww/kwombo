package io.github.markellowww.kwombo.core.introspection;

import io.github.markellowww.kwombo.core.spi.CheckConstraintReader;
import io.github.markellowww.kwombo.core.spi.DialectRegistry;
import io.github.markellowww.kwombo.core.spi.SqlDialect;
import io.github.markellowww.kwombo.model.CheckConstraint;
import io.github.markellowww.kwombo.model.ColumnMeta;
import io.github.markellowww.kwombo.model.ForeignKeyMeta;
import io.github.markellowww.kwombo.model.SchemaModel;
import io.github.markellowww.kwombo.model.TableMeta;
import io.github.markellowww.kwombo.model.TableRef;
import io.github.markellowww.kwombo.model.UniqueConstraintMeta;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.JDBCType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests of JdbcSchemaIntrospector on an in-memory JDBC metadata fixture
 * (JDK dynamic proxies, same approach as DialectRegistryTest — no mocking library,
 * no database). Covers behavior the PostgreSQL integration tests cannot reach:
 * FK invariant violations (empty/mismatched column lists), null FK_NAME grouping
 * (plan R8), unknown JDBC type fallback, PK/KEY_SEQ ordering with scrambled driver
 * rows, VIEW exclusion, null-schema resolution and null guards.
 */
class JdbcSchemaIntrospectorTest {

    private static final String SCHEMA = "s";

    // ------------------------------------------------------------------
    // In-memory DatabaseMetaData fixture
    // ------------------------------------------------------------------

    /** Mutable fixture: tables and their metadata rows as the JDBC driver would return them. */
    private static final class Db {
        String productName = "FixtureDB";
        String defaultSchema = SCHEMA;
        /** LIKE escape string the "driver" declares; "" = escaping not supported. */
        String searchStringEscape = "\\";
        int getColumnsCalls;
        final Map<String, Map<String, Table>> schemas = new LinkedHashMap<>();

        Db() {
            schemas.put(SCHEMA, new LinkedHashMap<>());
        }

        Map<String, Table> tables() {
            return schemas.get(SCHEMA);
        }

        Table table(String name) {
            Table t = new Table(name);
            tables().put(name, t);
            return t;
        }

        /** Table in an explicitly named schema (LIKE-pattern collision fixtures, review F1). */
        Table table(String schema, String name) {
            Table t = new Table(name);
            schemas.computeIfAbsent(schema, k -> new LinkedHashMap<>()).put(name, t);
            return t;
        }
    }

    private static final class Table {
        final String name;
        String type = "TABLE";
        final List<Map<String, Object>> columns = new ArrayList<>();
        final List<Map<String, Object>> pkRows = new ArrayList<>();
        final List<Map<String, Object>> fkRows = new ArrayList<>();
        final List<Map<String, Object>> indexRows = new ArrayList<>();

        Table(String name) {
            this.name = name;
        }

        Table column(String name, int dataType, String typeName, int size, int scale,
                     boolean nullable, boolean autoIncrement, String defaultValue) {
            columns.add(row(
                    "COLUMN_NAME", name, "DATA_TYPE", dataType, "TYPE_NAME", typeName,
                    "COLUMN_SIZE", size, "DECIMAL_DIGITS", scale,
                    "NULLABLE", nullable ? DatabaseMetaData.columnNullable : DatabaseMetaData.columnNoNulls,
                    "IS_AUTOINCREMENT", autoIncrement ? "YES" : "NO",
                    "COLUMN_DEF", defaultValue));
            return this;
        }

        Table column(String name, JDBCType type) {
            return column(name, type.getVendorTypeNumber(), type.getName().toLowerCase(), 10, 0, true, false, null);
        }

        Table pk(int keySeq, String column) {
            pkRows.add(row("KEY_SEQ", keySeq, "COLUMN_NAME", column));
            return this;
        }

        /** One getImportedKeys row; fkName may be null (driver without FK names, plan R8). */
        Table fk(String fkName, int keySeq, String sourceColumn, String targetSchema,
                 String targetTable, String targetColumn) {
            fkRows.add(row(
                    "FK_NAME", fkName, "KEY_SEQ", keySeq,
                    "FKCOLUMN_NAME", sourceColumn, "PKCOLUMN_NAME", targetColumn,
                    "PKTABLE_SCHEM", targetSchema, "PKTABLE_NAME", targetTable));
            return this;
        }

        Table fk(String fkName, int keySeq, String sourceColumn, String targetTable, String targetColumn) {
            return fk(fkName, keySeq, sourceColumn, SCHEMA, targetTable, targetColumn);
        }

        Table uniqueIndex(String indexName, int ordinal, String column) {
            indexRows.add(row("TYPE", DatabaseMetaData.tableIndexOther, "INDEX_NAME", indexName,
                    "ORDINAL_POSITION", ordinal, "COLUMN_NAME", column));
            return this;
        }

        Table statisticRow() {
            indexRows.add(row("TYPE", DatabaseMetaData.tableIndexStatistic, "INDEX_NAME", null,
                    "ORDINAL_POSITION", 0, "COLUMN_NAME", null));
            return this;
        }
    }

    private static Map<String, Object> row(Object... keyValuePairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValuePairs.length; i += 2) {
            map.put((String) keyValuePairs[i], keyValuePairs[i + 1]);
        }
        return map;
    }

    private static ResultSet resultSet(List<Map<String, Object>> rows) {
        return (ResultSet) Proxy.newProxyInstance(
                JdbcSchemaIntrospectorTest.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                new java.lang.reflect.InvocationHandler() {
                    int index = -1;

                    @Override
                    public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) {
                        return switch (method.getName()) {
                            case "next" -> ++index < rows.size();
                            case "getString" -> rows.get(index).get((String) args[0]);
                            case "getInt" -> {
                                Object value = rows.get(index).get((String) args[0]);
                                yield value == null ? 0 : ((Number) value).intValue();
                            }
                            case "getShort" -> {
                                Object value = rows.get(index).get((String) args[0]);
                                yield value == null ? (short) 0 : ((Number) value).shortValue();
                            }
                            case "close" -> null;
                            case "toString" -> "ResultSet[" + rows.size() + " rows]";
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    }
                });
    }

    /**
     * LIKE-pattern matcher with JDBC search-string-escape semantics (review F1 fixture):
     * '_' matches any single char, '%' any sequence — unless escaped by the escape string.
     */
    private static boolean likeMatches(String value, String pattern, String escape) {
        return likeHere(value, 0, pattern, 0, escape);
    }

    private static boolean likeHere(String v, int vi, String p, int pi, String escape) {
        while (pi < p.length()) {
            if (!escape.isEmpty() && p.startsWith(escape, pi)) {
                int literalAt = pi + escape.length();
                if (literalAt >= p.length() || vi >= v.length() || v.charAt(vi) != p.charAt(literalAt)) {
                    return false;
                }
                vi++;
                pi = literalAt + 1;
            } else if (p.charAt(pi) == '%') {
                for (int skip = vi; skip <= v.length(); skip++) {
                    if (likeHere(v, skip, p, pi + 1, escape)) {
                        return true;
                    }
                }
                return false;
            } else if (p.charAt(pi) == '_') {
                if (vi >= v.length()) {
                    return false;
                }
                vi++;
                pi++;
            } else {
                if (vi >= v.length() || v.charAt(vi) != p.charAt(pi)) {
                    return false;
                }
                vi++;
                pi++;
            }
        }
        return vi == v.length();
    }

    /** Exact-name lookup for getPrimaryKeys/getImportedKeys/getIndexInfo (args[1]=schema, args[2]=table). */
    private static Table exactTable(Db db, Object[] args) {
        String schema = args[1] != null ? (String) args[1] : db.defaultSchema;
        return db.schemas.get(schema).get((String) args[2]);
    }

    private static Connection connection(Db db) {
        DatabaseMetaData metadata = (DatabaseMetaData) Proxy.newProxyInstance(
                JdbcSchemaIntrospectorTest.class.getClassLoader(),
                new Class<?>[]{DatabaseMetaData.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getDatabaseProductName" -> db.productName;
                    case "getSearchStringEscape" -> db.searchStringEscape;
                    case "getTables" -> {
                        // args[1] = schemaPattern (LIKE), args[2] = tableNamePattern (LIKE)
                        String[] types = (String[]) args[3];
                        List<Map<String, Object>> rows = new ArrayList<>();
                        for (Map.Entry<String, Map<String, Table>> schema : db.schemas.entrySet()) {
                            if (args[1] != null && !likeMatches(schema.getKey(), (String) args[1], db.searchStringEscape)) {
                                continue;
                            }
                            for (Table t : schema.getValue().values()) {
                                if (List.of(types).contains(t.type)
                                        && likeMatches(t.name, (String) args[2], db.searchStringEscape)) {
                                    rows.add(row("TABLE_SCHEM", schema.getKey(),
                                            "TABLE_NAME", t.name, "TABLE_TYPE", t.type));
                                }
                            }
                        }
                        yield resultSet(rows);
                    }
                    case "getColumns" -> {
                        // args[1] = schemaPattern, args[2] = tableNamePattern — both LIKE (review F1).
                        db.getColumnsCalls++;
                        List<Map<String, Object>> rows = new ArrayList<>();
                        for (Map.Entry<String, Map<String, Table>> schema : db.schemas.entrySet()) {
                            if (args[1] != null && !likeMatches(schema.getKey(), (String) args[1], db.searchStringEscape)) {
                                continue;
                            }
                            for (Table t : schema.getValue().values()) {
                                if (likeMatches(t.name, (String) args[2], db.searchStringEscape)) {
                                    for (Map<String, Object> column : t.columns) {
                                        Map<String, Object> copy = new LinkedHashMap<>(column);
                                        copy.put("TABLE_SCHEM", schema.getKey());
                                        copy.put("TABLE_NAME", t.name);
                                        rows.add(copy);
                                    }
                                }
                            }
                        }
                        yield resultSet(rows);
                    }
                    // getPrimaryKeys/getImportedKeys/getIndexInfo take EXACT names (no LIKE).
                    case "getPrimaryKeys" -> resultSet(exactTable(db, args).pkRows);
                    case "getImportedKeys" -> resultSet(exactTable(db, args).fkRows);
                    case "getIndexInfo" -> resultSet(exactTable(db, args).indexRows);
                    case "toString" -> "DatabaseMetaData[" + db.productName + "]";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return (Connection) Proxy.newProxyInstance(
                JdbcSchemaIntrospectorTest.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMetaData" -> metadata;
                    case "getSchema" -> db.defaultSchema;
                    case "toString" -> "Connection[" + db.productName + "]";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static SchemaModel introspect(Db db) throws SQLException {
        return new JdbcSchemaIntrospector(new DialectRegistry(List.of()))
                .introspect(connection(db), SCHEMA);
    }

    private static Db minimalDb() {
        Db db = new Db();
        db.table("t").column("id", JDBCType.INTEGER).pk(1, "id");
        return db;
    }

    // ------------------------------------------------------------------
    // FK invariant (IT-1 review lesson №8): rejected by the introspector, not the model
    // ------------------------------------------------------------------

    @Test
    void fkWithNullSourceColumnIsRejected() {
        Db db = minimalDb();
        db.tables().get("t").fk("fk_bad", 1, null, "parent", "id");
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> introspect(db));
        assertTrue(ex.getMessage().contains("fk_bad"), ex.getMessage());
    }

    @Test
    void fkWithNullTargetColumnIsRejected() {
        Db db = minimalDb();
        db.tables().get("t").fk("fk_bad", 1, "parent_id", "parent", null);
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> introspect(db));
        assertTrue(ex.getMessage().contains("fk_bad"), ex.getMessage());
    }

    @Test
    void unnamedFkGetsStableSyntheticName() throws Exception {
        Db db = new Db();
        db.table("parent").column("id", JDBCType.INTEGER).pk(1, "id");
        db.table("child").column("id", JDBCType.INTEGER).column("parent_id", JDBCType.INTEGER)
                .pk(1, "id")
                .fk(null, 1, "parent_id", "parent", "id");
        SchemaModel model = introspect(db);
        ForeignKeyMeta fk = model.get(new TableRef(SCHEMA, "child")).outgoingFks().get(0);
        assertEquals("fk_child_parent_parent_id", fk.constraintName(), "plan R8 synthetic name");
        assertEquals(List.of("parent_id"), fk.sourceColumns());
        assertEquals(List.of("id"), fk.targetColumns());
        assertTrue(model.get(new TableRef(SCHEMA, "parent")).incomingFks().contains(fk));
    }

    @Test
    void twoUnnamedFksToDifferentTargetsStaySeparate() throws Exception {
        Db db = new Db();
        db.table("p1").column("id", JDBCType.INTEGER).pk(1, "id");
        db.table("p2").column("id", JDBCType.INTEGER).pk(1, "id");
        db.table("child").column("id", JDBCType.INTEGER)
                .column("p1_id", JDBCType.INTEGER).column("p2_id", JDBCType.INTEGER)
                .pk(1, "id")
                .fk(null, 1, "p1_id", "p1", "id")
                .fk(null, 1, "p2_id", "p2", "id");
        TableMeta child = introspect(db).get(new TableRef(SCHEMA, "child"));
        assertEquals(2, child.outgoingFks().size());
        assertEquals(List.of("fk_child_p1_p1_id", "fk_child_p2_p2_id"),
                child.outgoingFks().stream().map(ForeignKeyMeta::constraintName).toList());
    }

    @Test
    void nullTargetSchemaFallsBackToSourceSchema() throws Exception {
        Db db = new Db();
        db.table("parent").column("id", JDBCType.INTEGER).pk(1, "id");
        db.table("child").column("id", JDBCType.INTEGER).column("parent_id", JDBCType.INTEGER)
                .pk(1, "id")
                .fk("fk_child_parent", 1, "parent_id", null, "parent", "id");
        ForeignKeyMeta fk = introspect(db).get(new TableRef(SCHEMA, "child")).outgoingFks().get(0);
        assertEquals(new TableRef(SCHEMA, "parent"), fk.targetTable());
    }

    // ------------------------------------------------------------------
    // Ordering and grouping independent of driver row order
    // ------------------------------------------------------------------

    @Test
    void compositeFkOrderedByKeySeqEvenWhenDriverRowsAreScrambled() throws Exception {
        Db db = new Db();
        db.table("parent").column("a", JDBCType.INTEGER).column("b", JDBCType.INTEGER)
                .pk(1, "a").pk(2, "b");
        db.table("child").column("x", JDBCType.INTEGER).column("y", JDBCType.INTEGER)
                .fk("fk_composite", 2, "y", "parent", "b")
                .fk("fk_composite", 1, "x", "parent", "a");
        TableMeta child = introspect(db).get(new TableRef(SCHEMA, "child"));
        assertEquals(1, child.outgoingFks().size(), "composite FK is ONE meta");
        ForeignKeyMeta fk = child.outgoingFks().get(0);
        assertEquals(List.of("x", "y"), fk.sourceColumns());
        assertEquals(List.of("a", "b"), fk.targetColumns());
    }

    @Test
    void primaryKeyOrderedByKeySeq() throws Exception {
        Db db = new Db();
        db.table("t").column("a", JDBCType.INTEGER).column("b", JDBCType.INTEGER)
                .pk(2, "b").pk(1, "a");
        assertEquals(List.of("a", "b"),
                introspect(db).get(new TableRef(SCHEMA, "t")).primaryKeyColumns());
    }

    // ------------------------------------------------------------------
    // Tables / columns edge cases
    // ------------------------------------------------------------------

    @Test
    void viewsAreNotIntrospected() throws Exception {
        Db db = minimalDb();
        Table view = db.table("v_report").column("id", JDBCType.INTEGER);
        view.type = "VIEW";
        SchemaModel model = introspect(db);
        assertEquals(List.of("t"),
                model.tables().keySet().stream().map(TableRef::name).toList());
    }

    @Test
    void tableWithoutPrimaryKeyHasEmptyPkList() throws Exception {
        Db db = new Db();
        db.table("no_pk").column("value", JDBCType.VARCHAR);
        TableMeta meta = introspect(db).get(new TableRef(SCHEMA, "no_pk"));
        assertTrue(meta.primaryKeyColumns().isEmpty());
        assertTrue(meta.outgoingFks().isEmpty());
        assertTrue(meta.incomingFks().isEmpty());
    }

    @Test
    void unknownJdbcTypeCodeFallsBackToOther() throws Exception {
        Db db = new Db();
        db.table("t").column("weird", 99999, "geometry", 0, 0, true, false, null).pk(1, "weird");
        ColumnMeta column = introspect(db).get(new TableRef(SCHEMA, "t")).columnByName("weird");
        assertEquals(JDBCType.OTHER, column.sqlType());
        assertEquals("geometry", column.nativeTypeName());
    }

    @Test
    void nullableAndAutoIncrementFlagsFollowDriverValues() throws Exception {
        Db db = new Db();
        db.table("t")
                .column("id", JDBCType.BIGINT.getVendorTypeNumber(), "int8", 19, 0, false, true, "nextval('seq')")
                .column("note", JDBCType.VARCHAR.getVendorTypeNumber(), "varchar", 50, 0, true, false, null)
                .pk(1, "id");
        TableMeta meta = introspect(db).get(new TableRef(SCHEMA, "t"));
        ColumnMeta id = meta.columnByName("id");
        assertTrue(id.autoIncrement());
        assertFalse(id.nullable());
        assertEquals("nextval('seq')", id.defaultValueExpr());
        ColumnMeta note = meta.columnByName("note");
        assertFalse(note.autoIncrement());
        assertTrue(note.nullable());
        assertNull(note.defaultValueExpr());
        assertTrue(note.checks().isEmpty(), "NoOp dialect must yield no CHECKs");
    }

    @Test
    void columnsSortedByNameRegardlessOfDriverOrder() throws Exception {
        Db db = new Db();
        db.table("t").column("zeta", JDBCType.INTEGER).column("alpha", JDBCType.INTEGER)
                .column("mid", JDBCType.INTEGER);
        assertEquals(List.of("alpha", "mid", "zeta"),
                introspect(db).get(new TableRef(SCHEMA, "t")).columns().stream()
                        .map(ColumnMeta::name).toList());
    }

    // ------------------------------------------------------------------
    // Unique constraints (plan R8)
    // ------------------------------------------------------------------

    @Test
    void pkIndexExcludedCompositeUniqueKeptStatisticsSkipped() throws Exception {
        Db db = new Db();
        db.table("t").column("id", JDBCType.INTEGER).column("a", JDBCType.INTEGER)
                .column("b", JDBCType.INTEGER)
                .pk(1, "id")
                .uniqueIndex("t_pkey", 1, "id")
                .uniqueIndex("uq_a_b", 2, "b")
                .uniqueIndex("uq_a_b", 1, "a")
                .statisticRow();
        TableMeta meta = introspect(db).get(new TableRef(SCHEMA, "t"));
        assertEquals(1, meta.uniqueConstraints().size(), "PK index and statistic rows excluded");
        UniqueConstraintMeta unique = meta.uniqueConstraints().get(0);
        assertEquals("uq_a_b", unique.name());
        assertEquals(List.of("a", "b"), unique.columns(), "ordinal order");
    }

    @Test
    void uniqueIndexOnSameColumnsAsCompositePkIsExcluded() throws Exception {
        Db db = new Db();
        db.table("t").column("a", JDBCType.INTEGER).column("b", JDBCType.INTEGER)
                .pk(1, "a").pk(2, "b")
                .uniqueIndex("t_pkey", 1, "a").uniqueIndex("t_pkey", 2, "b")
                .uniqueIndex("uq_single_a", 1, "a");
        TableMeta meta = introspect(db).get(new TableRef(SCHEMA, "t"));
        assertEquals(List.of("uq_single_a"),
                meta.uniqueConstraints().stream().map(UniqueConstraintMeta::name).toList(),
                "only the full PK column set is excluded, a subset stays");
    }

    // ------------------------------------------------------------------
    // Schema resolution / null guards / concurrency
    // ------------------------------------------------------------------

    @Test
    void nullSchemaNameUsesConnectionSchema() throws Exception {
        Db db = minimalDb();
        SchemaModel model = new JdbcSchemaIntrospector(new DialectRegistry(List.of()))
                .introspect(connection(db), null);
        assertEquals(List.of(new TableRef(SCHEMA, "t")), new ArrayList<>(model.tables().keySet()));
    }

    @Test
    void unresolvableSchemaFailsWithClearMessage() {
        Db db = minimalDb();
        db.defaultSchema = null;
        NullPointerException ex = assertThrows(NullPointerException.class,
                () -> new JdbcSchemaIntrospector(new DialectRegistry(List.of()))
                        .introspect(connection(db), null));
        assertTrue(ex.getMessage().contains("schema"), ex.getMessage());
    }

    @Test
    void nullArgumentsRejected() {
        JdbcSchemaIntrospector introspector = new JdbcSchemaIntrospector(new DialectRegistry(List.of()));
        assertThrows(NullPointerException.class, () -> introspector.introspect(null, SCHEMA));
        assertThrows(NullPointerException.class, () -> new JdbcSchemaIntrospector(null));
    }

    @Test
    void concurrentIntrospectionsProduceIdenticalModels() throws Exception {
        Db db = new Db();
        db.table("parent").column("id", JDBCType.INTEGER).pk(1, "id");
        db.table("child").column("id", JDBCType.INTEGER).column("parent_id", JDBCType.INTEGER)
                .pk(1, "id").fk("fk_child_parent", 1, "parent_id", "parent", "id");
        JdbcSchemaIntrospector introspector = new JdbcSchemaIntrospector(new DialectRegistry(List.of()));
        Connection connection = connection(db);
        int tasks = 4;
        ExecutorService pool = Executors.newFixedThreadPool(tasks);
        try {
            List<Callable<SchemaModel>> jobs = new ArrayList<>();
            for (int i = 0; i < tasks; i++) {
                jobs.add(() -> introspector.introspect(connection, SCHEMA));
            }
            List<Future<SchemaModel>> futures = pool.invokeAll(jobs, 30, TimeUnit.SECONDS);
            SchemaModel expected = introspector.introspect(connection, SCHEMA);
            for (Future<SchemaModel> future : futures) {
                assertFalse(future.isCancelled(), "introspection timed out");
                assertEquals(expected, future.get(), "record equality: identical concurrent results");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------
    // Review F1: LIKE-pattern escaping — colliding table/schema names must not mix
    // ------------------------------------------------------------------

    /** order_items vs orderXitems: unescaped '_' would return BOTH tables' columns. */
    private static Db collidingTablesDb() {
        Db db = new Db();
        db.table("order_items")
                .column("order_id", JDBCType.BIGINT)
                .column("quantity", JDBCType.INTEGER);
        db.table("orderXitems")
                .column("other_col", JDBCType.VARCHAR)
                .column("amount", JDBCType.NUMERIC);
        return db;
    }

    @Test
    void underscoreInTableNameDoesNotMixColumnsOfCollidingTable() throws Exception {
        SchemaModel model = introspect(collidingTablesDb());
        assertEquals(List.of("order_id", "quantity"),
                model.get(new TableRef(SCHEMA, "order_items")).columns().stream()
                        .map(ColumnMeta::name).toList(),
                "orderXitems columns must NOT leak into order_items");
        assertEquals(List.of("amount", "other_col"),
                model.get(new TableRef(SCHEMA, "orderXitems")).columns().stream()
                        .map(ColumnMeta::name).toList(),
                "order_items columns must NOT leak into orderXitems");
    }

    @Test
    void underscoreInSchemaNameDoesNotMixTablesOfCollidingSchema() throws Exception {
        Db db = new Db();
        db.table("app_schema", "orders").column("id", JDBCType.INTEGER);
        db.table("appXschema", "orders").column("foreign_col", JDBCType.VARCHAR);
        SchemaModel model = new JdbcSchemaIntrospector(new DialectRegistry(List.of()))
                .introspect(connection(db), "app_schema");
        assertEquals(List.of(new TableRef("app_schema", "orders")),
                new ArrayList<>(model.tables().keySet()),
                "unescaped schema '_' would pull in appXschema tables");
        assertEquals(List.of("id"), model.get(new TableRef("app_schema", "orders")).columns().stream()
                .map(ColumnMeta::name).toList());
    }

    @Test
    void driverWithoutSearchStringEscapeStillGetsExactColumnsViaPostFilter() throws Exception {
        Db db = collidingTablesDb();
        db.searchStringEscape = ""; // driver declares: escaping not supported
        SchemaModel model = introspect(db);
        assertEquals(List.of("order_id", "quantity"),
                model.get(new TableRef(SCHEMA, "order_items")).columns().stream()
                        .map(ColumnMeta::name).toList(),
                "exact post-filter must drop LIKE-colliding rows even without escape support");
        assertEquals(List.of("amount", "other_col"),
                model.get(new TableRef(SCHEMA, "orderXitems")).columns().stream()
                        .map(ColumnMeta::name).toList());
    }

    /** '%' in a table name is a LIKE any-sequence wildcard — must be escaped (review F1). */
    @Test
    void percentInTableNameDoesNotMixColumnsOfCollidingTable() throws Exception {
        Db db = new Db();
        db.table("rate%limit")
                .column("own_col", JDBCType.INTEGER);
        db.table("rateXlimit")
                .column("foreign_col", JDBCType.VARCHAR);
        SchemaModel model = introspect(db);
        assertEquals(List.of("own_col"),
                model.get(new TableRef(SCHEMA, "rate%limit")).columns().stream()
                        .map(ColumnMeta::name).toList(),
                "unescaped '%' would pull rateXlimit columns into rate%limit");
        assertEquals(List.of("foreign_col"),
                model.get(new TableRef(SCHEMA, "rateXlimit")).columns().stream()
                        .map(ColumnMeta::name).toList());
    }

    /** '%' in a schema name is a LIKE wildcard for getTables/getColumns too (review F1). */
    @Test
    void percentInSchemaNameDoesNotMixTablesOfCollidingSchema() throws Exception {
        Db db = new Db();
        db.table("app%schema", "orders").column("id", JDBCType.INTEGER);
        db.table("appXschema", "orders").column("foreign_col", JDBCType.VARCHAR);
        SchemaModel model = new JdbcSchemaIntrospector(new DialectRegistry(List.of()))
                .introspect(connection(db), "app%schema");
        assertEquals(List.of(new TableRef("app%schema", "orders")),
                new ArrayList<>(model.tables().keySet()),
                "unescaped schema '%' would pull in appXschema tables");
        assertEquals(List.of("id"),
                model.get(new TableRef("app%schema", "orders")).columns().stream()
                        .map(ColumnMeta::name).toList());
    }

    /**
     * The escape char itself inside a name must be escaped first (review F1):
     * unescaped pattern {@code a\b} would treat {@code \b} as escaped 'b' and match "ab".
     */
    @Test
    void escapeCharInTableNameDoesNotMixColumnsOfCollidingTable() throws Exception {
        Db db = new Db();
        db.table("a\\b").column("own_col", JDBCType.INTEGER);
        db.table("ab").column("foreign_col", JDBCType.VARCHAR);
        SchemaModel model = introspect(db);
        assertEquals(List.of("own_col"),
                model.get(new TableRef(SCHEMA, "a\\b")).columns().stream()
                        .map(ColumnMeta::name).toList(),
                "the escape char in the name must match literally, not escape the next pattern char");
        assertEquals(List.of("foreign_col"),
                model.get(new TableRef(SCHEMA, "ab")).columns().stream()
                        .map(ColumnMeta::name).toList());
    }

    // ------------------------------------------------------------------
    // Review F3: columns read ONCE — CHECK attribution reuses the same rows
    // ------------------------------------------------------------------

    /** Minimal dialect for the fixture DB that returns one raw CHECK for table t. */
    private static SqlDialect fixtureCheckDialect(CheckConstraint check) {
        return new SqlDialect() {
            @Override
            public String id() {
                return "fixture";
            }

            @Override
            public boolean supports(DatabaseMetaData metadata) {
                return true;
            }

            @Override
            public CheckConstraintReader checkConstraintReader() {
                return (connection, table) -> "t".equals(table.name()) ? List.of(check) : List.of();
            }

            @Override
            public String quoteIdentifier(String identifier) {
                return "\"" + identifier + "\"";
            }

            @Override
            public String formatLiteral(Object value, ColumnMeta column) {
                return String.valueOf(value);
            }
        };
    }

    @Test
    void columnsAreReadOnceAndChecksAttributedFromTheSameRows() throws Exception {
        Db db = new Db();
        db.table("t").column("age", JDBCType.INTEGER).column("id", JDBCType.INTEGER).pk(1, "id");
        CheckConstraint check = new CheckConstraint("chk_t_age", "(age >= 18)");
        SchemaModel model = new JdbcSchemaIntrospector(
                new DialectRegistry(List.of(fixtureCheckDialect(check))))
                .introspect(connection(db), SCHEMA);
        assertEquals(1, db.getColumnsCalls, "getColumns must be called ONCE per table (review F3)");
        assertEquals(List.of(check), model.get(new TableRef(SCHEMA, "t")).columnByName("age").checks());
    }

    /** F3 across several tables: exactly one getColumns call PER table, checks still attributed. */
    @Test
    void columnsAreReadOncePerTableAcrossMultipleTables() throws Exception {
        Db db = new Db();
        db.table("t").column("age", JDBCType.INTEGER).column("id", JDBCType.INTEGER).pk(1, "id");
        db.table("u").column("id", JDBCType.INTEGER).column("note", JDBCType.VARCHAR).pk(1, "id");
        db.table("w").column("id", JDBCType.INTEGER).pk(1, "id");
        CheckConstraint check = new CheckConstraint("chk_t_age", "(age >= 18)");
        SchemaModel model = new JdbcSchemaIntrospector(
                new DialectRegistry(List.of(fixtureCheckDialect(check))))
                .introspect(connection(db), SCHEMA);
        assertEquals(3, db.getColumnsCalls,
                "3 tables -> exactly 3 getColumns calls, no second read for CHECK attribution (review F3)");
        assertEquals(List.of(check), model.get(new TableRef(SCHEMA, "t")).columnByName("age").checks());
        assertTrue(model.get(new TableRef(SCHEMA, "u")).columnByName("note").checks().isEmpty());
    }
}
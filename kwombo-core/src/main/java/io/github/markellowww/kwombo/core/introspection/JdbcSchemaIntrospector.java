package io.github.markellowww.kwombo.core.introspection;

import io.github.markellowww.kwombo.core.spi.DialectRegistry;
import io.github.markellowww.kwombo.core.spi.SqlDialect;
import io.github.markellowww.kwombo.model.CheckConstraint;
import io.github.markellowww.kwombo.model.ColumnMeta;
import io.github.markellowww.kwombo.model.ForeignKeyMeta;
import io.github.markellowww.kwombo.model.SchemaModel;
import io.github.markellowww.kwombo.model.TableMeta;
import io.github.markellowww.kwombo.model.TableRef;
import io.github.markellowww.kwombo.model.UniqueConstraintMeta;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.JDBCType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * JDBC-metadata based introspector (plan §7 IT-2). Reads tables/columns/PKs
 * (ordered by KEY_SEQ), composite foreign keys (grouped by FK_NAME, ordered by KEY_SEQ;
 * null FK names get a stable synthetic name — plan R8), unique constraints
 * (getIndexInfo, PK index excluded) and CHECK constraints via the resolved dialect.
 * A second pass mirrors outgoing FKs into {@code incomingFks}.
 *
 * <p>FK invariant (IT-1 review, lesson №8): the introspector never builds a
 * {@link ForeignKeyMeta} with empty column lists or mismatched source/target lengths —
 * such metadata rows are rejected with {@link IllegalStateException}.
 */
public final class JdbcSchemaIntrospector implements SchemaIntrospector {

    private static final Logger LOG = LoggerFactory.getLogger(JdbcSchemaIntrospector.class);

    private final DialectRegistry dialectRegistry;

    /** Uses dialects discovered via ServiceLoader on the classpath. */
    public JdbcSchemaIntrospector() {
        this(new DialectRegistry());
    }

    public JdbcSchemaIntrospector(DialectRegistry dialectRegistry) {
        this.dialectRegistry = Objects.requireNonNull(dialectRegistry, "dialectRegistry");
    }

    @Override
    public SchemaModel introspect(Connection connection, String schemaName) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        DatabaseMetaData md = connection.getMetaData();
        String schema = schemaName != null ? schemaName : resolveDefaultSchema(connection);
        Objects.requireNonNull(schema, "could not resolve the schema to introspect");
        SqlDialect dialect = dialectRegistry.resolve(connection);

        List<TableRef> tables = readTables(md, schema);
        Map<TableRef, List<ForeignKeyMeta>> outgoing = new HashMap<>();
        Map<TableRef, List<ForeignKeyMeta>> incoming = new HashMap<>();
        Map<TableRef, TableMeta> result = new LinkedHashMap<>();
        for (TableRef ref : tables) {
            outgoing.put(ref, readForeignKeys(md, ref));
        }
        // Second pass: mirror every outgoing FK into the target's incomingFks.
        for (TableRef ref : tables) {
            for (ForeignKeyMeta fk : outgoing.get(ref)) {
                incoming.computeIfAbsent(fk.targetTable(), k -> new ArrayList<>()).add(fk);
            }
        }
        for (TableRef ref : tables) {
            List<String> pk = readPrimaryKey(md, ref);
            List<ColumnMeta> columns = readColumns(md, ref, dialect, connection);
            result.put(ref, new TableMeta(
                    ref,
                    columns,
                    pk,
                    outgoing.getOrDefault(ref, List.of()),
                    incoming.getOrDefault(ref, List.of()),
                    readUniqueConstraints(md, ref, pk)));
        }
        return new SchemaModel(result);
    }

    private static String resolveDefaultSchema(Connection connection) throws SQLException {
        String schema = connection.getSchema();
        if (schema == null) {
            LOG.warn("Connection returned no default schema; pass schemaName explicitly");
        }
        return schema;
    }

    // ------------------------------------------------------------------
    // Tables / columns
    // ------------------------------------------------------------------

    private static List<TableRef> readTables(DatabaseMetaData md, String schema) throws SQLException {
        String escape = searchStringEscape(md);
        Set<String> names = new TreeSet<>();
        // schemaPattern is a LIKE pattern: '_' in the schema name must not match any char (review F1).
        try (ResultSet rs = md.getTables(null, escapePattern(schema, escape), "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                String tableSchema = rs.getString("TABLE_SCHEM");
                if (schema.equals(tableSchema != null ? tableSchema : schema)) {
                    names.add(rs.getString("TABLE_NAME"));
                }
            }
        }
        return names.stream().map(name -> new TableRef(schema, name)).toList();
    }

    private List<ColumnMeta> readColumns(DatabaseMetaData md, TableRef table,
                                         SqlDialect dialect, Connection connection) throws SQLException {
        // Column rows are read ONCE; raw rows feed CHECK attribution too (review F3 — no second getColumns).
        List<Map<String, Object>> columnRows = readColumnRows(md, table);
        Map<String, List<CheckConstraint>> checksByColumn = readChecks(connection, table, dialect,
                columnRows.stream().map(row -> (String) row.get("COLUMN_NAME")).toList());
        List<ColumnMeta> columns = new ArrayList<>();
        for (Map<String, Object> row : columnRows) {
            String name = (String) row.get("COLUMN_NAME");
            columns.add(new ColumnMeta(
                    name,
                    toJdbcType(((Number) row.get("DATA_TYPE")).intValue(), table, name),
                    (String) row.get("TYPE_NAME"),
                    ((Number) row.get("COLUMN_SIZE")).intValue(),
                    ((Number) row.get("DECIMAL_DIGITS")).intValue(),
                    ((Number) row.get("NULLABLE")).intValue() != DatabaseMetaData.columnNoNulls,
                    "YES".equalsIgnoreCase((String) row.get("IS_AUTOINCREMENT")),
                    (String) row.get("COLUMN_DEF"),
                    checksByColumn.getOrDefault(name, List.of())));
        }
        columns.sort(Comparator.comparing(ColumnMeta::name));
        return columns;
    }

    /**
     * Reads getColumns rows once into memory. schemaPattern/tablePattern are LIKE
     * patterns — escaped so '_'/'%' inside names match literally (review F1); an exact
     * post-filter guards against a driver that returns an empty search-string escape.
     */
    private static List<Map<String, Object>> readColumnRows(DatabaseMetaData md, TableRef table)
            throws SQLException {
        String escape = searchStringEscape(md);
        List<Map<String, Object>> rows = new ArrayList<>();
        try (ResultSet rs = md.getColumns(null, escapePattern(table.schema(), escape),
                escapePattern(table.name(), escape), "%")) {
            while (rs.next()) {
                String rowSchema = rs.getString("TABLE_SCHEM");
                String rowTable = rs.getString("TABLE_NAME");
                if ((rowSchema == null || rowSchema.equals(table.schema())) && rowTable.equals(table.name())) {
                    Map<String, Object> row = new HashMap<>();
                    row.put("COLUMN_NAME", Objects.requireNonNull(rs.getString("COLUMN_NAME"), "COLUMN_NAME"));
                    row.put("DATA_TYPE", rs.getInt("DATA_TYPE"));
                    row.put("TYPE_NAME", Objects.requireNonNull(rs.getString("TYPE_NAME"), "TYPE_NAME"));
                    row.put("COLUMN_SIZE", rs.getInt("COLUMN_SIZE"));
                    row.put("DECIMAL_DIGITS", rs.getInt("DECIMAL_DIGITS"));
                    row.put("NULLABLE", rs.getInt("NULLABLE"));
                    row.put("IS_AUTOINCREMENT", rs.getString("IS_AUTOINCREMENT"));
                    row.put("COLUMN_DEF", rs.getString("COLUMN_DEF")); // nullable: no DEFAULT clause
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    /**
     * Driver's LIKE escape string for metadata pattern arguments; {@code "\\"} when the
     * driver declares none (PG/MySQL/H2 convention). An empty non-null value means the
     * driver does not support escaping — exact post-filtering keeps results correct.
     */
    private static String searchStringEscape(DatabaseMetaData md) throws SQLException {
        String escape = md.getSearchStringEscape();
        return escape == null ? "\\" : escape;
    }

    /** Escapes the LIKE escape char itself plus '_' and '%' so the name matches literally (review F1). */
    private static String escapePattern(String name, String escape) {
        if (escape.isEmpty()) {
            return name;
        }
        StringBuilder escaped = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (escape.indexOf(c) >= 0 || c == '_' || c == '%') {
                escaped.append(escape);
            }
            escaped.append(c);
        }
        return escaped.toString();
    }

    private static JDBCType toJdbcType(int dataType, TableRef table, String column) {
        try {
            return JDBCType.valueOf(dataType);
        } catch (IllegalArgumentException e) {
            LOG.warn("Unknown JDBC type code {} for column {}.{} — falling back to OTHER",
                    dataType, table.schema(), column);
            return JDBCType.OTHER;
        }
    }

    // ------------------------------------------------------------------
    // CHECK constraints: read via dialect, attribute simple patterns to columns
    // ------------------------------------------------------------------

    private Map<String, List<CheckConstraint>> readChecks(Connection connection, TableRef table,
                                                          SqlDialect dialect, List<String> columnNames)
            throws SQLException {
        List<CheckConstraint> checks = dialect.checkConstraintReader().read(connection, table);
        if (checks.isEmpty()) {
            return Map.of();
        }
        Map<String, List<CheckConstraint>> attributed = new HashMap<>();
        List<String> skipped = new ArrayList<>();
        for (CheckConstraint check : checks) {
            String column = CheckColumnAttribution.attribute(check.rawExpression(), columnNames);
            if (column != null) {
                attributed.computeIfAbsent(column, k -> new ArrayList<>()).add(check);
            } else {
                skipped.add(check.name());
            }
        }
        if (!skipped.isEmpty()) {
            LOG.warn("CHECK constraints of {}.{} not attributed to a single column "
                    + "(complex/multi-column expressions, full parser arrives in IT-4): {}",
                    table.schema(), table.name(), skipped);
        }
        return attributed;
    }

    // ------------------------------------------------------------------
    // Primary key (ordered by KEY_SEQ)
    // ------------------------------------------------------------------

    private static List<String> readPrimaryKey(DatabaseMetaData md, TableRef table) throws SQLException {
        Map<Integer, String> bySeq = new TreeMap<>();
        try (ResultSet rs = md.getPrimaryKeys(null, table.schema(), table.name())) {
            while (rs.next()) {
                bySeq.put(rs.getInt("KEY_SEQ"), rs.getString("COLUMN_NAME"));
            }
        }
        return List.copyOf(bySeq.values());
    }

    // ------------------------------------------------------------------
    // Foreign keys: group composite by FK_NAME, order columns by KEY_SEQ
    // ------------------------------------------------------------------

    private static List<ForeignKeyMeta> readForeignKeys(DatabaseMetaData md, TableRef table)
            throws SQLException {
        // Group key: FK_NAME; when the driver returns null (plan R8), rows are grouped by
        // target table and the constraint gets a stable synthetic name derived from the
        // KEY_SEQ=1 column. Limitation: two unnamed FKs to the SAME target would merge —
        // acceptable for drivers without FK names (PG/MySQL/Oracle drivers provide them).
        Map<String, Map<Integer, String[]>> groups = new LinkedHashMap<>();
        Map<String, String> fkNames = new HashMap<>();
        Map<String, String> targetSchemas = new HashMap<>();
        Map<String, String> targetTables = new HashMap<>();
        try (ResultSet rs = md.getImportedKeys(null, table.schema(), table.name())) {
            while (rs.next()) {
                String fkName = rs.getString("FK_NAME");
                String pkTable = rs.getString("PKTABLE_NAME");
                String pkSchema = rs.getString("PKTABLE_SCHEM");
                String resolvedSchema = pkSchema != null ? pkSchema : table.schema();
                String groupKey = fkName != null ? fkName : "\0" + resolvedSchema + "." + pkTable;
                groups.computeIfAbsent(groupKey, k -> new TreeMap<>())
                        .put(rs.getInt("KEY_SEQ"),
                                new String[]{rs.getString("FKCOLUMN_NAME"), rs.getString("PKCOLUMN_NAME")});
                if (fkName != null) {
                    fkNames.put(groupKey, fkName);
                }
                targetSchemas.put(groupKey, resolvedSchema);
                targetTables.put(groupKey, pkTable);
            }
        }
        List<ForeignKeyMeta> fks = new ArrayList<>();
        for (Map.Entry<String, Map<Integer, String[]>> group : groups.entrySet()) {
            List<String> sourceColumns = new ArrayList<>();
            List<String> targetColumns = new ArrayList<>();
            for (String[] pair : group.getValue().values()) {
                sourceColumns.add(pair[0]);
                targetColumns.add(pair[1]);
            }
            String name = fkNames.get(group.getKey());
            if (name == null) {
                name = syntheticFkName(table.name(), targetTables.get(group.getKey()), sourceColumns.get(0));
            }
            TableRef target = new TableRef(targetSchemas.get(group.getKey()), targetTables.get(group.getKey()));
            fks.add(buildForeignKey(name, table, sourceColumns, target, targetColumns));
        }
        fks.sort(Comparator.comparing(ForeignKeyMeta::constraintName));
        return fks;
    }

    /** Stable synthetic name for drivers that return null FK_NAME (plan R8). */
    private static String syntheticFkName(String sourceTable, String targetTable, String firstColumn) {
        return "fk_" + sourceTable + "_" + targetTable + "_" + firstColumn;
    }

    /** Validates the FK invariant here, NOT in the model record (IT-1 review, lesson №8). */
    private static ForeignKeyMeta buildForeignKey(String name, TableRef source, List<String> sourceColumns,
                                                  TableRef target, List<String> targetColumns) {
        if (sourceColumns.isEmpty() || targetColumns.isEmpty()
                || sourceColumns.size() != targetColumns.size()
                || sourceColumns.contains(null) || targetColumns.contains(null)) {
            throw new IllegalStateException("Invalid foreign key metadata for constraint '" + name
                    + "' on " + source.schema() + "." + source.name()
                    + ": sourceColumns=" + sourceColumns + ", targetColumns=" + targetColumns
                    + " (must be non-empty, non-null and of equal size)");
        }
        return new ForeignKeyMeta(name, source, sourceColumns, target, targetColumns);
    }

    // ------------------------------------------------------------------
    // Unique constraints: unique indexes excluding the PK index (plan R8)
    // ------------------------------------------------------------------

    private static List<UniqueConstraintMeta> readUniqueConstraints(DatabaseMetaData md, TableRef table,
                                                                    List<String> primaryKeyColumns)
            throws SQLException {
        Map<String, Map<Integer, String>> byIndex = new LinkedHashMap<>();
        try (ResultSet rs = md.getIndexInfo(null, table.schema(), table.name(), true, false)) {
            while (rs.next()) {
                if (rs.getShort("TYPE") == DatabaseMetaData.tableIndexStatistic) {
                    continue;
                }
                String indexName = rs.getString("INDEX_NAME");
                if (indexName == null) {
                    continue;
                }
                byIndex.computeIfAbsent(indexName, k -> new TreeMap<>())
                        .put(rs.getInt("ORDINAL_POSITION"), rs.getString("COLUMN_NAME"));
            }
        }
        Set<String> pkAsSet = Set.copyOf(primaryKeyColumns);
        List<UniqueConstraintMeta> uniques = new ArrayList<>();
        for (Map.Entry<String, Map<Integer, String>> index : byIndex.entrySet()) {
            List<String> columns = List.copyOf(index.getValue().values());
            // Exclude the index backing the primary key (same column set, order-insensitive).
            if (!primaryKeyColumns.isEmpty() && Set.copyOf(columns).equals(pkAsSet)
                    && columns.size() == primaryKeyColumns.size()) {
                continue;
            }
            uniques.add(new UniqueConstraintMeta(index.getKey(), columns));
        }
        uniques.sort(Comparator.comparing(UniqueConstraintMeta::name));
        return uniques;
    }
}
package io.github.markellowww.kwombo.dialect.postgres;

import io.github.markellowww.kwombo.core.spi.CheckConstraintReader;
import io.github.markellowww.kwombo.model.CheckConstraint;
import io.github.markellowww.kwombo.model.TableRef;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Reads CHECK constraints from {@code pg_constraint} (plan §4.2):
 * {@code contype = 'c'} only — PG NOT NULL checks ({@code contype = 'n'}) never appear.
 * The expression text comes from {@code pg_get_constraintdef(con.oid)}.
 *
 * <p>The query joins {@code pg_class} AND {@code pg_namespace} <b>with a schema filter</b>:
 * the roadmap query lacked it and would pick up same-named tables from other schemas
 * (bug fixed here, plan §4.2).
 */
public final class PostgresCheckConstraintReader implements CheckConstraintReader {

    /** Shared stateless instance. */
    public static final PostgresCheckConstraintReader INSTANCE = new PostgresCheckConstraintReader();

    private static final String CHECK_QUERY = """
            SELECT con.conname, pg_get_constraintdef(con.oid) AS definition
            FROM pg_constraint con
            JOIN pg_class rel ON rel.oid = con.conrelid
            JOIN pg_namespace nsp ON nsp.oid = rel.relnamespace
            WHERE con.contype = 'c'
              AND rel.relname = ?
              AND nsp.nspname = ?
            ORDER BY con.conname
            """;

    /** No-arg constructor kept public for direct instantiation; prefer {@link #INSTANCE}. */
    public PostgresCheckConstraintReader() {
    }

    @Override
    public List<CheckConstraint> read(Connection connection, TableRef table) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(table, "table");
        List<CheckConstraint> checks = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(CHECK_QUERY)) {
            statement.setString(1, table.name());
            statement.setString(2, table.schema());
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    checks.add(new CheckConstraint(rs.getString("conname"), rs.getString("definition")));
                }
            }
        }
        return checks;
    }
}
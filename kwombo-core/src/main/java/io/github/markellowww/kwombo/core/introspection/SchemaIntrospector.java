package io.github.markellowww.kwombo.core.introspection;

import io.github.markellowww.kwombo.model.SchemaModel;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Builds an immutable {@link SchemaModel} snapshot of a database schema (plan §5.2).
 */
public interface SchemaIntrospector {

    /**
     * Reads all tables of the given schema: columns, primary keys, foreign keys
     * (composite included), unique constraints and dialect-specific CHECK constraints.
     *
     * @param schemaName schema to introspect; {@code null} means the connection's default schema
     */
    SchemaModel introspect(Connection connection, String schemaName) throws SQLException;
}
package io.github.markellowww.kwombo.core.spi;

import io.github.markellowww.kwombo.model.CheckConstraint;
import io.github.markellowww.kwombo.model.TableRef;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * Reads raw table-level CHECK constraints for one table (plan §4.2).
 * The only place where dialect-specific SELECTs against system catalogs live.
 *
 * <p>Implementations must filter by schema: the same table name may exist in
 * several schemas with different constraints. Attribution of a constraint to a
 * single column is done by the introspector, not here.
 */
public interface CheckConstraintReader {

    /** Returns CHECK constraints of the given table; empty list if none are readable. */
    List<CheckConstraint> read(Connection connection, TableRef table) throws SQLException;
}
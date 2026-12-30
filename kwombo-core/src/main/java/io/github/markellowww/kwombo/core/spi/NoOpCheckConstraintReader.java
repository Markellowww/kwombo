package io.github.markellowww.kwombo.core.spi;

import io.github.markellowww.kwombo.model.CheckConstraint;
import io.github.markellowww.kwombo.model.TableRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.util.List;
import java.util.Objects;

/**
 * Fallback reader for databases without a CHECK-reading dialect (plan §4.1, AC-8):
 * returns an empty list and logs a WARN so the limitation is visible.
 * The warning must later surface in {@code ExecutionResult.warnings()} (IT-6).
 */
public final class NoOpCheckConstraintReader implements CheckConstraintReader {

    /** Shared stateless instance. */
    public static final NoOpCheckConstraintReader INSTANCE = new NoOpCheckConstraintReader();

    private static final Logger LOG = LoggerFactory.getLogger(NoOpCheckConstraintReader.class);

    private NoOpCheckConstraintReader() {
    }

    @Override
    public List<CheckConstraint> read(Connection connection, TableRef table) {
        Objects.requireNonNull(table, "table");
        LOG.warn("No CHECK constraint reader for this database: CHECK constraints of table {}.{} "
                + "will not be introspected (generated values may violate them)",
                table.schema(), table.name());
        return List.of();
    }
}
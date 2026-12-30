package io.github.markellowww.kwombo.core.graph;

import io.github.markellowww.kwombo.model.ForeignKeyMeta;
import io.github.markellowww.kwombo.model.TableRef;

import java.util.Objects;

/**
 * A foreign key whose value is filled by a deferred UPDATE after all INSERTs:
 * self-references, cycle-breaking edges, skipped nullable FKs left to the planner.
 * The owning table is present in {@link InsertOrderResult#order()}.
 */
public record DeferredFk(TableRef table, ForeignKeyMeta fk) {

    public DeferredFk {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(fk, "fk");
    }
}
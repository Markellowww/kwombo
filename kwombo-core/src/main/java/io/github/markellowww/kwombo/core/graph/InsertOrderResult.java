package io.github.markellowww.kwombo.core.graph;

import io.github.markellowww.kwombo.model.TableRef;

import java.util.List;
import java.util.Objects;

/**
 * Result of {@link DependencyGraph#resolveInsertOrder(TableRef,
 * io.github.markellowww.kwombo.core.spi.GenerationPolicy)}: tables to insert
 * parents-first (the target table is last in the acyclic case; see
 * {@link DependencyGraph#resolveInsertOrder(TableRef,
 * io.github.markellowww.kwombo.core.spi.GenerationPolicy)}) plus FKs to fill
 * via deferred UPDATEs.
 */
public record InsertOrderResult(List<TableRef> order, List<DeferredFk> deferred) {

    public InsertOrderResult {
        order = List.copyOf(order);
        deferred = List.copyOf(deferred);
    }
}
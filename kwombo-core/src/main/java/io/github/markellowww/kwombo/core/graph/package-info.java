/**
 * FK dependency graph of a schema (plan §3.3, §7 IT-3): cycle detection
 * (DFS white/gray/black) and insert-order resolution with deferred FKs.
 * Depends only on {@code model} and {@code core.spi}.
 */
package io.github.markellowww.kwombo.core.graph;
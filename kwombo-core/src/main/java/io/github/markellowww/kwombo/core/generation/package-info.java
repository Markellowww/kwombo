/**
 * Column value generation (plan §3.3, IT-4): type-based and heuristic (DataFaker)
 * generators, generator registry with override priority, CHECK narrowing via
 * {@code SimpleCheckParser} and the uniqueness tracker with a bounded retry limit.
 *
 * <p>Depends only on {@code kwombo-model}, {@code core.spi} and the shared CHECK
 * grammar ({@code core.checks}). FK columns and DEFAULT preferences are decided by
 * the planner (IT-5), not here.
 */
package io.github.markellowww.kwombo.core.generation;
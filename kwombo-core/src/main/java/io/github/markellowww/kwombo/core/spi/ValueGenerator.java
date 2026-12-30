package io.github.markellowww.kwombo.core.spi;

import io.github.markellowww.kwombo.model.ColumnMeta;

/**
 * SPI of a single-column value generator (plan §5.2):
 * {@code generate(ColumnMeta, GenerationContext): Object}. Implementations arrive in
 * IT-4 (type-based, heuristic, CHECK-aware); user overrides plug in via
 * {@link GenerationPolicy#columnOverrides()}.
 */
@FunctionalInterface
public interface ValueGenerator {

    /** Generates one value for the column; {@code null} is allowed only for nullable columns. */
    Object generate(ColumnMeta column, GenerationContext context);
}
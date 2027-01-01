/**
 * Stable contracts (SPI) of kwombo: SQL dialects, CHECK constraint readers,
 * dialect discovery via {@code ServiceLoader} (plan §3.3, §4.1) and generation
 * contracts ({@code ValueGenerator}, {@code GenerationContext},
 * {@code GenerationPolicy}, {@code ParentRowStrategy} — IT-3).
 *
 * <p>Policy lives here because graph, generation and planner all need it
 * (plan §3.3); generator implementations arrive in {@code core.generation} (IT-4).
 */
package io.github.markellowww.kwombo.core.spi;
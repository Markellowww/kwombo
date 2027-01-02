/**
 * Shared CHECK-expression grammar helpers used by BOTH the introspection layer
 * (column attribution, IT-2) and the generation layer ({@code SimpleCheckParser}, IT-4).
 *
 * <p>Extracted in IT-4 (lesson №15) so the literal/cast grammar is defined once:
 * the extended cast forms (typmod casts {@code ::numeric(10,2)}, parenthesized casts)
 * must be accepted by attribution and parsing alike. This package holds pure string
 * helpers only — no model, no SPI, no logging.
 */
package io.github.markellowww.kwombo.core.checks;
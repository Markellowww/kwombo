/**
 * Pure domain model of kwombo: immutable records describing a database schema
 * (tables, columns, foreign keys, unique and check constraints).
 *
 * <p>All collections are defensively copied ({@code List.copyOf} / {@code Map.copyOf})
 * in compact constructors; the records depend on the JDK only.
 */
package io.github.markellowww.kwombo.model;
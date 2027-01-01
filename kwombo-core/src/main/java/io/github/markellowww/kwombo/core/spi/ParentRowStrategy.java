package io.github.markellowww.kwombo.core.spi;

/**
 * How many parent rows the planner generates for a batch of child rows (plan §3.3, §7 IT-5).
 */
public enum ParentRowStrategy {

    /** One shared parent row per batch: every child FK points to the same parent row. */
    ONE_SHARED,

    /** One parent row per child row: each child FK points to its own parent row. */
    ONE_PER_CHILD
}
package org.peekaboot.backend.sqlstudio.plan;

/** What a reader knows about a step and the numbers do not show. */
public enum PlanTrait {
    /** Pairs every row of one input with every row of the other, both of more than one row. */
    JOIN_WITHOUT_CONDITION,
    /** A sort or a hash that did not fit in memory. */
    SPILLED_TO_DISK,
    TEMPORARY_TABLE,
    /**
     * The step above may stop asking for rows, as a limit does, so fewer than estimated say nothing. A reader sets it
     * on every step the limit reaches, down to one that reads all its input first, as a sort does.
     */
    MAY_STOP_EARLY,
    /**
     * No statistics stand behind its estimate, a function's rows for one. A reader sets it on that step alone, and the
     * findings keep quiet about the steps above it too.
     */
    ESTIMATE_IS_A_GUESS,
    /** Its actual rows include some it was asked for more than once. */
    COUNTS_ROWS_AGAIN,
    /** Its own time is spent waiting for parallel processes. */
    WAITS_FOR_PROCESSES
}

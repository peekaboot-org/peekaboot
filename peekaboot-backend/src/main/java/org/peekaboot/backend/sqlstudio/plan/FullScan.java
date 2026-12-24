package org.peekaboot.backend.sqlstudio.plan;

import org.jspecify.annotations.Nullable;

/**
 * What a step does that reads a table without an index, expected or measured. A value the plan does not tell is null.
 *
 * @param rowsRead rows one pass reads, before any filter and by all parallel processes together; without measured rows
 *     null for a scan that may stop early
 * @param rowsAtMost an upper bound of what one pass reads: the rows of the whole table as the statistics count them,
 *     null for a scan that was measured. Only the rule for repeated scans may use it, in place of an unknown
 *     {@code rowsRead}: a scan that may stop early reads less, so the other rules would warn of rows nobody reads
 * @param rowsKept rows of one pass that are left after the filter
 * @param passes how often the scan runs, once for each row of a nested loop or of the step its subquery belongs to;
 *     null for a scan nothing repeats
 */
public record FullScan(
        @Nullable Double rowsRead,
        @Nullable Double rowsAtMost,
        @Nullable Double rowsKept,
        @Nullable Double passes) {}

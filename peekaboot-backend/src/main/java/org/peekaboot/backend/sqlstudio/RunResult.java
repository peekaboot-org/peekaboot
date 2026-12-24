package org.peekaboot.backend.sqlstudio;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What a statement answered and what became of its transaction.
 *
 * @param rows        a null cell is SQL's NULL
 * @param moreRows    whether the statement has rows beyond these
 * @param cutBySize   whether their size is why the rows end here
 * @param updateCount null where the statement answered with rows, and -1 where no rows are counted, as for DDL
 */
public record RunResult(
        List<Column> columns,
        List<List<@Nullable Cell>> rows,
        boolean moreRows,
        boolean cutBySize,
        @Nullable Long updateCount,
        Outcome outcome,
        long durationMs,
        List<String> warnings) {

    RunResult notRolledBack() {
        return new RunResult(
                columns, rows, moreRows, cutBySize, updateCount, Outcome.NOT_ROLLED_BACK, durationMs, warnings);
    }

    /** {@code type} is the driver's own name for it. */
    public record Column(String name, String type) {}

    /** {@code text} is null for a binary value, which has {@code binaryBytes}, its size, instead. */
    public record Cell(
            @Nullable String text, boolean cut, @Nullable Long binaryBytes) {}

    public enum Outcome {
        /** A query's rows, with nothing committed. */
        READ,
        ROLLED_BACK,
        /** The rollback left a change to a table that takes no part in transactions. */
        NOT_ROLLED_BACK,
        COMMITTED
    }
}

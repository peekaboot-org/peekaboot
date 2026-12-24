package org.peekaboot.backend.sqlstudio.plan;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A database's plan of a statement.
 *
 * @param root null where only the text could be had
 * @param raw the plan as the database wrote it
 * @param timings whether the statement ran, so that the plan holds what happened beside what was expected
 */
public record StatementPlan(@Nullable PlanNode root, String raw, List<Finding> findings, boolean timings) {

    static StatementPlan of(PlanNode root, String raw, boolean timings) {
        return new StatementPlan(root, raw, PlanFindings.of(root), timings);
    }

    static StatementPlan rawOnly(String raw, boolean timings) {
        return new StatementPlan(null, raw, List.of(), timings);
    }
}

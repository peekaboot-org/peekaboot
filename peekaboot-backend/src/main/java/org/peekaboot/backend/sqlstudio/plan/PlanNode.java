package org.peekaboot.backend.sqlstudio.plan;

import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One step of a plan in words no database owns. A value the plan does not tell is null.
 *
 * @param id unique within the plan
 * @param target what the step works on, a table for one
 * @param estimatedRows rows expected from all loops together, or from one loop where {@code loops} is null or 0
 * @param actualRows rows from all loops together
 * @param loops how often the step ran; null when the statement did not run
 * @param cost the database's own measure, its children's included, for one loop
 * @param timeMs time of all loops together by the clock, its children's included; processes that work side by side
 *     count once
 * @param ownTimeMs the same without the time of any other step, wherever that is in the tree; null for all steps
 *     where it cannot be told for one
 * @param fullScan null for a step that does not read a whole table
 * @param collectedRows rows that go into its temporary table in all loops together, expected or measured; null
 *     for a step without one
 */
public record PlanNode(
        int id,
        String operation,
        @Nullable String target,
        @Nullable String condition,
        @Nullable Double estimatedRows,
        @Nullable Double actualRows,
        @Nullable Double loops,
        @Nullable Double cost,
        @Nullable Double timeMs,
        @Nullable Double ownTimeMs,
        @Nullable FullScan fullScan,
        @Nullable Bounds collectedRows,
        Set<PlanTrait> traits,
        List<PlanNode> children) {}

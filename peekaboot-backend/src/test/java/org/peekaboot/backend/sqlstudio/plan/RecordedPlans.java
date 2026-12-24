package org.peekaboot.backend.sqlstudio.plan;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.stream.Stream;

/** Plans as a real server wrote them, and the way around in what a reader makes of them. */
final class RecordedPlans {

    private RecordedPlans() {}

    static String recorded(String file) {
        return read("/sqlstudio/plans/" + file + ".json");
    }

    static String read(String resource) {
        try (InputStream in = RecordedPlans.class.getResourceAsStream(resource)) {
            return new String(Objects.requireNonNull(in, resource).readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    static PlanNode root(StatementPlan plan) {
        return Objects.requireNonNull(plan.root(), "the plan was not read");
    }

    /** The step and all below it. */
    static Stream<PlanNode> steps(PlanNode step) {
        return Stream.concat(Stream.of(step), step.children().stream().flatMap(RecordedPlans::steps));
    }

    /** The step {@code finding} is about. */
    static PlanNode stepOf(Finding finding, StatementPlan plan) {
        return steps(root(plan))
                .filter(step -> step.id() == finding.nodeId())
                .findFirst()
                .orElseThrow();
    }
}

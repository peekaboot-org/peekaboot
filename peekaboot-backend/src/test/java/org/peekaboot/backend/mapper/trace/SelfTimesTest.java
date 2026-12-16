package org.peekaboot.backend.mapper.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.Spans.jdbcConnection;
import static org.peekaboot.backend.testsupport.Spans.span;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.tracing.event.SpanData;

class SelfTimesTest {

    private static SpanData.Event event(String name, long atMs) {
        return new SpanData.Event(name, Instant.EPOCH.plusMillis(atMs));
    }

    @Test
    void aSpanWithoutChildrenIsAllSelfTime() {
        assertThat(SelfTimes.selfMs(span("p").at(0, 100).build(), List.of())).isEqualTo(100);
    }

    @Test
    void sequentialChildrenEachTakeTheirShare() {
        SpanData parent = span("p").at(0, 100).build();

        long selfMs = SelfTimes.selfMs(
                parent,
                List.of(span("a").at(10, 20).build(), span("b").at(50, 30).build()));

        assertThat(selfMs).isEqualTo(50);
    }

    /** Parallel children cover the same wall-clock time once, so concurrent work is not subtracted twice. */
    @Test
    void overlappingChildrenCountOnce() {
        SpanData parent = span("p").at(0, 100).build();

        long selfMs = SelfTimes.selfMs(
                parent,
                List.of(span("a").at(10, 50).build(), span("b").at(30, 50).build()));

        assertThat(selfMs).isEqualTo(30);
    }

    /** A child running wholly inside another adds no time the outer one has not already covered. */
    @Test
    void aChildInsideAnotherCountsOnce() {
        SpanData parent = span("p").at(0, 100).build();

        long selfMs = SelfTimes.selfMs(
                parent,
                List.of(
                        span("outer").at(10, 80).build(),
                        span("inner").at(20, 10).build()));

        assertThat(selfMs).isEqualTo(20);
    }

    /** An async child that starts after its parent ended covers none of the parent's time. */
    @Test
    void aChildOutsideItsParentsWindowCoversNothing() {
        SpanData parent = span("p").at(0, 100).build();

        long selfMs = SelfTimes.selfMs(parent, List.of(span("later").at(150, 20).build()));

        assertThat(selfMs).isEqualTo(100);
    }

    /** An async child that outlives its parent, or a clock skew that starts one early, covers only the part inside the parent. */
    @Test
    void aChildIsClippedToItsParentsWindow() {
        SpanData parent = span("p").at(100, 100).build();

        long selfMs = SelfTimes.selfMs(
                parent,
                List.of(
                        span("early").at(50, 80).build(),
                        span("late").at(180, 500).build()));

        assertThat(selfMs).isEqualTo(50);
    }

    @Test
    void aSpanWithoutBothEndsHasNoSelfTime() {
        SpanData unended =
                new SpanData("trace1", "p", null, false, "op", null, null, null, Map.of(), List.of(), null, 1);

        assertThat(SelfTimes.selfMs(unended, List.of(span("a").at(0, 10).build())))
                .isZero();
    }

    /** Sub-millisecond gaps add up before the result is cut to milliseconds, as the duration itself is. */
    @Test
    void addsUpGapsBeforeCuttingToMilliseconds() {
        SpanData parent = span("p").at(Instant.EPOCH, Duration.ofMillis(3)).build();
        SpanData child = span("c")
                .at(Instant.EPOCH.plusNanos(600_000), Duration.ofNanos(1_800_000))
                .build();

        assertThat(SelfTimes.selfMs(parent, List.of(child))).isEqualTo(1);
    }

    /** The transaction a connection was held for is the parent's work, and without events it has no edge to cover. */
    @Test
    void aConnectionChildLeavesItsParentsTimeToTheParent() {
        SpanData parent = span("p").at(0, 100).build();

        long selfMs = SelfTimes.selfMs(
                parent, List.of(jdbcConnection("c").parent("p").at(5, 90).build()));

        assertThat(selfMs).isEqualTo(100);
    }

    @Test
    void statementsBesideAConnectionStillCoverTheirParent() {
        SpanData parent = span("p").at(0, 100).build();

        long selfMs = SelfTimes.selfMs(
                parent,
                List.of(
                        jdbcConnection("c").parent("p").at(5, 90).build(),
                        span("statement").parent("p").at(40, 10).build()));

        assertThat(selfMs).isEqualTo(90);
    }

    /** A request starved of pooled connections shows the wait on its connection, and only there. */
    @Test
    void aPoolWaitCountsForTheConnectionNotItsParent() {
        SpanData parent = span("p").at(0, 100).build();
        SpanData connection = jdbcConnection("c")
                .parent("p")
                .at(0, 100)
                .events(List.of(event("acquired", 40), event("commit", 90)))
                .build();

        assertThat(SelfTimes.selfMs(parent, List.of(connection))).isEqualTo(50);
        assertThat(SelfTimes.selfMs(connection, List.of())).isEqualTo(50);
    }

    @Test
    void statementsBesideAConnectionCoverTheirParentWithItsEdges() {
        SpanData parent = span("p").at(0, 100).build();
        SpanData connection = jdbcConnection("c")
                .parent("p")
                .at(0, 100)
                .events(List.of(event("acquired", 40), event("commit", 90)))
                .build();
        SpanData statement = span("statement").parent("p").at(50, 10).build();

        assertThat(SelfTimes.selfMs(parent, List.of(connection, statement))).isEqualTo(40);
    }

    /** An event stamped outside its connection, as a skewed clock may leave it, covers no more of the parent than the connection ran. */
    @Test
    void aConnectionsEdgesStayInsideItsOwnWindow() {
        SpanData parent = span("p").at(0, 100).build();
        SpanData acquiredLate = jdbcConnection("late")
                .parent("p")
                .at(10, 20)
                .events(List.of(event("acquired", 50)))
                .build();
        SpanData committedEarly = jdbcConnection("early")
                .parent("p")
                .at(60, 20)
                .events(List.of(event("commit", 40)))
                .build();

        assertThat(SelfTimes.selfMs(parent, List.of(acquiredLate, committedEarly)))
                .isEqualTo(60);
    }

    @Test
    void aConnectionsSelfTimeIsItsPoolWaitPlusItsCommitTail() {
        SpanData connection = jdbcConnection("c")
                .at(0, 138)
                .events(List.of(event("acquired", 4), event("commit", 137)))
                .build();

        assertThat(SelfTimes.selfMs(connection, List.of())).isEqualTo(5);
    }

    @Test
    void aRollbackEndsTheTailLikeACommit() {
        SpanData connection = jdbcConnection("c")
                .at(0, 100)
                .events(List.of(event("acquired", 2), event("rollback", 98)))
                .build();

        assertThat(SelfTimes.selfMs(connection, List.of())).isEqualTo(4);
    }

    /** Pins first-acquire and last-commit; datasource-micrometer records one acquire per connection span. */
    @Test
    void theWaitEndsAtTheFirstAcquireAndTheTailStartsAtTheLastCommit() {
        SpanData connection = jdbcConnection("c")
                .at(0, 100)
                .events(List.of(event("acquired", 3), event("commit", 40), event("acquired", 50), event("commit", 95)))
                .build();

        assertThat(SelfTimes.selfMs(connection, List.of())).isEqualTo(8);
    }

    @Test
    void aConnectionWithoutEventsHasNoSelfTime() {
        SpanData connection = jdbcConnection("c").at(0, 100).build();

        assertThat(SelfTimes.selfMs(connection, List.of())).isZero();
    }

    @Test
    void aConnectionWithOnlyACommitCountsOnlyItsTail() {
        SpanData connection = jdbcConnection("c")
                .at(0, 100)
                .events(List.of(event("commit", 90)))
                .build();

        assertThat(SelfTimes.selfMs(connection, List.of())).isEqualTo(10);
    }

    @Test
    void eventsOutsideTheConnectionsWindowAreClipped() {
        SpanData connection = jdbcConnection("c")
                .at(0, 100)
                .events(List.of(event("acquired", -5), event("commit", 120)))
                .build();

        assertThat(SelfTimes.selfMs(connection, List.of())).isZero();
    }

    /** An acquire stamped after a commit, as a skewed clock may leave them, counts no more than the whole connection. */
    @Test
    void aConnectionsSelfTimeNeverExceedsItsDuration() {
        SpanData connection = jdbcConnection("c")
                .at(0, 100)
                .events(List.of(event("commit", 10), event("acquired", 90)))
                .build();

        assertThat(SelfTimes.selfMs(connection, List.of())).isEqualTo(100);
    }

    @Test
    void aConnectionIgnoresItsOwnChildren() {
        SpanData connection = jdbcConnection("c")
                .at(0, 100)
                .events(List.of(event("acquired", 10)))
                .build();

        long selfMs = SelfTimes.selfMs(
                connection, List.of(span("child").parent("c").at(20, 60).build()));

        assertThat(selfMs).isEqualTo(10);
    }

    private static List<SpanData> liftedWith(List<SpanData> children, SpanData... descendants) {
        Map<String, List<SpanData>> byParentId = new HashMap<>();
        for (SpanData descendant : descendants) {
            byParentId
                    .computeIfAbsent(descendant.parentId(), id -> new ArrayList<>())
                    .add(descendant);
        }
        return SelfTimes.liftingConnectionChildren(children, byParentId);
    }

    /** The shape datasource-micrometer gives once statements nest under their connection. */
    @Test
    void statementsUnderAConnectionCoverTheirGrandparentAsIfBesideIt() {
        SpanData parent = span("p").at(0, 100).build();
        SpanData connection = jdbcConnection("c")
                .parent("p")
                .at(0, 100)
                .events(List.of(event("acquired", 40), event("commit", 90)))
                .build();
        SpanData statement = span("statement").parent("c").at(50, 10).build();

        long nested = SelfTimes.selfMs(parent, liftedWith(List.of(connection), statement));
        long beside = SelfTimes.selfMs(
                parent,
                List.of(connection, span("statement").parent("p").at(50, 10).build()));

        assertThat(nested).isEqualTo(40);
        assertThat(nested).isEqualTo(beside);
    }

    @Test
    void childrenOfOtherChildrenStayWhereTheyAre() {
        SpanData loop = span("loop").parent("p").at(0, 50).build();
        SpanData inner = span("inner").parent("loop").at(10, 10).build();

        assertThat(liftedWith(List.of(loop), inner)).containsExactly(loop);
    }
}

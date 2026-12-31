package org.peekaboot.backend.systems;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TraceLinksTest {

    private static final String RUN = "2026-12-30T08:00:00Z";

    private final TraceLinks links = new TraceLinks(Instant.parse(RUN));

    @Test
    void anOutgoingSystemLinksBySystemAndRun() {
        TraceLinks.Links system = links.system("orders-db");

        assertThat(system.traces()).isEqualTo(Map.of("system", "orders-db", "run", RUN));
        assertThat(system.failedTraces()).isEqualTo(Map.of("failedSystem", "orders-db", "run", RUN));
    }

    @Test
    void aRouteLinksByRouteAndRun() {
        TraceLinks.Links route = links.route("/persons/{id}");

        assertThat(route.traces()).isEqualTo(Map.of("route", "/persons/{id}", "run", RUN));
        assertThat(route.failedTraces()).isEqualTo(Map.of("route", "/persons/{id}", "outcome", "ERROR", "run", RUN));
    }

    @Test
    void theHttpApiLinksByItsRootType() {
        TraceLinks.Links api = links.httpApi();

        assertThat(api.traces()).isEqualTo(Map.of("rootActionType", "HTTP_REQUEST", "run", RUN));
        assertThat(api.failedTraces())
                .isEqualTo(Map.of("rootActionType", "HTTP_REQUEST", "outcome", "ERROR", "run", RUN));
    }

    @Test
    void scheduledTasksLinkByTheirRootType() {
        TraceLinks.Links scheduled = links.scheduled();

        assertThat(scheduled.traces()).isEqualTo(Map.of("rootActionType", "SCHEDULED_JOB", "run", RUN));
        assertThat(scheduled.failedTraces())
                .isEqualTo(Map.of("rootActionType", "SCHEDULED_JOB", "outcome", "ERROR", "run", RUN));
    }

    @Test
    void aBrokersConsumedMessagesLinkByTheBrokerAndTheRun() {
        TraceLinks.Links consumed = links.consumedFrom("Kafka");

        assertThat(consumed.traces()).isEqualTo(Map.of("consumedFrom", "Kafka", "run", RUN));
        assertThat(consumed.failedTraces()).isEqualTo(Map.of("failedConsumedFrom", "Kafka", "run", RUN));
    }

    /** The running app before it reported ready has no start to name, and its traces carry none either. */
    @Test
    void withoutARunStartTheLinksNameNoRun() {
        TraceLinks.Links system = new TraceLinks(null).system("orders-db");

        assertThat(system.traces()).isEqualTo(Map.of("system", "orders-db"));
        assertThat(system.failedTraces()).isEqualTo(Map.of("failedSystem", "orders-db"));
    }
}

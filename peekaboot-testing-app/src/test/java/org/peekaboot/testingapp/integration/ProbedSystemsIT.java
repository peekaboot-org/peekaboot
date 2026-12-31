package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

/**
 * A health probe is no traffic of the app. The statement its database check runs is neither counted nor stored, so
 * no system reads calls that no stored trace holds. The run counters never reset, so the class has a context of its
 * own, and what the migrations at startup counted is the baseline.
 */
@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            CallSpansContract.MESSAGING_ON,
            CallSpansContract.CACHE_ON,
            // makes Boot's database health check run this statement, as a pool with a validation query does
            "spring.datasource.hikari.connection-test-query=select 1",
            "peekaboot.it.context=probed-systems"
        })
@ActiveProfiles("test")
class ProbedSystemsIT extends TestingAppITBase implements MessagingSidecars, ProfileServiceSidecar, CallTargetSidecars {

    private static final String SYSTEMS = "/peekaboot/api/systems?window=run";

    private Map<String, Long> callsPerSystem() {
        Map<String, Long> calls = new LinkedHashMap<>();
        for (JsonNode system : api.getJson(SYSTEMS).path("outgoing")) {
            calls.put(
                    system.path("name").asString(), system.at("/traffic/calls").asLong());
        }
        return calls;
    }

    /**
     * Sends a request that calls no system and waits until it is stored. The exporter sends spans in the order they
     * end, so every span that ended before that request is counted by then.
     */
    private void awaitEarlierSpansExported() {
        traces.awaitTrace(traces.get("/"), TraceApiClient.ROOT_SPAN_EXPORTED);
    }

    @Test
    void aHealthProbeIsNoCallToTheSystemsItChecks() {
        awaitEarlierSpansExported();
        Map<String, Long> before = callsPerSystem();
        assertThat(before).containsKey("orders-db");

        assertThat(api.statusOf("/actuator/health").value()).isEqualTo(200);
        awaitEarlierSpansExported();

        assertThat(callsPerSystem()).isEqualTo(before);
    }
}

package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

@Tag("otel-conventions")
@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            CallSpansContract.MESSAGING_ON,
            CallSpansContract.CACHE_ON,
            "management.observations.conventions=open-telemetry"
        })
@ActiveProfiles("test")
class OpenTelemetryCallSpansIT extends CallSpansContract {

    @Override
    protected boolean serverSpanHasOpenTelemetryNames() {
        return BootLine.isAtLeast(4, 2);
    }

    @Override
    protected void assertConventionIsActive() {
        if (!BootLine.isAtLeast(4, 2)) {
            return;
        }
        JsonNode rootTags = traces.awaitTrace(traces.get("/persons"), TraceApiClient.ROOT_SPAN_EXPORTED)
                .path("data")
                .path("rootSpan")
                .path("tags");
        assertThat(rootTags.has("http.request.method"))
                .as("root span tags %s", rootTags)
                .isTrue();
        assertThat(rootTags.has("method")).as("root span tags %s", rootTags).isFalse();
    }
}

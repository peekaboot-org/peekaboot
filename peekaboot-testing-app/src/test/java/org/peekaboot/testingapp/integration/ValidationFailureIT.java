package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.tracing.tags.ValidationTags;
import org.peekaboot.fixtures.ValidationFixtureController;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import tools.jackson.databind.JsonNode;

/** A form answered with its validation errors is worth an info issue on its handler, never a failure of the trace. */
class ValidationFailureIT extends TestingAppITBase {

    private static final String REJECTED_NICKNAME = "pk-rejected-42";

    private static final String HANDLER = "ValidationFixtureController.submit";

    private JsonNode submit(String nickname, String city) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("nickname", nickname);
        form.add("city", city);
        ResponseEntity<String> response = api.postForm(ValidationFixtureController.PATH, form);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        String traceId = TraceApiClient.traceIdOf(response.getHeaders());
        return traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);
    }

    private static List<String> reasonKinds(JsonNode trace) {
        return trace.path("summary")
                .path("reasons")
                .valueStream()
                .map(reason -> reason.path("kind").asString())
                .toList();
    }

    private static List<JsonNode> validationIssues(JsonNode trace) {
        return trace.path("summary")
                .path("issues")
                .valueStream()
                .filter(issue -> "VALIDATION_FAILED".equals(issue.path("type").asString()))
                .toList();
    }

    @Test
    void anInvalidFormSubmitIsAnInfoIssueAndNoFailure() {
        JsonNode trace = submit(REJECTED_NICKNAME, "");
        String traceId = TraceApiClient.traceId(trace);

        assertThat(trace.path("summary").path("outcome").asString()).isEqualTo("OK");
        assertThat(reasonKinds(trace)).doesNotContain("EXCEPTION", "ERROR_LOG");
        assertThat(trace.path("summary").path("buckets").valueStream().map(JsonNode::asString))
                .doesNotContain("ERRORS");
        assertThat(traces.listedTraceIds("bucket=errors")).doesNotContain(traceId);

        JsonNode handler = SpanTree.spansNamed(trace, HANDLER).getFirst();
        assertThat(validationIssues(trace)).singleElement().satisfies(issue -> {
            assertThat(issue.path("severity").asString()).isEqualTo("info");
            assertThat(issue.path("value").asLong()).isEqualTo(2);
            assertThat(issue.path("unit").asString()).isEqualTo("errors");
            assertThat(issue.path("spanId").asString()).isEqualTo(SpanTree.spanId(handler));
        });
        JsonNode tags = handler.path("tags");
        assertThat(tags.path(ValidationTags.OBJECTS).asString()).isEqualTo("fixtureForm");
        assertThat(tags.path(ValidationTags.FIELDS).asString()).isEqualTo("city,nickname");
        assertThat(tags.path(ValidationTags.CODES).asString()).isEqualTo("NotBlank,Size");
        assertThat(tags.toString()).doesNotContain(REJECTED_NICKNAME);
        assertThat(trace.path("summary").path("issues").valueStream())
                .extracting(issue -> issue.path("message").asString())
                .noneMatch(message -> message.contains(REJECTED_NICKNAME));
    }

    /** The route's issue counts take the request in, as they do every other issue type. */
    @Test
    void anInvalidFormSubmitCountsOnItsRoute() {
        submit(REJECTED_NICKNAME, "");

        JsonNode route = api.getJson("/peekaboot/api/routes")
                .path("routes")
                .valueStream()
                .filter(row -> "POST".equals(row.path("method").asString())
                        && ValidationFixtureController.PATH.equals(
                                row.path("route").asString()))
                .findFirst()
                .orElseThrow();
        assertThat(route.path("issueCounts").path("VALIDATION_FAILED").asInt()).isPositive();
    }

    @Test
    void aValidFormSubmitRaisesNoIssue() {
        JsonNode trace = submit("ada", "Berlin");

        assertThat(SpanTree.spansNamed(trace, HANDLER)).hasSize(1);
        assertThat(SpanTree.issuesOfType(trace, "VALIDATION_FAILED")).isEmpty();
    }
}

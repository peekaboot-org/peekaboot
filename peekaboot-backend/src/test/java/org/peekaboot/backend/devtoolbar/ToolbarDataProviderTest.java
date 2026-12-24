package org.peekaboot.backend.devtoolbar;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.config.PeekabootJson;
import org.peekaboot.backend.domain.features.Features;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import tools.jackson.databind.JsonNode;

class ToolbarDataProviderTest {

    PeekabootTracingProperties tracingProperties;
    ToolbarDataProvider provider;

    @BeforeEach
    void setUp() {
        tracingProperties = new PeekabootTracingProperties();
        provider = new ToolbarDataProvider(tracingProperties, new MaskingEngine(), false);
    }

    @Test
    void generatesValidJson() {
        String json = provider.getToolbarSummaryJson("/peekaboot", "POST", "/api/data", 201, "trace123");

        JsonNode parsed = PeekabootJson.MAPPER.readTree(json);
        assertThat(parsed.path("basePath").asString()).isEqualTo("/peekaboot");
        assertThat(parsed.path("method").asString()).isEqualTo("POST");
        assertThat(parsed.path("path").asString()).isEqualTo("/api/data");
        assertThat(parsed.path("status").asInt()).isEqualTo(201);
        assertThat(parsed.path("traceId").asString()).isEqualTo("trace123");
    }

    @Test
    void theBarsPathIsMasked() {
        String json =
                provider.getToolbarSummaryJson("/peekaboot", "GET", "/owners/11;jsessionid=9CFD71EF", 200, "trace123");

        assertThat(PeekabootJson.MAPPER.readTree(json).path("path").asString())
                .isEqualTo("/owners/11;jsessionid=******");
    }

    /** A request served outside any span (tracing off, an excluded path) still gets a bar; the key is there, null. */
    @Test
    void carriesAMissingTraceIdAsJsonNull() {
        String json = provider.getToolbarSummaryJson("/peekaboot", "GET", "/users", 200, null);

        JsonNode parsed = PeekabootJson.MAPPER.readTree(json);
        assertThat(parsed.has("traceId")).isTrue();
        assertThat(parsed.path("traceId").isNull()).isTrue();
    }

    @Test
    void escapesAngleBracketsToPreventScriptTagBreakout() {
        // The JSON is embedded verbatim inside a <script> tag; a literal
        // </script> in the payload would terminate the tag and inject markup.
        String json = provider.getToolbarSummaryJson(
                "/peekaboot", "GET", "/foo</script><script>alert(1)</script>", 200, null);

        assertThat(json).doesNotContainIgnoringCase("</script>");
        assertThat(json).contains("\\u003c/script\\u003e");
    }

    /** The blob is encoded with the page's charset, and a script element decodes no character reference. */
    @Test
    void escapesNonAsciiCharactersAndStillReadsBackTheSame() {
        String json = provider.getToolbarSummaryJson("/peekaboot", "GET", "/café", 200, null);

        assertThat(json).matches("\\p{ASCII}*");
        assertThat(PeekabootJson.MAPPER.readTree(json).path("path").asString()).isEqualTo("/café");
    }

    /** The base path is whatever the filter resolved for this request - context path included. */
    @Test
    void carriesTheBasePathItIsGiven() {
        assertThat(provider.getToolbarSummaryJson("/app/peekaboot", "GET", "/app/users", 200, null))
                .contains("\"basePath\":\"/app/peekaboot\"");
        assertThat(provider.getIdleModeJson("/app/peekaboot", List.of())).contains("\"basePath\":\"/app/peekaboot\"");
    }

    @Test
    void generatesIdleModeJson() {
        JsonNode parsed = PeekabootJson.MAPPER.readTree(
                provider.getIdleModeJson("/peekaboot", List.of("/swagger-ui/", "/v3/api-docs")));

        assertThat(parsed.path("idle").asBoolean()).isTrue();
        assertThat(parsed.path("basePath").asString()).isEqualTo("/peekaboot");
        assertThat(parsed.path("ignoredPathPrefixes").valueStream().map(JsonNode::asString))
                .containsExactly("/swagger-ui/", "/v3/api-docs");
    }

    /** The overlay the bar opens colours by these, so they have to be the configured ones, in both modes. */
    @Test
    void carriesTheEffectiveThresholds() {
        tracingProperties.setSlowSpanThreshold(Duration.ofMillis(250));
        tracingProperties.setVerySlowSpanThreshold(Duration.ofMillis(900));
        tracingProperties.setSlowQueryThreshold(Duration.ofMillis(75));

        for (String json : new String[] {
            provider.getToolbarSummaryJson("/peekaboot", "GET", "/users", 200, null),
            provider.getIdleModeJson("/peekaboot", List.of())
        }) {
            JsonNode features = PeekabootJson.MAPPER.readTree(json).path("features");
            assertThat(features.path("slowSpanThresholdMs").asLong()).isEqualTo(250L);
            assertThat(features.path("verySlowSpanThresholdMs").asLong()).isEqualTo(900L);
            assertThat(features.path("slowQueryThresholdMs").asLong()).isEqualTo(75L);
            assertThat(features.path("maskLiteral").asString()).isEqualTo(MaskingEngine.MASK_LITERAL);
        }
    }

    /** The overlay offers a query to SQL Studio by this, so an application without the feature must read false. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void saysInBothModesWhetherSqlStudioIsServed(boolean served) {
        ToolbarDataProvider either = new ToolbarDataProvider(tracingProperties, new MaskingEngine(), served);

        for (String json : new String[] {
            either.getToolbarSummaryJson("/peekaboot", "GET", "/users", 200, null),
            either.getIdleModeJson("/peekaboot", List.of())
        }) {
            JsonNode sqlStudio =
                    PeekabootJson.MAPPER.readTree(json).path("features").path("sqlStudio");
            assertThat(sqlStudio.isBoolean()).isTrue();
            assertThat(sqlStudio.asBoolean()).isEqualTo(served);
        }
    }

    /** The overlay reads the blob's features as it reads /api/features, so every name has to be one that endpoint publishes. */
    @Test
    void namesEachFeatureAsTheFeaturesEndpointDoes() {
        List<String> published = Arrays.stream(Features.class.getRecordComponents())
                .map(RecordComponent::getName)
                .toList();

        assertThat(Arrays.stream(ToolbarDataProvider.ToolbarFeatures.class.getRecordComponents())
                        .map(RecordComponent::getName))
                .isSubsetOf(published);
    }
}

package org.peekaboot.backend.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.SpanNodes.node;

import io.micrometer.tracing.Span;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.config.PeekabootJson;
import org.peekaboot.backend.domain.api.IssueSeverity;
import org.peekaboot.backend.domain.trace.call.Attributed;
import org.peekaboot.backend.domain.trace.call.DataStoreTarget;
import org.peekaboot.backend.domain.trace.call.HttpTarget;

/** The enums and the typed tag map replaced strings the frontend already reads; the JSON must not have moved. */
class TraceWireFormatTest {

    @Test
    void spanStatusSerialisesAsItsUpperCaseName() {
        String json = PeekabootJson.MAPPER.writeValueAsString(
                node("s1").status(SpanStatus.ERROR).build());

        assertThat(json).contains("\"status\":\"ERROR\"");
    }

    @Test
    void spanKindSerialisesAsItsNameAndTagsAsAPlainObject() {
        String json = PeekabootJson.MAPPER.writeValueAsString(node("s1")
                .kind(Span.Kind.CLIENT)
                .tags(Map.of("db.system", "postgresql"))
                .build());

        assertThat(json).contains("\"kind\":\"CLIENT\"").contains("\"tags\":{\"db.system\":\"postgresql\"}");
    }

    @Test
    void callTypeSerialisesAsItsUpperCaseName() {
        String json = PeekabootJson.MAPPER.writeValueAsString(
                node("s1").callType(CallType.SQL).build());

        assertThat(json).contains("\"callType\":\"SQL\"");
    }

    @Test
    void aCallTargetSerialisesEveryValueWithItsOrigin() {
        HttpTarget target = new HttpTarget(
                Attributed.fromSpan("GET"),
                Attributed.fromSpan("http://httpbin:8080"),
                Attributed.fromSpan("/anything"),
                Attributed.fromSpan(List.of(new HttpTarget.Parameter("email", "j@example.com"))));

        String json = PeekabootJson.MAPPER.writeValueAsString(
                node("s1").callType(CallType.OUTGOING).call(target).build());

        assertThat(json)
                .contains("\"method\":{\"value\":\"GET\",\"origin\":\"SPAN\"}")
                .contains("\"baseUrl\":{\"value\":\"http://httpbin:8080\",\"origin\":\"SPAN\"}")
                .contains("\"query\":{\"value\":[{\"name\":\"email\",\"value\":\"j@example.com\"}],"
                        + "\"origin\":\"SPAN\"}");
    }

    @Test
    void aTargetWithAMissingValueServesItAsNull() {
        String json = PeekabootJson.MAPPER.writeValueAsString(node("s1")
                .call(new DataStoreTarget(null, null, Attributed.fromSpan(2)))
                .build());

        assertThat(json).contains("\"hosts\":null").contains("\"database\":{\"value\":2,\"origin\":\"SPAN\"}");
    }

    @Test
    void aSpanWithoutATargetServesNullCall() {
        String json = PeekabootJson.MAPPER.writeValueAsString(node("s1").build());

        assertThat(json).contains("\"call\":null");
    }

    @Test
    void issueSeveritySerialisesAsTheLowerCaseWord() {
        String json = PeekabootJson.MAPPER.writeValueAsString(List.of(
                new SpanIssue(IssueType.SLOW, IssueSeverity.WARNING, "s1", 150, 100, IssueUnit.MS, "Slow."),
                new SpanIssue(IssueType.VERY_SLOW, IssueSeverity.ERROR, "s2", 600, 500, IssueUnit.MS, "Very slow.")));

        assertThat(json).contains("\"severity\":\"warning\"").contains("\"severity\":\"error\"");
    }

    @Test
    void infoSeverityAndErrorsUnitSerialiseAsTheirWords() {
        String json = PeekabootJson.MAPPER.writeValueAsString(new SpanIssue(
                IssueType.VALIDATION_FAILED, IssueSeverity.INFO, "s1", 2, 1, IssueUnit.ERRORS, "Invalid."));

        assertThat(json).contains("\"severity\":\"info\"").contains("\"unit\":\"errors\"");
    }

    @Test
    void queryCountsKeepSqlApartFromEachStoresCommandsInOrderOfFirstAppearance() {
        Map<String, Integer> commandCounts = new LinkedHashMap<>();
        commandCounts.put("redis", 2);
        commandCounts.put("mongodb", 1);

        String json = PeekabootJson.MAPPER.writeValueAsString(new TraceSummary.QueryCounts(12, commandCounts, 31L));

        assertThat(json)
                .isEqualTo("{\"count\":12,\"commandCounts\":{\"redis\":2,\"mongodb\":1},\"totalDurationMs\":31}");
    }

    @Test
    void queryCountsServeNoCommandsAsAnEmptyObject() {
        String json = PeekabootJson.MAPPER.writeValueAsString(new TraceSummary.QueryCounts(12, Map.of(), 31L));

        assertThat(json).isEqualTo("{\"count\":12,\"commandCounts\":{},\"totalDurationMs\":31}");
    }

    @Test
    void rowCountSerialisesAsANumber() {
        String json =
                PeekabootJson.MAPPER.writeValueAsString(node("s1").rowCount(3L).build());

        assertThat(json).contains("\"rowCount\":3");
    }

    @Test
    void aConnectionSpanServesItsDataSourceAndAQuerySpanServesNull() {
        String connection = PeekabootJson.MAPPER.writeValueAsString(node("s1")
                .named("connection")
                .tags(Map.of("jdbc.datasource.pool", "orders-db", "jdbc.datasource.name", "proxy"))
                .build());
        String query = PeekabootJson.MAPPER.writeValueAsString(node("s2")
                .kind(Span.Kind.CLIENT)
                .tags(Map.of("db.system", "postgresql", "jdbc.datasource.pool", "orders-db"))
                .build());

        assertThat(connection).contains("\"dataSource\":\"orders-db\"");
        assertThat(query).contains("\"dataSource\":null");
    }
}

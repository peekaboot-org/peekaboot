package org.peekaboot.backend.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.config.PeekabootJson;
import org.peekaboot.backend.domain.api.IssueSeverity;

class ConnectionHeldIssueJsonTest {

    /** A held connection is served with its own fields beside the shared ones, so an agent needs no join. */
    @Test
    void serialisesEveryField() {
        String json = PeekabootJson.MAPPER.writeValueAsString(held("orders-db"));

        assertThat(json)
                .isEqualTo("{\"type\":\"CONNECTION_HELD\",\"severity\":\"warning\",\"spanId\":\"c\","
                        + "\"value\":811,\"threshold\":100,\"unit\":\"ms\",\"message\":\"m\","
                        + "\"dataSource\":\"orders-db\",\"heldMs\":883,\"unusedMs\":811,"
                        + "\"callSpanIds\":[\"a\",\"b\"]}");
    }

    @Test
    void aMissingDataSourceIsNull() {
        String json = PeekabootJson.MAPPER.writeValueAsString(held(null));

        assertThat(json).contains("\"dataSource\":null");
    }

    private static ConnectionHeldIssue held(String dataSource) {
        return new ConnectionHeldIssue(
                IssueType.CONNECTION_HELD,
                IssueSeverity.WARNING,
                "c",
                811,
                100,
                IssueUnit.MS,
                "m",
                dataSource,
                883,
                811,
                List.of("a", "b"));
    }
}

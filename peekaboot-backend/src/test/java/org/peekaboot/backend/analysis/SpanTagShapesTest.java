package org.peekaboot.backend.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class SpanTagShapesTest {

    @Test
    void messagingTagsAreAnyKeyWithTheMessagingPrefix() {
        assertThat(SpanTagShapes.hasMessagingTags(Map.of("messaging.system", "kafka")))
                .isTrue();
        assertThat(SpanTagShapes.hasMessagingTags(Map.of("messaging.destination.name", "orders", "http.method", "GET")))
                .isTrue();
        assertThat(SpanTagShapes.hasMessagingTags(Map.of("http.method", "GET"))).isFalse();
        assertThat(SpanTagShapes.hasMessagingTags(Map.of("not.messaging.system", "kafka")))
                .isFalse();
        assertThat(SpanTagShapes.hasMessagingTags(Map.of())).isFalse();
    }

    @Test
    void scheduledTaskTagsNeedBothKeys() {
        assertThat(SpanTagShapes.hasScheduledTaskTags(Map.of("code.function", "run", "code.namespace", "com.acme.Job")))
                .isTrue();
        assertThat(SpanTagShapes.hasScheduledTaskTags(Map.of("code.function", "run")))
                .isFalse();
        assertThat(SpanTagShapes.hasScheduledTaskTags(Map.of("code.namespace", "com.acme.Job")))
                .isFalse();
        assertThat(SpanTagShapes.hasScheduledTaskTags(Map.of())).isFalse();
    }
}

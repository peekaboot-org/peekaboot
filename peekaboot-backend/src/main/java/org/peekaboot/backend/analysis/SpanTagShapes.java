package org.peekaboot.backend.analysis;

import java.util.Map;
import org.peekaboot.backend.tracing.tags.Tags;

/** Tag shapes that more than one classification of a span reads the same way. */
final class SpanTagShapes {

    static final String CODE_NAMESPACE = "code.namespace";
    static final String CODE_FUNCTION = "code.function";

    private SpanTagShapes() {}

    static boolean hasMessagingTags(Map<String, String> tags) {
        return Tags.anyKeyStartsWith(tags, "messaging.");
    }

    /**
     * Spring's DefaultScheduledTaskObservationConvention is the only convention that sets
     * this exact pair of low-cardinality keys (ScheduledTaskObservationDocumentation.
     * LowCardinalityKeyNames), so their presence together identifies a @Scheduled task
     * span reliably, unlike testing the span's name for "schedule"/"cron"/"timer"/"job".
     */
    static boolean hasScheduledTaskTags(Map<String, String> tags) {
        return tags.containsKey(CODE_FUNCTION) && tags.containsKey(CODE_NAMESPACE);
    }
}

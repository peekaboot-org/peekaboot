package org.peekaboot.backend.actuator.parsed;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The descriptor {@code HealthEndpoint.health()} returns: the aggregate {@code status} at
 * the top and one entry per health contributor under {@code components}. Absent
 * collections bind as empty (see {@link ActuatorResponseParser}).
 */
public record HealthResponse(String status, Map<String, ComponentDescriptor> components) {

    public HealthResponse {
        components = Absent.orEmpty(components);
    }

    /**
     * One contributor: an indicator carries {@code details}, a composite (Spring's
     * {@code db} with two DataSources, or any custom composite) carries its children under
     * {@code components} instead.
     */
    public record ComponentDescriptor(
            String status,
            @Nullable Long durationMs,
            // Boot's own health JSON has no such key, and Jackson refuses a missing primitive
            @JsonSetter(nulls = Nulls.AS_EMPTY) boolean timedOut,
            Map<String, Object> details,
            Map<String, ComponentDescriptor> components) {

        public ComponentDescriptor {
            details = Absent.orEmpty(details);
            components = Absent.orEmpty(components);
        }
    }
}

package org.peekaboot.backend.sqlstudio.plan;

import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/** Access to a plan written as JSON, whose steps leave out what they do not know. */
final class PlanJson {

    private static final Logger log = LoggerFactory.getLogger(PlanJson.class);

    /** Its own mapper, so the host application's Jackson configuration never reaches the database's format. */
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private PlanJson() {}

    /** A missing node where {@code raw} is no JSON. */
    static JsonNode parse(String raw) {
        try {
            return MAPPER.readTree(raw);
        } catch (JacksonException e) {
            log.debug(
                    "The database's plan is not the JSON it should be: {}",
                    e.getClass().getName());
            return MissingNode.getInstance();
        }
    }

    static @Nullable Double number(JsonNode step, String property) {
        JsonNode value = step.path(property);
        return value.isNumber() ? Double.valueOf(value.doubleValue()) : null;
    }

    static @Nullable String text(JsonNode step, String property) {
        JsonNode value = step.path(property);
        return value.isString() ? value.stringValue() : null;
    }

    static boolean isTrue(JsonNode step, String property) {
        return step.path(property).booleanValue(false);
    }

    static Stream<JsonNode> elements(JsonNode array) {
        return array.isArray() ? StreamSupport.stream(array.spliterator(), false) : Stream.empty();
    }

    static @Nullable Double times(@Nullable Double value, @Nullable Double factor) {
        return value == null || factor == null ? null : Double.valueOf(value * factor);
    }
}

package org.peekaboot.backend.tracing.tags;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class TagsTest {

    @Test
    void anIntegerTagReadsAsItsValue() {
        assertThat(Tags.integer(Map.of("count", "42"), "count")).isEqualTo(OptionalInt.of(42));
    }

    @Test
    void anAbsentOrMalformedIntegerTagReadsAsEmpty() {
        assertThat(Tags.integer(Map.of(), "count")).isEmpty();
        assertThat(Tags.integer(Map.of("count", "many"), "count")).isEmpty();
    }
}

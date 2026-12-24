package org.peekaboot.backend.sqlstudio.plan;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import org.junit.jupiter.api.Test;
import org.peekaboot.testsupport.LogCapture;

class PlanJsonTest {

    /** A plan quotes the statement's literals, and so does the parser's message. */
    @Test
    void aPlanThatIsNoJsonStaysOutOfTheLog() {
        try (LogCapture log = LogCapture.attach(PlanJson.class.getName(), Level.DEBUG)) {
            assertThat(PlanJson.parse("hushval").isMissingNode()).isTrue();

            assertThat(log.events()).singleElement().satisfies(event -> {
                assertThat(event.getFormattedMessage()).contains("not the JSON").doesNotContain("hushval");
                assertThat(event.getThrowableProxy()).isNull();
            });
        }
    }
}

package org.peekaboot.backend.tracing.capture;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.security.SecurityPostureListener;
import org.peekaboot.backend.tracing.event.CapturedText;
import org.peekaboot.backend.tracing.event.LogCapturedEvent;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * Drives the appender through a real Logback logger rather than a stubbed
 * {@code ILoggingEvent}, so the MDC snapshot and level resolution are the real ones.
 */
class PeekabootLogbackAppenderTest {

    private static final String TRACE_ID = "cafebabecafebabecafebabecafebabe";
    private static final String SPAN_ID = "deadbeefdeadbeef";

    private LoggerContext loggerContext;
    private Logger logger;
    private PeekabootLogbackAppender appender;
    private List<LogCapturedEvent> captured;
    private final FailedRequestThrowables failures = new FailedRequestThrowables();
    private final List<PeekabootLogbackAppender> createdAppenders = new ArrayList<>();

    @BeforeEach
    void setUp() {
        loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
        captured = new ArrayList<>();
        appender = capturingAppender(MdcKeys.DEFAULTS);

        logger = loggerContext.getLogger(PeekabootLogbackAppenderTest.class);
        logger.setLevel(Level.TRACE);
        logger.setAdditive(false);
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        createdAppenders.forEach(created -> {
            logger.detachAppender(created);
            created.stop();
        });
        logger.setLevel(null);
        logger.setAdditive(true);
        MDC.clear();
    }

    @Test
    @DisplayName("reads the trace and span id under the keys it was given")
    void readsTheTraceAndSpanIdUnderTheKeysItWasGiven() {
        replaceAppenderWith(new MdcKeys("tid", "sid"));
        MDC.put("tid", "abc");
        MDC.put("sid", "def");

        logger.info("under renamed keys");

        assertThat(captured).singleElement().satisfies(event -> {
            assertThat(event.traceId()).isEqualTo("abc");
            assertThat(event.spanId()).isEqualTo("def");
        });
    }

    @Test
    @DisplayName("a line carrying only the default keys is untraced under renamed keys")
    void aLineCarryingOnlyTheDefaultKeysIsUntracedUnderRenamedKeys() {
        replaceAppenderWith(new MdcKeys("tid", "sid"));
        MDC.put("traceId", "abc");

        logger.info("under default keys");

        assertThat(captured).singleElement().satisfies(event -> {
            assertThat(event.traceId()).isNull();
            assertThat(event.spanId()).isNull();
        });
    }

    /** Replaces the default appender, so a line reaches {@code captured} once. */
    private void replaceAppenderWith(MdcKeys keys) {
        logger.detachAppender(appender);
        logger.addAppender(capturingAppender(keys));
    }

    /** A started appender that adds every log event to {@code captured}; {@code tearDown} stops it. */
    private PeekabootLogbackAppender capturingAppender(MdcKeys keys) {
        PeekabootLogbackAppender created = new PeekabootLogbackAppender(
                event -> {
                    if (event instanceof LogCapturedEvent logEvent) {
                        captured.add(logEvent);
                    }
                },
                keys,
                failures);
        created.setContext(loggerContext);
        created.start();
        createdAppenders.add(created);
        return created;
    }

    @Test
    @DisplayName("captures a TRACE event - the appender must not impose a floor above what Logback delivers")
    void capturesTraceLevelEventWhenCorrelated() {
        MDC.put("traceId", TRACE_ID);
        MDC.put("spanId", SPAN_ID);

        logger.trace("a trace line inside a request");

        assertThat(captured)
                .as("a TRACE event carrying a traceId reaches the appender, so it must be captured; "
                        + "Logback's own logger levels already decide what is delivered")
                .hasSize(1);
        assertThat(captured.getFirst().level()).isEqualTo("TRACE");
        assertThat(captured.getFirst().traceId()).isEqualTo(TRACE_ID);
        assertThat(captured.getFirst().spanId()).isEqualTo(SPAN_ID);
        assertThat(captured.getFirst().message()).isEqualTo("a trace line inside a request");
    }

    @Test
    @DisplayName("captures DEBUG, INFO, WARN and ERROR alike")
    void capturesEveryLevelDeliveredByLogback() {
        MDC.put("traceId", TRACE_ID);

        logger.debug("d");
        logger.info("i");
        logger.warn("w");
        logger.error("e");

        assertThat(captured).extracting(LogCapturedEvent::level).containsExactly("DEBUG", "INFO", "WARN", "ERROR");
        assertThat(captured).extracting(LogCapturedEvent::spanId).containsOnlyNulls();
    }

    @Test
    @DisplayName("names the logger the line was written to and the thread that wrote it")
    void namesTheLoggerAndTheThread() throws InterruptedException {
        Thread writer = new Thread(
                () -> {
                    MDC.put("traceId", TRACE_ID);
                    logger.info("from a named thread");
                },
                "pk-writer");
        writer.start();
        writer.join();

        assertThat(captured).singleElement().satisfies(event -> {
            assertThat(event.logger()).isEqualTo(PeekabootLogbackAppenderTest.class.getName());
            assertThat(event.thread()).isEqualTo("pk-writer");
        });
    }

    @Test
    @DisplayName("captures an event outside any trace, with no trace or span id, for the store's untraced ring")
    void capturesAnEventOutsideAnyTrace() {
        logger.error("no MDC at all");

        MDC.put("traceId", "   ");
        MDC.put("spanId", SPAN_ID);
        logger.error("blank traceId");

        MDC.remove("traceId");
        logger.error("span id alone");

        assertThat(captured)
                .extracting(LogCapturedEvent::message)
                .containsExactly("no MDC at all", "blank traceId", "span id alone");
        assertThat(captured).extracting(LogCapturedEvent::traceId).containsOnlyNulls();
        assertThat(captured).extracting(LogCapturedEvent::spanId).containsOnlyNulls();
    }

    /** Tomcat logs a failed request's exception after every filter returned, with nothing left in the MDC. */
    @Test
    @DisplayName("an untraced line carrying a recorded throwable joins that trace")
    void anUntracedLineCarryingARecordedThrowableJoinsThatTrace() {
        IllegalStateException failure = new IllegalStateException("gateway unreachable");
        failures.record(failure, TRACE_ID, SPAN_ID);

        logger.error("Servlet.service() threw exception", failure);

        assertThat(captured).singleElement().satisfies(event -> {
            assertThat(event.traceId()).isEqualTo(TRACE_ID);
            assertThat(event.spanId()).isEqualTo(SPAN_ID);
        });
    }

    @Test
    @DisplayName("an untraced line with an unrecorded throwable stays untraced")
    void anUntracedLineWithAnUnrecordedThrowableStaysUntraced() {
        failures.record(new IllegalStateException("gateway unreachable"), TRACE_ID, SPAN_ID);

        logger.error("another failure", new IllegalStateException("gateway unreachable"));

        assertThat(captured).singleElement().satisfies(event -> {
            assertThat(event.traceId()).isNull();
            assertThat(event.spanId()).isNull();
        });
    }

    @Test
    @DisplayName("a traced event keeps its own trace even with a recorded throwable")
    void aTracedEventKeepsItsOwnTraceEvenWithARecordedThrowable() {
        IllegalStateException failure = new IllegalStateException("gateway unreachable");
        failures.record(failure, TRACE_ID, SPAN_ID);
        MDC.put("traceId", "0123456789abcdef0123456789abcdef");
        MDC.put("spanId", "0123456789abcdef");

        logger.error("logged inside another request", failure);

        assertThat(captured).singleElement().satisfies(event -> {
            assertThat(event.traceId()).isEqualTo("0123456789abcdef0123456789abcdef");
            assertThat(event.spanId()).isEqualTo("0123456789abcdef");
        });
    }

    @Test
    @DisplayName("respects the level Logback resolves - a level the logger filters never arrives")
    void doesNotSeeEventsFilteredByTheLoggerLevel() {
        logger.setLevel(Level.INFO);
        MDC.put("traceId", TRACE_ID);

        logger.debug("below the logger's own threshold");
        logger.info("at the threshold");

        assertThat(captured).extracting(LogCapturedEvent::level).containsExactly("INFO");
    }

    @Test
    @DisplayName("a stopped appender captures nothing")
    void ignoresEventsWhileStopped() {
        appender.stop();
        MDC.put("traceId", TRACE_ID);

        logger.error("while stopped");

        assertThat(captured).isEmpty();
    }

    /** The posture is where the generated dashboard password is printed, so the logger decides and never the text. */
    @Test
    @DisplayName("never captures the security posture, at INFO or at WARN")
    void neverCapturesTheSecurityPosture() {
        Logger postureLogger = loggerContext.getLogger(SecurityPostureListener.class);
        postureLogger.setLevel(Level.INFO);
        postureLogger.setAdditive(false);
        postureLogger.addAppender(appender);
        try {
            postureLogger.info("Password: hunter2");
            postureLogger.warn("Password: hunter2");
            logger.info("Password: hunter2");
        } finally {
            postureLogger.detachAppender(appender);
            postureLogger.setLevel(null);
            postureLogger.setAdditive(true);
        }

        assertThat(captured)
                .extracting(LogCapturedEvent::logger)
                .containsExactly(PeekabootLogbackAppenderTest.class.getName());
    }

    @Test
    @DisplayName("carries the stack trace of a logged throwable")
    void carriesTheStackTraceOfALoggedThrowable() {
        MDC.put("traceId", TRACE_ID);

        logger.error("gateway call failed", new IllegalStateException("gateway unreachable"));

        assertThat(captured.getFirst().stackTrace())
                .contains("java.lang.IllegalStateException: gateway unreachable")
                .contains("\tat ");
    }

    @Test
    @DisplayName("carries no trace for a log without a throwable")
    void carriesNoTraceForALogWithoutAThrowable() {
        MDC.put("traceId", TRACE_ID);

        logger.error("no throwable here");

        assertThat(captured.getFirst().stackTrace()).isNull();
    }

    /** Logback hands the appender a null message for a null pattern, with or without arguments. */
    @Test
    @DisplayName("captures a null message as an empty one")
    void capturesANullMessageAsAnEmptyOne() {
        logger.info((String) null);
        logger.info((String) null, "x");

        assertThat(captured).extracting(LogCapturedEvent::message).containsExactly("", "");
    }

    @Test
    @DisplayName("caps an over-long message and says how many characters were dropped")
    void capsALogMessage() {
        String message = "x".repeat(CapturedText.MAX_LENGTH + 7);

        logger.info(message);

        assertThat(captured)
                .singleElement()
                .satisfies(event -> assertThat(event.message())
                        .isEqualTo(CapturedText.cap(message))
                        .endsWith("x... 7 characters omitted"));
    }

    @Test
    @DisplayName("passes an ordinary trace through untouched")
    void anOrdinaryTraceIsNotTruncated() {
        MDC.put("traceId", TRACE_ID);

        logger.error("gateway call failed", new IllegalStateException("gateway unreachable"));

        String stackTrace = captured.getFirst().stackTrace();
        assertThat(stackTrace.lines().count()).isLessThan(1000);
        assertThat(stackTrace).doesNotContain("omitted");
    }

    /**
     * A StackOverflowError's own trace routinely runs to 1024 frames; this stands in for one
     * without actually triggering a real overflow.
     */
    @Test
    @DisplayName("caps an over-long trace at 1000 lines and says how many were dropped")
    void capsAnOverLongTraceAndMarksWhatWasDropped() {
        MDC.put("traceId", TRACE_ID);
        IllegalStateException deep = new IllegalStateException("too deep");
        StackTraceElement[] frames = new StackTraceElement[1500];
        for (int i = 0; i < frames.length; i++) {
            frames[i] = new StackTraceElement("com.example.Recursor", "recurse", "Recursor.java", i);
        }
        deep.setStackTrace(frames);

        logger.error("recursion blew the stack", deep);

        // one header line + 1500 frame lines = 1501, capped to 1000 kept lines plus a marker
        List<String> lines = captured.getFirst().stackTrace().lines().toList();
        assertThat(lines).hasSize(1001);
        assertThat(lines.getFirst()).contains("IllegalStateException: too deep");
        assertThat(lines.get(999)).startsWith("\tat com.example.Recursor.recurse");
        assertThat(lines.getLast()).contains("501").contains("omitted");
    }

    @Test
    @DisplayName("counts a single dropped line in the singular")
    void countsASingleDroppedLineInTheSingular() {
        MDC.put("traceId", TRACE_ID);
        IllegalStateException deep = new IllegalStateException("one too deep");
        StackTraceElement[] frames = new StackTraceElement[1000];
        for (int i = 0; i < frames.length; i++) {
            frames[i] = new StackTraceElement("com.example.Recursor", "recurse", "Recursor.java", i);
        }
        deep.setStackTrace(frames);

        logger.error("recursion blew the stack", deep);

        // one header line + 1000 frame lines = 1001, one over the cap
        List<String> lines = captured.getFirst().stackTrace().lines().toList();
        assertThat(lines.getLast()).isEqualTo("... 1 line omitted");
    }
}

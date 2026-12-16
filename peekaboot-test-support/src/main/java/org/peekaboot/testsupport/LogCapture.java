package org.peekaboot.testsupport;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.slf4j.LoggerFactory;

/**
 * Attaches a logback {@link ListAppender} to a class's logger so tests can assert on a log event
 * instead of letting it reach the console. Available to the sibling modules that take this one as
 * a test-scope dependency; see the module README for which those are. {@code AutoCloseable} so
 * call sites use try-with-resources; {@link #close()} stops the appender, detaches it, and
 * restores the logger's additivity and level to whatever they were before {@link #attach} ran.
 */
public final class LogCapture implements AutoCloseable {

    private final Logger logger;
    private final ListAppender<ILoggingEvent> appender;
    private final boolean previousAdditive;
    private final Level previousLevel;

    private LogCapture(
            Logger logger, ListAppender<ILoggingEvent> appender, boolean previousAdditive, Level previousLevel) {
        this.logger = logger;
        this.appender = appender;
        this.previousAdditive = previousAdditive;
        this.previousLevel = previousLevel;
    }

    public static LogCapture attach(Class<?> loggerClass) {
        return attach(loggerClass, null);
    }

    /**
     * Attaches a capturing appender to the given class's logger.
     *
     * @param level if non-null, raised on the logger before attaching (e.g. to capture DEBUG
     *              events); the logger's original level is restored on {@link #close()}.
     */
    public static LogCapture attach(Class<?> loggerClass, Level level) {
        return attach(loggerClass.getName(), level);
    }

    /**
     * Attaches a capturing appender to the named logger, for a package or a library's logger that has no
     * class to name. Events of the loggers beneath it reach the appender too, unless they stop there.
     *
     * @param level as for {@link #attach(Class, Level)}
     */
    public static LogCapture attach(String loggerName, Level level) {
        Logger logger = (Logger) LoggerFactory.getLogger(loggerName);
        boolean previousAdditive = logger.isAdditive();
        Level previousLevel = logger.getLevel();
        if (level != null) {
            logger.setLevel(level);
        }
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setAdditive(false);
        return new LogCapture(logger, appender, previousAdditive, previousLevel);
    }

    /**
     * The captured events; asserted on as {@code capture.appender().list} once nothing else can
     * log to it. Where another thread may still log, read {@link #events()} instead.
     */
    public ListAppender<ILoggingEvent> appender() {
        return appender;
    }

    /**
     * A copy of the events captured so far, safe while other threads log. Logback appends under
     * the appender's monitor, so the copy is taken under it too.
     */
    public List<ILoggingEvent> events() {
        synchronized (appender) {
            return List.copyOf(appender.list);
        }
    }

    /**
     * Asserts that exactly one WARN event was captured, the "cancelling refresh attempt" line a
     * Spring context logs when its refresh fails, and that its message contains every fragment.
     * Attach to the context class's logger, and call once the failed refresh has returned.
     *
     * @param causeFragments text that names the failure the refresh was cancelled for
     */
    public void assertRefreshCancelled(String... causeFragments) {
        assertThat(events()).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).contains("cancelling refresh attempt");
            for (String fragment : causeFragments) {
                assertThat(event.getFormattedMessage()).contains(fragment);
            }
        });
    }

    @Override
    public void close() {
        appender.stop();
        logger.detachAppender(appender);
        logger.setAdditive(previousAdditive);
        logger.setLevel(previousLevel);
    }
}

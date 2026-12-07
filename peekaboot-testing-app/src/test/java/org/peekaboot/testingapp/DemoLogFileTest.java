package org.peekaboot.testingapp;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.joran.spi.JoranException;
import ch.qos.logback.core.rolling.RollingFileAppender;
import ch.qos.logback.core.rolling.TimeBasedFileNamingAndTriggeringPolicy;
import ch.qos.logback.core.rolling.TimeBasedRollingPolicy;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.logging.LogFile;
import org.springframework.boot.logging.logback.LogbackLoggingSystemProperties;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

/**
 * The demo's log file keeps the current hour and the one before it. The test JVM's Logback is
 * configured by whichever application starts first, so the profile's file appender is built here
 * in a Logback context of its own, from Boot's file appender and the demo profile's properties,
 * with the appender's clock moved forward by hand.
 */
class DemoLogFileTest {

    private static final long HOUR = Duration.ofHours(1).toMillis();

    private static final DateTimeFormatter ARCHIVE_HOUR =
            DateTimeFormatter.ofPattern("yyyy-MM-dd_HH").withZone(ZoneId.systemDefault());

    private static final String FILE_APPENDER_ONLY = """
            <configuration>
                <include resource="org/springframework/boot/logging/logback/defaults.xml"/>
                <include resource="org/springframework/boot/logging/logback/file-appender.xml"/>
                <root level="INFO">
                    <appender-ref ref="FILE"/>
                </root>
            </configuration>
            """;

    @TempDir
    Path logs;

    @Test
    void theLogKeepsTheCurrentAndThePreviousHour() throws Exception {
        Path logFile = logs.resolve("peekaboot-testing-app.log");
        LoggerContext logging = demoFileLogging(logFile);
        Logger log = logging.getLogger("demo");
        TimeBasedFileNamingAndTriggeringPolicy<ILoggingEvent> clock = clockOf(logging);
        long start = clock.getCurrentTime();

        log.info("hour 0");
        clock.setCurrentTime(start + HOUR);
        log.info("hour 1");
        // a rollover's clean-up doesn't wait for the previous rollover's compression, which hours apart is long done
        await().atMost(Duration.ofSeconds(10)).until(() -> archivedAndCompressed(archiveOf(start)));
        clock.setCurrentTime(start + 2 * HOUR);
        log.info("hour 2");
        // waits for the compression and the clean-up the last rollover started
        logging.stop();

        assertThat(Files.readString(logFile)).contains("hour 2").doesNotContain("hour 1");
        Path previousHour = archiveOf(start + HOUR);
        try (Stream<Path> files = Files.list(logs)) {
            assertThat(files).containsExactlyInAnyOrder(logFile, previousHour);
        }
        assertThat(gunzip(previousHour)).contains("hour 1").doesNotContain("hour 0");
    }

    /**
     * Boot's file appender in a Logback context of its own, set up from the demo profile's properties.
     * No application starts: its logging system would open the same file for the test JVM.
     */
    private static LoggerContext demoFileLogging(Path logFile) throws IOException, JoranException {
        StandardEnvironment environment = new StandardEnvironment();
        MutablePropertySources sources = environment.getPropertySources();
        sources.addFirst(yaml("application.yml"));
        sources.addFirst(yaml("application-demo.yml"));
        sources.addFirst(new MapPropertySource("test", Map.of("logging.file.name", logFile.toString())));
        LoggerContext logging = new LoggerContext();
        // SLF4J's provider sets one on the context it owns; a context of its own needs it to append at all
        logging.setMDCAdapter(new LogbackMDCAdapter());
        new LogbackLoggingSystemProperties(environment, logging::putProperty).apply(LogFile.get(environment));
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(logging);
        configurator.doConfigure(new ByteArrayInputStream(FILE_APPENDER_ONLY.getBytes(UTF_8)));
        return logging;
    }

    private Path archiveOf(long hour) {
        return logs.resolve("peekaboot-testing-app.log." + ARCHIVE_HOUR.format(Instant.ofEpochMilli(hour)) + ".0.gz");
    }

    /** Logback compresses from a {@code .tmp} file it deletes once the archive is written. */
    private boolean archivedAndCompressed(Path archive) throws IOException {
        try (Stream<Path> files = Files.list(logs)) {
            return Files.exists(archive)
                    && files.noneMatch(file -> file.toString().endsWith(".tmp"));
        }
    }

    @SuppressWarnings("unchecked")
    private static TimeBasedFileNamingAndTriggeringPolicy<ILoggingEvent> clockOf(LoggerContext logging) {
        RollingFileAppender<ILoggingEvent> file = (RollingFileAppender<ILoggingEvent>)
                logging.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("FILE");
        return ((TimeBasedRollingPolicy<ILoggingEvent>) file.getRollingPolicy())
                .getTimeBasedFileNamingAndTriggeringPolicy();
    }

    private static String gunzip(Path archive) throws IOException {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(archive))) {
            return new String(in.readAllBytes(), UTF_8);
        }
    }

    private static PropertySource<?> yaml(String resource) throws IOException {
        return new YamlPropertySourceLoader()
                .load(resource, new ClassPathResource(resource))
                .getFirst();
    }
}

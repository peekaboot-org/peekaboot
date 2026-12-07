package org.peekaboot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.util.ContextInitializer;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.read.ListAppender;
import com.example.listener.EverythingListener;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.config.PeekabootProperties;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.tracing.capture.PeekabootLogbackAppender;
import org.peekaboot.backend.tracing.event.LogCapturedEvent;
import org.peekaboot.backend.tracing.store.TraceStore;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.bootstrap.DefaultBootstrapContext;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.boot.context.logging.LoggingApplicationListener;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.micrometer.tracing.brave.autoconfigure.BraveAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.context.servlet.AnnotationConfigServletWebApplicationContext;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.support.SpringFactoriesLoader;

class TraceCaptureAutoConfigurationTest {

    private static final String TRACE_ID = "0123456789abcdef0123456789abcdef";

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    TraceCaptureAutoConfiguration.class,
                    PeekabootTracingAutoConfiguration.class,
                    DispatcherServletAutoConfiguration.class,
                    PeekabootPathsAutoConfiguration.class))
            .withPropertyValues("peekaboot.enabled=true");

    /** The dashboard reads the same store the toolbar does, so the capture must not wait for the toolbar. */
    @Test
    void capturesWhileTracingIsOnWithTheToolbarOff() {
        contextRunner
                .withPropertyValues("peekaboot.dev-toolbar.enabled=false")
                .withUserConfiguration(TracerOnlyConfig.class)
                .run(context -> {
                    assertThat(context).hasBean("peekabootRequestCaptureFilter");
                    assertThat(context).hasSingleBean(LogbackAppenderRegistrar.class);
                });
    }

    /** With tracing off there is no store, and the capture would publish events for nobody. */
    @Test
    void capturesNothingWhileTracingIsOff() {
        contextRunner
                .withPropertyValues("peekaboot.tracing.enabled=false", "peekaboot.dev-toolbar.enabled=true")
                .withUserConfiguration(TracerOnlyConfig.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean("peekabootRequestCaptureFilter");
                    assertThat(context).doesNotHaveBean(LogbackAppenderRegistrar.class);
                });
    }

    @Test
    void capturesNothingWhilePeekabootIsOff() {
        contextRunner
                .withPropertyValues("peekaboot.enabled=false")
                .withUserConfiguration(TracerOnlyConfig.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean("peekabootRequestCaptureFilter");
                    assertThat(context).doesNotHaveBean(LogbackAppenderRegistrar.class);
                });
    }

    /** The request filter needs the current span; the log appender reads the trace id from the MDC and does not. */
    @Test
    void doesNotCreateTheRequestFilterWhenTracerBeanMissing() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean("peekabootRequestCaptureFilter");
            assertThat(context).hasSingleBean(LogbackAppenderRegistrar.class);
        });
    }

    /** See {@code DevToolbarAutoConfigurationTest.theToolbarSeesATracerFromBravesAutoConfiguration}: only an auto-configuration of that name proves the edge. */
    @Test
    void theRequestFilterSeesATracerFromBravesAutoConfiguration() {
        contextRunner
                .withConfiguration(AutoConfigurations.of(BraveAutoConfiguration.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasBean("peekabootRequestCaptureFilter");
                });
    }

    @Test
    void logbackAppenderIsDetachedWhenContextCloses() {
        int before = peekabootAppenderCount();

        contextRunner.withUserConfiguration(TracerOnlyConfig.class).run(context -> {
            assertThat(context).hasSingleBean(LogbackAppenderRegistrar.class);
            assertThat(peekabootAppenderCount())
                    .as("appender attached while context runs")
                    .isEqualTo(before + 1);
        });

        // run() closed the context; a devtools restart must not accumulate appenders
        assertThat(peekabootAppenderCount())
                .as("appender detached after context close")
                .isEqualTo(before);
    }

    /** Capture starts with the registrar bean, so the store takes a line a later bean logs while it is created. */
    @Test
    void capturesALineABeanLogsWhileTheContextCreatesItsBeans() {
        contextRunner
                .withUserConfiguration(TracerOnlyConfig.class, StartupLogger.class)
                .run(context -> assertThat(context.getBean(TraceStore.class).untracedLogs())
                        .extracting(LogCapturedEvent::message)
                        .contains(context.getBean(StartupLogger.class).message));
    }

    /** Capture ends at ContextClosedEvent, so the store takes no line a bean logs while it is destroyed. */
    @Test
    void stopsCapturingOnceTheContextStartsClosing() {
        int before = peekabootAppenderCount();
        AtomicReference<TraceStore> store = new AtomicReference<>();
        AtomicReference<ShutdownLogger> shutdownLogger = new AtomicReference<>();
        String whileRunning = "logged while running " + UUID.randomUUID();

        contextRunner
                .withUserConfiguration(TracerOnlyConfig.class, ShutdownLogger.class)
                .run(context -> {
                    store.set(context.getBean(TraceStore.class));
                    shutdownLogger.set(context.getBean(ShutdownLogger.class));
                    LoggerFactory.getLogger(TraceCaptureAutoConfigurationTest.class)
                            .info(whileRunning);
                });

        assertThat(shutdownLogger.get().appendersWhileDestroyed)
                .as("the appender is detached before any bean is destroyed")
                .isEqualTo(before);
        assertThat(store.get().untracedLogs())
                .extracting(LogCapturedEvent::message)
                .as("a line from the running context is captured, the one from its shutdown is not")
                .contains(whileRunning)
                .doesNotContain(shutdownLogger.get().message);
    }

    /** An async multicaster may run the close listeners after the beans are destroyed, or never. */
    @Test
    void stopsCapturingBeforeAnyBeanIsDestroyedUnderAnAsyncMulticaster() {
        int before = peekabootAppenderCount();
        AtomicReference<ShutdownLogger> shutdownLogger = new AtomicReference<>();

        contextRunner
                .withUserConfiguration(TracerOnlyConfig.class, ShutdownLogger.class, NeverRunEventsConfig.class)
                .run(context -> shutdownLogger.set(context.getBean(ShutdownLogger.class)));

        assertThat(shutdownLogger.get().appendersWhileDestroyed)
                .as("the appender is detached before any bean is destroyed")
                .isEqualTo(before);
    }

    /**
     * A refresh that fails publishes no ContextClosedEvent, so the registrar's destroy callback
     * has to detach. The context logs the failure as a WARN, which this test asserts and keeps off
     * the console.
     */
    @Test
    void detachesWhenTheRefreshFailsAfterCaptureBegan() {
        int before = peekabootAppenderCount();
        Logger contextLogger = ((LoggerContext) LoggerFactory.getILoggerFactory())
                .getLogger(AnnotationConfigServletWebApplicationContext.class);
        ListAppender<ILoggingEvent> refreshWarnings = new ListAppender<>();
        refreshWarnings.start();
        contextLogger.addAppender(refreshWarnings);
        contextLogger.setAdditive(false);
        try {
            contextRunner
                    .withUserConfiguration(TracerOnlyConfig.class, FailingAfterCapture.class)
                    .run(context -> assertThat(context.getStartupFailure())
                            .rootCause()
                            .hasMessage(FailingAfterCapture.FAILURE));
        } finally {
            contextLogger.setAdditive(true);
            contextLogger.detachAppender(refreshWarnings);
        }

        assertThat(refreshWarnings.list)
                .singleElement()
                .satisfies(warning -> assertThat(warning.getFormattedMessage())
                        .contains("cancelling refresh attempt")
                        .contains("FailingAfterCapture"));
        assertThat(peekabootAppenderCount())
                .as("the appender is detached after the failed refresh")
                .isEqualTo(before);
    }

    /** A child context's ContextClosedEvent reaches its parent's listeners too. */
    @Test
    void keepsCapturingWhenAChildContextCloses() {
        int before = peekabootAppenderCount();

        contextRunner.withUserConfiguration(TracerOnlyConfig.class).run(context -> {
            try (AnnotationConfigApplicationContext child = new AnnotationConfigApplicationContext()) {
                child.setParent(context);
                child.refresh();
            }

            assertThat(peekabootAppenderCount())
                    .as("the parent's appender stays attached")
                    .isEqualTo(before + 1);
        });
    }

    /**
     * Spring Boot re-initialises Logback for every application that starts in the JVM, which
     * detaches and stops every appender registered in code. Appenders declared in
     * {@code logback.xml} come back with the configuration that follows; peekaboot's does not,
     * leaving an application context that is still serving requests recording traces with no
     * logs against them.
     *
     * <p>Asserts on a captured event rather than on attachment, because an appender that is
     * re-attached without being restarted is still silently dropping everything.
     */
    @Test
    void logCaptureSurvivesLogbackReinitialisation() {
        contextRunner.withUserConfiguration(TracerOnlyConfig.class).run(context -> {
            logWithTraceId("before reinitialisation");
            assertThat(capturedMessages(context))
                    .as("capture must work beforehand, or the assertion below would "
                            + "pass on an appender that never captured anything")
                    .contains("before reinitialisation");

            reinitialiseLogback();
            logWithTraceId("after reinitialisation");

            assertThat(capturedMessages(context))
                    .as("log capture must survive the Logback re-initialisation that "
                            + "every newly started application triggers")
                    .contains("after reinitialisation");
        });
    }

    /** An application that listens for every event must not be handed each line it logs. */
    @Test
    void captureNeverReachesTheApplicationsEventListeners() {
        String line = "logged beside a catch-all listener " + UUID.randomUUID();

        contextRunner
                .withUserConfiguration(TracerOnlyConfig.class)
                .withBean(EverythingListener.class)
                .run(context -> {
                    logWithTraceId(line);

                    assertThat(context.getBean(EverythingListener.class).heard())
                            .as("the listener hears the context's own events and no captured line")
                            .isNotEmpty()
                            .noneMatch(LogCapturedEvent.class::isInstance);
                    assertThat(capturedMessages(context)).contains(line);
                });
    }

    /** The listener instrumentation spans an application's listener call wherever an observation is current. */
    @Test
    void aCatchAllListenerGetsNoSpanForCapturedLogLines() {
        contextRunner
                .withConfiguration(AutoConfigurations.of(EventListenerInstrumentationAutoConfiguration.class))
                .withUserConfiguration(TracerOnlyConfig.class, RecordedObservationsConfig.class)
                .withBean(EverythingListener.class)
                .run(context -> {
                    Observation.createNotStarted("parent", context.getBean(ObservationRegistry.class))
                            .observe(() -> logWithTraceId("logged inside an observation"));

                    assertThat(context.getBean(RecordingHandler.class).started).containsExactly("parent");
                });
    }

    /**
     * The repair only reaches a running application context if Spring Boot instantiates the
     * listener for every application, after the re-initialisation it is undoing.
     */
    @Test
    void logbackCaptureReinstallerRunsForEveryApplicationAfterLoggingIsInitialised() {
        assertThat(SpringFactoriesLoader.forDefaultResourceLocation(getClass().getClassLoader())
                        .load(ApplicationListener.class))
                .as("registered in spring.factories, so every application repairs the capture")
                .hasAtLeastOneElementOfType(LogbackCaptureReinstaller.class);

        assertThat(new LogbackCaptureReinstaller().getOrder())
                .as("must run after LoggingApplicationListener, which performs the reset")
                .isGreaterThan(LoggingApplicationListener.DEFAULT_ORDER);
    }

    /**
     * The capture can run while PeekabootAutoConfiguration is backed off (no actuator endpoint
     * classes on the host classpath); the capture filter still gets the one MaskingEngine bean.
     */
    @Test
    void theCaptureFilterGetsTheMaskingEngineWithoutTheDashboard() {
        contextRunner
                .withUserConfiguration(MinimalPropertiesConfig.class, TracerOnlyConfig.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasBean("peekabootRequestCaptureFilter");
                    assertThat(context).hasSingleBean(MaskingEngine.class);
                });
    }

    @Test
    void theCaptureBindsTheMaskingPropertiesWithoutTheDashboard() {
        contextRunner
                .withUserConfiguration(TracerOnlyConfig.class)
                .withPropertyValues("peekaboot.masking.request-headers=X-Visitor")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasBean("peekabootRequestCaptureFilter");
                    assertThat(context.getBean(PeekabootProperties.class)
                                    .getMasking()
                                    .getRequestHeaders())
                            .containsExactly("X-Visitor");
                });
    }

    @Test
    void theDashboardAndTheCaptureShareOnePeekabootProperties() {
        contextRunner
                .withConfiguration(AutoConfigurations.of(
                        PeekabootAutoConfiguration.class, PeekabootLifecycleAutoConfiguration.class))
                .withUserConfiguration(TracerOnlyConfig.class)
                .run(context -> assertThat(context).hasSingleBean(PeekabootProperties.class));
    }

    /** The dashboard, the capture and the banner each import the engine; they share one. */
    @Test
    void theDashboardTheCaptureAndTheBannerShareOneMaskingEngine() {
        contextRunner
                .withConfiguration(AutoConfigurations.of(
                        PeekabootAutoConfiguration.class, PeekabootLifecycleAutoConfiguration.class))
                .withUserConfiguration(TracerOnlyConfig.class)
                .run(context -> assertThat(context).hasSingleBean(MaskingEngine.class));
    }

    @Test
    void doesNotCreateLogbackRegistrarWhenLogbackMissing() {
        contextRunner
                .withUserConfiguration(TracerOnlyConfig.class)
                .withClassLoader(new FilteredClassLoader(LoggerContext.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(LogbackAppenderRegistrar.class);
                });
    }

    private static int peekabootAppenderCount() {
        LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
        Logger root = loggerContext.getLogger(Logger.ROOT_LOGGER_NAME);
        int count = 0;
        Iterator<Appender<ILoggingEvent>> it = root.iteratorForAppenders();
        while (it.hasNext()) {
            if (it.next() instanceof PeekabootLogbackAppender) {
                count++;
            }
        }
        return count;
    }

    @Configuration
    @EnableConfigurationProperties(PeekabootProperties.class)
    static class MinimalPropertiesConfig {}

    /** Created after the registrar, which it depends on, and logs one line while it is. */
    @DependsOn("peekabootLogbackAppenderRegistrar")
    static class StartupLogger {

        final String message = "logged while created " + UUID.randomUUID();

        @PostConstruct
        void logWhileCreated() {
            LoggerFactory.getLogger(StartupLogger.class).info(message);
        }
    }

    /** Destroyed before the registrar, which it depends on, and logs one line while it is. */
    @DependsOn("peekabootLogbackAppenderRegistrar")
    static class ShutdownLogger {

        final String message = "logged while destroyed " + UUID.randomUUID();
        int appendersWhileDestroyed = -1;

        @PreDestroy
        void logWhileDestroyed() {
            appendersWhileDestroyed = peekabootAppenderCount();
            LoggerFactory.getLogger(ShutdownLogger.class).info(message);
        }
    }

    /** Fails the refresh once the registrar has attached the appender. */
    @DependsOn("peekabootLogbackAppenderRegistrar")
    static class FailingAfterCapture {

        static final String FAILURE = "the refresh fails after capture began";

        @PostConstruct
        void fail() {
            throw new IllegalStateException(FAILURE);
        }
    }

    /** An async multicaster whose executor never gets to run what it is handed, as at JVM exit. */
    @Configuration
    static class NeverRunEventsConfig {
        @Bean
        SimpleApplicationEventMulticaster applicationEventMulticaster() {
            SimpleApplicationEventMulticaster multicaster = new SimpleApplicationEventMulticaster();
            multicaster.setTaskExecutor(task -> {});
            return multicaster;
        }
    }

    @Configuration
    static class TracerOnlyConfig {
        @Bean
        Tracer tracer() {
            return mock(Tracer.class);
        }
    }

    /** One registry, whose every started observation the handler records. */
    @Configuration
    static class RecordedObservationsConfig {
        @Bean
        RecordingHandler recordingHandler() {
            return new RecordingHandler();
        }

        @Bean
        ObservationRegistry observationRegistry(RecordingHandler handler) {
            ObservationRegistry registry = ObservationRegistry.create();
            registry.observationConfig().observationHandler(handler);
            return registry;
        }
    }

    /**
     * Reproduces what Spring Boot's {@code LogbackLoggingSystem.stopAndReset} does - stopping
     * the logger context (which drops every listener, reset-resistant ones included) and then
     * resetting it - restores Logback's configuration through {@code autoConfig()} (which picks
     * up this module's {@code logback-test.xml}), and then fires the event that carries the repair.
     */
    private void reinitialiseLogback() throws Exception {
        LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
        loggerContext.stop();
        loggerContext.reset();
        new ContextInitializer(loggerContext).autoConfig();
        loggerContext.start();

        new LogbackCaptureReinstaller()
                .onApplicationEvent(new ApplicationEnvironmentPreparedEvent(
                        new DefaultBootstrapContext(),
                        new SpringApplication(),
                        new String[0],
                        new StandardEnvironment()));
    }

    /**
     * Logs {@code message} inside a trace. The event has to travel up to the root logger, where
     * the capture appender hangs, so root's other appenders - the console - are unhooked for the
     * one statement rather than additivity switched off.
     */
    private void logWithTraceId(String message) {
        Logger root = ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(Logger.ROOT_LOGGER_NAME);
        List<Appender<ILoggingEvent>> unhooked = new ArrayList<>();
        Iterator<Appender<ILoggingEvent>> it = root.iteratorForAppenders();
        while (it.hasNext()) {
            Appender<ILoggingEvent> appender = it.next();
            if (!(appender instanceof PeekabootLogbackAppender)) {
                unhooked.add(appender);
            }
        }
        unhooked.forEach(root::detachAppender);
        MDC.put("traceId", TRACE_ID);
        try {
            LoggerFactory.getLogger(TraceCaptureAutoConfigurationTest.class).error(message);
        } finally {
            MDC.remove("traceId");
            unhooked.forEach(root::addAppender);
        }
    }

    /** The messages the store holds for the trace {@link #logWithTraceId} logs in. */
    private static List<String> capturedMessages(ApplicationContext context) {
        return context
                .getBean(TraceStore.class)
                .getTrace(TRACE_ID)
                .map(trace -> trace.capturedLogs().logs())
                .orElse(List.of())
                .stream()
                .map(LogCapturedEvent::message)
                .toList();
    }
}

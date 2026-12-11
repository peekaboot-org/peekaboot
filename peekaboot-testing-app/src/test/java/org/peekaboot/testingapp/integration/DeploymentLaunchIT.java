package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.peekaboot.backend.security.DashboardCredentials;
import org.peekaboot.backend.security.SecurityPostureListener;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.diagnostics.FailureAnalyzedException;
import org.springframework.boot.diagnostics.LoggingFailureAnalysisReporter;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

/**
 * What a real deployment launch does by default, with no property set to change it. Runs under the
 * {@code auto-security} profile: H2, and Spring Security's servlet auto-configuration excluded.
 */
// Its own SpringApplicationBuilder boots skip spring-test's context-load lock; if one is the JVM's first start, a
// concurrent Logback configuration throws ConcurrentModificationException (see AutoSecuredDashboardIT).
@Isolated
class DeploymentLaunchIT {

    private static final String TOMCAT_DEFERRED_STARTUP =
            "org.springframework.boot.tomcat.servlet.DeferredServletContainerInitializers";

    // Without a spring-test context ahead of it, this class's first launch configures Logback and detaches the capture.
    @BeforeAll
    static void configureLogging() {
        LoggingSystem.get(DeploymentLaunchIT.class.getClassLoader())
                .initialize(new LoggingInitializationContext(new StandardEnvironment()), null, null);
    }

    @Test
    void aDeploymentRecordsNoBindValues() {
        try (LogCapture posture = LogCapture.attach(SecurityPostureListener.class);
                ConfigurableApplicationContext deployed = DeploymentLaunch.start(
                        new SpringApplicationBuilder(TestingApp.class).profiles("auto-security"),
                        "--server.port=0",
                        "--peekaboot.enabled=true",
                        "--peekaboot.security.enabled=false")) {
            TraceApiClient deployedTraces = new TraceApiClient(
                    ((WebServerApplicationContext) deployed).getWebServer().getPort());
            String traceId = deployedTraces.get("/api/person/424242");
            JsonNode trace = deployedTraces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);

            JsonNode statement =
                    TraceQueries.queryContaining(trace, "from person").path("statement");
            assertThat(statement.path("parameters").toString()).isEqualTo("[]");
            assertThat(statement.path("text").asString()).contains("from person");
            assertThat(posture.events())
                    .singleElement()
                    .satisfies(event -> assertThat(event.getFormattedMessage())
                            .startsWith("Peekaboot is enabled with peekaboot.security.enabled=false on a deployment."));
        }
    }

    @Test
    void aDeploymentWithTheGuardOnRefusesToStartWithoutAPassword(@TempDir Path credentialsDir) {
        Path credentialsFile = credentialsDir.resolve("security.properties");
        try (LogCapture failureReport = LogCapture.attach(LoggingFailureAnalysisReporter.class);
                LogCapture tomcatErrors = LogCapture.attach(loggerOf(TOMCAT_DEFERRED_STARTUP));
                LogCapture refreshWarnings =
                        LogCapture.attach(AnnotationConfigServletWebServerApplicationContext.class)) {
            assertThatThrownBy(() -> deploy(credentialsFile))
                    .rootCause()
                    .isInstanceOf(FailureAnalyzedException.class)
                    .hasMessageContaining("peekaboot.security.password is not set");

            assertThat(failureReport.events()).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.ERROR);
                assertThat(event.getFormattedMessage())
                        .contains("APPLICATION FAILED TO START")
                        .contains(
                                "Peekaboot's guard protects /peekaboot/** and peekaboot.security.password is not set.")
                        .contains("Set peekaboot.security.password");
            });
            assertThat(tomcatErrors.events()).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.ERROR);
                assertThat(event.getFormattedMessage()).contains("peekaboot.security.password is not set");
            });
            assertThat(refreshWarnings.events()).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage()).contains("cancelling refresh attempt");
            });
        }
        assertThat(credentialsFile).doesNotExist();
    }

    @Test
    void aDeploymentWithAConfiguredPasswordStarts(@TempDir Path credentialsDir) {
        try (LogCapture posture = LogCapture.attach(SecurityPostureListener.class);
                ConfigurableApplicationContext deployed =
                        deploy(credentialsDir.resolve("security.properties"), "--peekaboot.security.password=s3cret")) {
            DashboardCredentials credentials = deployed.getBean(DashboardCredentials.class);
            PeekabootApi api = new PeekabootApi(
                    ((WebServerApplicationContext) deployed).getWebServer().getPort());

            assertThat(credentials.origin()).isEqualTo(DashboardCredentials.Origin.CONFIGURED);
            assertThat(api.withBasicAuth(credentials.username(), "s3cret").statusOf("/peekaboot/api/features"))
                    .isEqualTo(HttpStatus.OK);
            assertThat(api.statusOf("/peekaboot/api/features")).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(posture.events()).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.INFO);
                assertThat(event.getFormattedMessage())
                        .contains("Peekaboot requires its own HTTP Basic credentials for every /peekaboot/** request");
            });
        }
    }

    /** The class that logs a servlet bean's failure while Tomcat starts is package-private. */
    private static Class<?> loggerOf(String className) {
        try {
            return Class.forName(className);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ConfigurableApplicationContext deploy(Path credentialsFile, String... extraArgs) {
        String[] args = Stream.concat(
                        Stream.of(
                                "--server.port=0",
                                "--peekaboot.enabled=true",
                                "--peekaboot.security.credentials-file=" + credentialsFile),
                        Stream.of(extraArgs))
                .toArray(String[]::new);
        return DeploymentLaunch.start(new SpringApplicationBuilder(TestingApp.class).profiles("auto-security"), args);
    }
}

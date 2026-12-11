package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.peekaboot.backend.security.SecurityPostureListener;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import tools.jackson.databind.JsonNode;

/**
 * What a real deployment launch does by default, with no property set to change it. Runs under the
 * {@code auto-security} profile: H2, and Spring Security's servlet auto-configuration excluded.
 */
// Its own SpringApplicationBuilder boots skip spring-test's context-load lock; if one is the JVM's first start, a
// concurrent Logback configuration throws ConcurrentModificationException (see AutoSecuredDashboardIT).
@Isolated
class DeploymentLaunchIT {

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
}

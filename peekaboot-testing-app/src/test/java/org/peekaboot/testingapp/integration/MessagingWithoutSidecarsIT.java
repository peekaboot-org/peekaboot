package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.parallel.Isolated;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The order pipeline with the sidecars gone: a broker address and a mail address that refuse every
 * connection. Isolated because the refused broker makes the Kafka clients log on their own threads
 * for as long as the context lives, and this class captures that noise JVM-wide.
 */
@Isolated
@ExtendWith(MessagingWithoutSidecarsIT.ClosesTheCaptures.class)
@DirtiesContext(classMode = AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.messaging.enabled=true")
@ContextConfiguration(initializers = MessagingWithoutSidecarsIT.CapturesTheKafkaNoise.class)
@ActiveProfiles("test")
class MessagingWithoutSidecarsIT {

    private static final RefusedPort BROKER = RefusedPort.bind();
    private static final RefusedPort MAIL_SERVER = RefusedPort.bind();

    private static volatile LogCapture kafkaClients;
    private static volatile LogCapture springKafka;

    @DynamicPropertySource
    static void sidecarsThatRefuseEveryConnection(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", () -> "127.0.0.1:" + BROKER.number());
        registry.add("app.messaging.mail-url", () -> "smtp://127.0.0.1:" + MAIL_SERVER.number());
    }

    /** On top of the two timeouts: the order itself and a cold JVM, still far below Kafka's 60 s defaults. */
    private static final Duration SLACK = Duration.ofSeconds(3);

    @LocalServerPort
    private int port;

    @Value("${spring.kafka.admin.properties.default.api.timeout.ms}")
    private long clusterIdLookupMillis;

    @Value("${spring.kafka.producer.properties.max.block.ms}")
    private long metadataWaitMillis;

    /** The first publish waits out the template's cluster-id lookup, then the producer's wait for metadata. */
    @Test
    void theAppStartsAndAnOrderStillSucceeds() {
        TraceApiClient traces = new TraceApiClient(port);
        long started = System.nanoTime();

        ResponseEntity<String> placed = OrderFixtures.placeOrder(traces.api(), "WIDGET-2", 1);

        assertThat(Duration.ofNanos(System.nanoTime() - started))
                .isLessThan(Duration.ofMillis(clusterIdLookupMillis + metadataWaitMillis)
                        .plus(SLACK));
        String reference =
                PeekabootApi.readJson(placed.getBody()).path("reference").asString();
        traces.awaitTrace(
                TraceApiClient.traceIdOf(placed.getHeaders()),
                TraceApiClient.errorLogged("could not publish order " + reference + " to orders.placed"));
        assertThat(kafkaClients.events())
                .extracting(ILoggingEvent::getFormattedMessage)
                .anyMatch(message -> message.contains("could not be established"));
        assertThat(springKafka.events())
                .anyMatch(event -> event.getLevel() == Level.ERROR
                        && event.getFormattedMessage().contains("topic"));
    }

    @Test
    void aPoisonThatCouldNotBePublishedTurnsTheNextAwayWithTheTruth() {
        TraceApiClient traces = new TraceApiClient(port);

        ResponseEntity<String> first = traces.api().postJson("/api/messages/poison", Map.of());
        ResponseEntity<String> second = traces.api().postJson("/api/messages/poison", Map.of());

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        traces.awaitTrace(
                TraceApiClient.traceIdOf(first.getHeaders()),
                TraceApiClient.errorLogged("could not publish order PK-POISON to orders.placed"));
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(PeekabootApi.readJson(second.getBody()).path("detail").asString(""))
                .isEqualTo("The last poison message could not be published. Try again shortly.");
    }

    /**
     * Attached once the application's logging is configured, which on a first start in the JVM
     * resets Logback and would detach appenders added any earlier; ahead of the first client.
     */
    static class CapturesTheKafkaNoise implements ApplicationContextInitializer<ConfigurableApplicationContext> {

        @Override
        public void initialize(ConfigurableApplicationContext context) {
            kafkaClients = LogCapture.attach("org.apache.kafka", Level.WARN);
            springKafka = LogCapture.attach("org.springframework.kafka", null);
        }
    }

    /** Registered ahead of Spring's extension, so it runs after Spring has closed the context and its shutdown logged. */
    static class ClosesTheCaptures implements AfterAllCallback {

        @Override
        public void afterAll(ExtensionContext extension) {
            // A context that failed to load never ran the initializer; its failure is the one to report.
            if (kafkaClients != null) {
                kafkaClients.close();
                springKafka.close();
            }
            BROKER.close();
            MAIL_SERVER.close();
        }
    }
}

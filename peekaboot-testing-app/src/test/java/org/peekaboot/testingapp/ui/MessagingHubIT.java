package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.microsoft.playwright.APIResponse;
import com.microsoft.playwright.Response;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.integration.MessagingSidecars;
import org.peekaboot.testingapp.integration.ServerTiming;
import org.peekaboot.testingapp.integration.StartsContainers;
import org.peekaboot.testingapp.messaging.OrderTopics;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.peekaboot.testingapp.showcase.Scenario;
import org.peekaboot.testingapp.showcase.ScenarioCatalogue;
import org.peekaboot.testingapp.showcase.Theme;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import tools.jackson.databind.JsonNode;

/** The hub's messaging cards against a real broker and mail sink: each Run lands on the span its card promises. */
@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.messaging.enabled=true")
class MessagingHubIT extends PlaywrightTestBase implements MessagingSidecars {

    private static final Duration PAUSE_TIMEOUT = Duration.ofSeconds(5);

    /** A JS function of the trace JSON: the ids of its CONSUMER spans, or null while it has none. */
    private static final String CONSUMER_SPAN_IDS = """
            trace => {
                const ids = [];
                const walk = span => {
                    if (span.kind === 'CONSUMER') ids.push(span.spanId);
                    (span.children || []).forEach(walk);
                };
                if (trace.data.rootSpan) walk(trace.data.rootSpan);
                return ids.length ? ids : null;
            }""";

    /** A JS function of the trace JSON: the dead-letter publish's id once all three attempts failed, or null before. */
    private static final String DEAD_LETTER_PUBLISH = """
            trace => {
                let failedConsumers = 0;
                let deadLetterPublish = null;
                const walk = span => {
                    if (span.kind === 'CONSUMER' && span.status === 'ERROR') failedConsumers++;
                    if (span.kind === 'PRODUCER' && span.tags['messaging.destination.name'] === '%s') {
                        deadLetterPublish = span.spanId;
                    }
                    (span.children || []).forEach(walk);
                };
                if (trace.data.rootSpan) walk(trace.data.rootSpan);
                return failedConsumers === 3 ? deadLetterPublish : null;
            }""".formatted(OrderTopics.ORDERS_PLACED_DLT);

    @Autowired
    private KafkaListenerEndpointRegistry listeners;

    @Autowired
    private OrderRepository orderRepository;

    @BeforeEach
    void captureBrowserConsole() {
        captureBrowserSignals();
    }

    @Test
    void theHubAddsTheMessagingCardsAfterTheAsyncOnes() {
        List<String> expected = new ArrayList<>(NavigationIT.CARDS);
        expected.addAll(
                expected.indexOf("enrich-notify -> GET /orders/enrich?notify=true") + 1, NavigationIT.MESSAGING_CARDS);

        page.navigate(baseUrl + "/");

        assertThat(ScenarioHub.describeCards(page)).isEqualTo(expected);
    }

    @Test
    void thePartnerCardLinksTheConsumersOwnTrace() {
        page.navigate(baseUrl + "/");

        Response answer = page.waitForResponse(
                response -> response.url().endsWith("/api/messages/partner"),
                () -> ScenarioHub.run(page, "partner-message"));
        String consumerTraceId = readJson(answer.text()).path("traceId").asString();
        String href = ScenarioHub.awaitLink(page, "partner-message");
        JsonNode root = awaitTrace(consumerTraceId, "trace => trace.summary.complete")
                .path("data")
                .path("rootSpan");

        assertThat(ScenarioHub.traceIdOf(href)).isEqualTo(consumerTraceId).isNotEqualTo(traceIdOf(answer));
        assertThat(root.path("kind").asString()).isEqualTo("CONSUMER");
        assertThat(href).endsWith("/spans?span=" + root.path("spanId").asString());
    }

    /**
     * The consumer stays paused until the card itself has read the order's trace complete, so the card already holds
     * the order.placed span it would settle for and has to wait past it. A pause keeps the group membership, so the
     * consumer takes the order the moment it resumes.
     */
    @Test
    void thePlaceOrderCardLandsOnTheConsumer() {
        MessageListenerContainer fulfilment = fulfilment();
        AtomicReference<String> orderTrace = new AtomicReference<>();
        AtomicBoolean cardReadItComplete = new AtomicBoolean();
        page.onResponse(response -> {
            if (response.url().endsWith("/api/orders")
                    && "POST".equals(response.request().method())) {
                orderTrace.set(traceIdOf(response));
            } else if (orderTrace.get() != null
                    && response.url().endsWith("/api/traces/" + orderTrace.get())
                    && response.ok()
                    && readJson(response.text())
                            .path("summary")
                            .path("complete")
                            .asBoolean()) {
                cardReadItComplete.set(true);
            }
        });
        page.navigate(baseUrl + "/");
        fulfilment.pause();
        try {
            // Only a paused container is past its last poll, which could otherwise still hand the order over.
            await().atMost(PAUSE_TIMEOUT).until(fulfilment::isContainerPaused);
            ScenarioHub.run(page, "place-order");
            page.waitForCondition(cardReadItComplete::get);
        } finally {
            fulfilment.resume();
        }
        String traceId = orderTrace.get();
        String href = ScenarioHub.awaitLink(page, "place-order");
        List<String> consumers = consumerSpanIds(traceId);

        assertThat(ScenarioHub.traceIdOf(href)).isEqualTo(traceId);
        assertThat(consumers)
                .singleElement()
                .satisfies(consumer -> assertThat(href).endsWith("/spans?span=" + consumer));
    }

    /** The first failed attempt lands well before the retries and the dead-letter publish the card promises. */
    @Test
    void thePoisonCardWaitsForTheDeadLetterPublish() {
        page.navigate(baseUrl + "/");

        Response answer = page.waitForResponse(
                response -> response.url().endsWith("/api/messages/poison"),
                () -> ScenarioHub.run(page, "poison-message"));
        String traceId = traceIdOf(answer);
        String href = ScenarioHub.awaitLink(page, "poison-message");
        String deadLetterPublish = awaitJson(
                        "/peekaboot/api/traces/" + traceId,
                        DEAD_LETTER_PUBLISH,
                        "trace " + traceId + " never dead-lettered after three failed attempts")
                .asString();

        assertThat(ScenarioHub.awaitOutcome(page, "poison-message", "202, as expected"))
                .startsWith("202, as expected");
        assertThat(ScenarioHub.traceIdOf(href)).isEqualTo(traceId);
        assertThat(href).endsWith("/spans?span=" + deadLetterPublish);
    }

    /**
     * While the consumer still retries one poison the next answers 429. The card says why, and links that request's
     * own trace as soon as it is complete rather than waiting out its poll for a dead-letter publish that never comes.
     */
    @Test
    void aPoisonCardTurnedAwayExplainsWhyAndLinksItsTraceAtOnce() {
        MessageListenerContainer fulfilment = fulfilment();
        page.navigate(baseUrl + "/");
        String inFlight;
        Response turnedAway;
        String href;
        List<Response> tracePolls = new CopyOnWriteArrayList<>();
        page.onResponse(response -> {
            if (response.url().contains("/api/traces/")) {
                tracePolls.add(response);
            }
        });
        fulfilment.pause();
        try {
            await().atMost(PAUSE_TIMEOUT).until(fulfilment::isContainerPaused);
            APIResponse accepted = page.request().post(baseUrl + "/api/messages/poison");
            assertThat(accepted.status()).isEqualTo(202);
            inFlight = ServerTiming.traceId(accepted.headers().get("server-timing"));

            turnedAway = page.waitForResponse(
                    response -> response.url().endsWith("/api/messages/poison"),
                    () -> ScenarioHub.run(page, "poison-message"));
            href = ScenarioHub.awaitLink(page, "poison-message");
        } finally {
            fulfilment.resume();
        }
        awaitJson(
                "/peekaboot/api/traces/" + inFlight,
                DEAD_LETTER_PUBLISH,
                "trace " + inFlight + " never dead-lettered after three failed attempts");

        assertThat(turnedAway.status()).isEqualTo(429);
        assertThat(page.textContent(ScenarioHub.card("poison-message") + " .scenario__outcome"))
                .matches("Unexpected 429 · \\d+ ms\\. "
                        + "A poison message is still being retried\\. Try again in a few seconds\\.");
        assertThat(href).endsWith("#traces/" + traceIdOf(turnedAway) + "/logs");
        // A card that waited out its poll's give-up would have fetched the finished trace again and again.
        assertThat(tracePolls.stream()
                        .filter(poll -> poll.url().contains("/api/traces/" + traceIdOf(turnedAway)))
                        .filter(poll -> readJson(poll.text())
                                .path("summary")
                                .path("complete")
                                .asBoolean(false)))
                .as("fetches of the turned-away trace that found it complete before the card linked it")
                .hasSize(1);
    }

    /** The return card's text sends the visitor from the confirmation to the request's logs. */
    @Test
    void theConfirmationLinksTheReturnsRequestOnItsLogs() {
        CustomerOrder neverPaid = new CustomerOrder();
        neverPaid.setReference("PK-1003");
        neverPaid.setCustomerId(1L);
        neverPaid.setStatus("PLACED");
        neverPaid.setPlacedAt(Instant.parse("2026-08-19T08:05:00Z"));
        orderRepository.save(neverPaid);
        page.navigate(baseUrl + "/returns/new?order=PK-1003");

        page.click("#return-form button[type=submit]");
        page.waitForURL(baseUrl + "/returns/*?via=*");
        String request = page.url().substring(page.url().indexOf("?via=") + "?via=".length());
        String deadLettered = "dead-lettering returns.requested message PK-1003";
        awaitTrace(request, "trace => trace.data.logs.some(log => log.message === '" + deadLettered + "')");
        page.click("#banner-via:not([hidden])");

        overlay.awaitTrace(request);
        overlay.waitFor(".pk-log");
        assertThat(overlay.selectedTab()).isEqualTo("logs");
        assertThat((List<?>) overlay.evaluate(
                        "root => [...root.querySelectorAll('.pk-log__message')].map(message => message.textContent)"))
                .extracting(String::valueOf)
                .contains(deadLettered);
    }

    private MessageListenerContainer fulfilment() {
        return Objects.requireNonNull(listeners.getListenerContainer("fulfilment"), "no fulfilment listener");
    }

    private List<String> consumerSpanIds(String traceId) {
        return awaitJson("/peekaboot/api/traces/" + traceId, CONSUMER_SPAN_IDS, "no CONSUMER span in trace " + traceId)
                .valueStream()
                .map(JsonNode::asString)
                .toList();
    }

    static Stream<Named<Scenario>> messagingRuns() {
        return messagingScenarios(scenario -> scenario.run() != null);
    }

    static Stream<Named<Scenario>> messagingPages() {
        return messagingScenarios(scenario -> scenario.page() != null);
    }

    private static Stream<Named<Scenario>> messagingScenarios(Predicate<Scenario> wanted) {
        return new ScenarioCatalogue(true, true)
                .all().stream()
                        .filter(scenario -> scenario.theme() == Theme.MESSAGING)
                        .filter(wanted)
                        .map(scenario -> Named.of(scenario.id(), scenario));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("messagingRuns")
    void aMessagingRunLandsWhereItsCardPromises(Scenario scenario) {
        new ScenarioWalk(this).assertRunLandsOnItsFocus(scenario);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("messagingPages")
    void aMessagingPageShowsItsBanner(Scenario scenario) {
        new ScenarioWalk(this).assertPageShowsItsBanner(scenario);
    }
}

package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.microsoft.playwright.APIResponse;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.testingapp.Scheduler;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.entity.Person;
import org.peekaboot.testingapp.integration.OrderFixtures;
import org.peekaboot.testingapp.integration.ProfileServiceSidecar;
import org.peekaboot.testingapp.integration.ScheduledJobs;
import org.peekaboot.testingapp.integration.ServerTiming;
import org.peekaboot.testingapp.integration.StartsContainers;
import org.peekaboot.testingapp.integration.TrackingFixtures;
import org.peekaboot.testingapp.order.NewOrder;
import org.peekaboot.testingapp.order.OrderReconciler;
import org.peekaboot.testingapp.order.OrderService;
import org.peekaboot.testingapp.repository.CartLineRepository;
import org.peekaboot.testingapp.repository.PersonRepository;
import org.peekaboot.testingapp.repository.TrackingEventRepository;
import org.peekaboot.testingapp.showcase.Scenario;
import org.peekaboot.testingapp.showcase.ScenarioCatalogue;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Walks the hub as a visitor would: every scenario answers as its card declares and lands on the span it promises.
 * The profile service runs, so the profile scenarios reach their outbound call, and the same server refuses the
 * cart's shipping calls.
 */
@StartsContainers
@SpringBootTest(classes = TestingApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ScenarioWalkIT extends PlaywrightTestBase implements ProfileServiceSidecar {

    /** The job each background scenario's card links the latest run of, fired as the scheduler would; null when it returns no trace id. */
    private static final Map<String, Function<ScheduledTaskHolder, String>> JOBS = Map.of(
            "order-reconciler", tasks -> ScheduledJobs.run(tasks, OrderReconciler.class, "reconcileOrders"),
            "job-logs-error", tasks -> ScheduledJobs.run(tasks, Scheduler.class, "fixedRate"),
            // the job throws by design, so run never returns its trace id
            "failing-job",
                    tasks -> {
                        assertThatThrownBy(() -> ScheduledJobs.run(tasks, Scheduler.class, "fixedDelay"))
                                .isInstanceOf(IllegalStateException.class)
                                .hasMessage("fixedDelay failed");
                        return null;
                    });

    @DynamicPropertySource
    static void shippingFails(DynamicPropertyRegistry registry) {
        registry.add("app.shipping-service.url", () -> ProfileServiceSidecar.httpbinUrl() + "/status/503");
    }

    @BeforeEach
    void captureBrowserConsole() {
        captureBrowserSignals();
    }

    @Autowired
    private ScheduledTaskHolder scheduledTasks;

    @Autowired
    private ScenarioCatalogue catalogue;

    @Autowired
    private PersonRepository personRepository;

    @Autowired
    private OrderService orderService;

    @Autowired
    private CartLineRepository cartLines;

    @Autowired
    private TrackingEventRepository trackingEvents;

    @Autowired
    private PeekabootTracingProperties tracingProperties;

    /**
     * Seeds once per class context. Not a PER_CLASS {@code @BeforeAll}: that instance loads the context before
     * Testcontainers starts the profile service the context reads its address from.
     */
    private static boolean seeded;

    /**
     * The catalogue's runs and pages name person 1, order 1 and a parcel, and the test profile seeds no data. The
     * orders scenario repeats its per-order queries once per order, so it needs as many orders as make a repeat count.
     */
    @BeforeEach
    void seedPersonAndOrders() {
        if (seeded) {
            return;
        }
        Person person = new Person();
        person.setFirstName("Ada");
        person.setLastName("Lovelace");
        person.setEmail("ada@example.com");

        assertThat(personRepository.save(person).getId()).isEqualTo(1L);
        assertThat(placeAnOrder()).isEqualTo(1L);
        for (int order = 2; order <= tracingProperties.getRepeatedQueryThreshold(); order++) {
            placeAnOrder();
        }
        OrderFixtures.fillCart(cartLines);
        TrackingFixtures.seedParcel(trackingEvents);
        seeded = true;
    }

    @Test
    void theWalkCoversTheCatalogueOfItsContext() {
        Set<String> walked = new TreeSet<>();
        Stream.of(runScenarios(), pageScenarios(), backgroundScenarios())
                .flatMap(scenarios -> scenarios)
                .forEach(scenario -> walked.add(scenario.getPayload().id()));

        assertThat(walked)
                .isEqualTo(catalogue.all().stream().map(Scenario::id).collect(Collectors.toCollection(TreeSet::new)));
        assertThat(JOBS.keySet())
                .isEqualTo(backgroundScenarios()
                        .map(scenario -> scenario.getPayload().id())
                        .collect(Collectors.toSet()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("runScenarios")
    void runningAScenarioLandsWhereItsCardPromises(Scenario scenario) {
        new ScenarioWalk(this).assertRunLandsOnItsFocus(scenario);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("pageScenarios")
    void aScenarioPageShowsItsBanner(Scenario scenario) {
        new ScenarioWalk(this).assertPageShowsItsBanner(scenario);
    }

    /** The goods receipt card provokes H2's wording of the refusal, which logback-test.xml keeps off the console. */
    @Test
    void theRefusedReceiptIsLoggedOnItsTrace() {
        String path = catalogue.byId("goods-receipt").orElseThrow().run().path();

        APIResponse refused = page.request().post(baseUrl + path);

        awaitTrace(
                ServerTiming.traceId(refused.headers().get("server-timing")),
                "trace => ['HHH000247: ErrorCode: 22001', 'Value too long for column']"
                        + ".every(start => trace.data.logs.some(log => log.message.startsWith(start)))");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("backgroundScenarios")
    void aBackgroundCardLinksTheLatestRunOfItsJob(Scenario scenario) {
        Instant firedAfter = Instant.now();
        String firedTraceId = JOBS.get(scenario.id()).apply(scheduledTasks);
        new ScenarioWalk(this).assertLatestRunLandsOnItsFocus(scenario, firedAfter, firedTraceId);
    }

    private Long placeAnOrder() {
        return orderService.placeOrder(new NewOrder(1L, "WIDGET-1", 1)).id();
    }

    static Stream<Named<Scenario>> runScenarios() {
        return scenarios(scenario -> scenario.run() != null);
    }

    static Stream<Named<Scenario>> pageScenarios() {
        return scenarios(scenario -> scenario.page() != null);
    }

    static Stream<Named<Scenario>> backgroundScenarios() {
        return scenarios(scenario -> scenario.latestRun() != null);
    }

    private static Stream<Named<Scenario>> scenarios(Predicate<Scenario> wanted) {
        return new ScenarioCatalogue(false, true)
                .all().stream().filter(wanted).map(scenario -> Named.of(scenario.id(), scenario));
    }
}

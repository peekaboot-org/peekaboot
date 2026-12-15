package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.entity.Person;
import org.peekaboot.testingapp.integration.ProfileServiceSidecar;
import org.peekaboot.testingapp.integration.StartsContainers;
import org.peekaboot.testingapp.order.NewOrder;
import org.peekaboot.testingapp.order.OrderService;
import org.peekaboot.testingapp.repository.PersonRepository;
import org.peekaboot.testingapp.showcase.Scenario;
import org.peekaboot.testingapp.showcase.ScenarioCatalogue;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Walks the hub as a visitor would: every scenario answers as its card declares and lands on the span it promises.
 * The profile service runs, so the profile scenarios reach their outbound call.
 */
@StartsContainers
@SpringBootTest(classes = TestingApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ScenarioWalkIT extends PlaywrightTestBase implements ProfileServiceSidecar {

    @Autowired
    private ScenarioCatalogue catalogue;

    @Autowired
    private PersonRepository personRepository;

    @Autowired
    private OrderService orderService;

    @Autowired
    private PeekabootTracingProperties tracingProperties;

    /**
     * Seeds once per class context. Not a PER_CLASS {@code @BeforeAll}: that instance loads the context before
     * Testcontainers starts the profile service the context reads its address from.
     */
    private static boolean seeded;

    /**
     * The catalogue's runs and pages name person 1 and order 1, and the test profile seeds no data. The orders
     * scenario repeats its per-order queries once per order, so it needs as many orders as make a repeat count.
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
        seeded = true;
    }

    @Test
    void theWalkCoversTheCatalogueOfItsContext() {
        assertThat(catalogue.all()).isEqualTo(new ScenarioCatalogue(false).all());
        assertThat(catalogue.all())
                .allSatisfy(scenario -> assertThat(
                                scenario.run() != null || scenario.page() != null || scenario.latestRun() != null)
                        .as(scenario.id())
                        .isTrue());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("runScenarios")
    void runningAScenarioLandsWhereItsCardPromises(Scenario scenario) {
        new ScenarioWalk(this).assertRunLandsOnItsFocus(scenario);
    }

    private Long placeAnOrder() {
        return orderService.placeOrder(new NewOrder(1L, "WIDGET-1", 1)).id();
    }

    static Stream<Named<Scenario>> runScenarios() {
        return new ScenarioCatalogue(false)
                .all().stream()
                        .filter(scenario -> scenario.run() != null)
                        .map(scenario -> Named.of(scenario.id(), scenario));
    }
}

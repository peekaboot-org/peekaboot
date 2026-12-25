package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.peekaboot.testingapp.entity.Person;
import org.peekaboot.testingapp.order.CustomerClient;
import org.peekaboot.testingapp.order.LocalPortSupplier;
import org.peekaboot.testingapp.profile.ProfileClient;
import org.peekaboot.testingapp.repository.CartLineRepository;
import org.peekaboot.testingapp.repository.OrderLineRepository;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.peekaboot.testingapp.repository.PersonRepository;
import org.peekaboot.testingapp.shipping.ShippingRates;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Each outbound call against a server that takes the connection and never answers, with the client timeouts the
 * application ships.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
@Import(ClientTimeoutIT.CustomerLookupOnTheSilentServer.class)
class ClientTimeoutIT extends TestingAppITBase {

    /** Never accepted from: the backlog completes each connection, and no byte comes back. */
    private static final ServerSocket SILENT = listen();

    @Autowired
    private CartLineRepository cartLines;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderLineRepository orderLineRepository;

    @Autowired
    private PersonRepository personRepository;

    @DynamicPropertySource
    static void silentServices(DynamicPropertyRegistry registry) {
        registry.add("app.payment-service.url", ClientTimeoutIT::silentUrl);
        registry.add("app.profile-service.url", ClientTimeoutIT::silentUrl);
        registry.add("app.shipping-service.url", ClientTimeoutIT::silentUrl);
    }

    @AfterAll
    static void hangUp() throws IOException {
        SILENT.close();
    }

    @Test
    void aPaymentThatNeverAnswersFailsAndLeavesNoOrder() {
        OrderFixtures.fillCart(cartLines);
        long orders = orderRepository.count();

        ResponseEntity<String> failed = api.postJson("/api/checkout", Map.of());

        assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(orderRepository.count()).isEqualTo(orders);
    }

    @Test
    void thePersonPageGivesUpOnTheProfileService() {
        Person person = new Person();
        person.setFirstName("Ada");
        person.setLastName("Lovelace");
        person = personRepository.save(person);

        try (LogCapture logs = LogCapture.attach(ProfileClient.class)) {
            assertThat(api.get("/persons/" + person.getId())).contains("unreachable");

            assertThat(logs.events())
                    .singleElement()
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .asString()
                    .contains("I/O error on GET request");
        } finally {
            personRepository.delete(person);
        }
    }

    @Test
    void theCartFallsBackToTheFlatRate() {
        OrderFixtures.fillCart(cartLines);

        try (LogCapture logs = LogCapture.attach(ShippingRates.class)) {
            assertThat(api.get("/cart")).contains("<td id=\"shipping\">9.90</td>");

            assertThat(logs.events()).hasSize(1);
        }
    }

    @Test
    void theOrdersPageGivesUpOnTheCustomerLookup() {
        var order = OrderFixtures.seedOrder(orderRepository, orderLineRepository, 1L, "WIDGET-1");

        try (LogCapture logs = LogCapture.attach(CustomerClient.class)) {
            assertThat(api.get("/orders")).contains(CustomerClient.fallbackName(1L));

            assertThat(logs.events()).hasSize(1);
        } finally {
            OrderFixtures.deleteOrder(orderRepository, orderLineRepository, order);
        }
    }

    private static String silentUrl() {
        return "http://localhost:" + SILENT.getLocalPort();
    }

    private static ServerSocket listen() {
        try {
            return new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @TestConfiguration
    static class CustomerLookupOnTheSilentServer {

        @Bean
        @Primary
        LocalPortSupplier silentPort() {
            return new LocalPortSupplier() {
                @Override
                public int port() {
                    return SILENT.getLocalPort();
                }
            };
        }
    }
}

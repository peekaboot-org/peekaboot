package org.peekaboot.testingapp;

import io.micrometer.tracing.Tracer;
import jakarta.persistence.EntityManager;
import javax.sql.DataSource;
import org.peekaboot.fixtures.DigestFixtureController;
import org.peekaboot.fixtures.HeldConnectionFixtureController;
import org.peekaboot.fixtures.HeldRequestController;
import org.peekaboot.fixtures.LateSpanController;
import org.peekaboot.fixtures.LiteralStatementsFixtureController;
import org.peekaboot.fixtures.MaskingFixtureController;
import org.peekaboot.fixtures.OutcomeFixtureController;
import org.peekaboot.fixtures.PersonSearchFixtureController;
import org.peekaboot.fixtures.PlainStatementFixtureController;
import org.peekaboot.fixtures.QueryFixtureController;
import org.peekaboot.fixtures.RequestEchoController;
import org.peekaboot.fixtures.RequestThreadObservations;
import org.peekaboot.fixtures.StoredProcedureFixtureController;
import org.peekaboot.fixtures.ValidationFixtureController;
import org.peekaboot.fixtures.VisitorMarkupController;
import org.peekaboot.testingapp.integration.NestedConfigPropertiesFixture;
import org.peekaboot.testingapp.order.LocalPortSupplier;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.RestClient;

/**
 * Every test-only bean the ITs assert against, in one place. A class that names its own fixture
 * ({@code @Import}, {@code @EnableConfigurationProperties}) gets a Spring context of its own,
 * and each cached context keeps a Tomcat, a Hikari pool and an H2 alive for the rest of the
 * JVM's life. Registered here, the fixtures join the context the suite already boots.
 *
 * <p>Same trick as {@link DeferredSchedulingConfig}: test sources under the application's own
 * package, a plain {@code @Configuration} the component scan finds without anyone naming it,
 * and the {@code test} and {@code security} profiles, so the fixtures stay out of a real run
 * and out of the screenshot run. {@code auto-security} names its own fixtures
 * ({@code AutoSecuredDashboardIT}). The controllers themselves live in {@code org.peekaboot.fixtures},
 * outside that scan root, so this class alone decides which contexts get them - the same
 * reasoning that keeps {@code PeekabootSecurityConfig} out of it.
 */
@Configuration
@Profile({"test", "security"})
@EnableConfigurationProperties(NestedConfigPropertiesFixture.class)
public class SharedFixturesConfig {

    @Bean
    MaskingFixtureController maskingFixtureController() {
        return new MaskingFixtureController();
    }

    @Bean
    DigestFixtureController digestFixtureController() {
        return new DigestFixtureController();
    }

    @Bean
    OutcomeFixtureController outcomeFixtureController() {
        return new OutcomeFixtureController();
    }

    @Bean
    QueryFixtureController queryFixtureController() {
        return new QueryFixtureController();
    }

    @Bean
    RequestEchoController requestEchoController() {
        return new RequestEchoController();
    }

    @Bean
    LateSpanController lateSpanController(Tracer tracer) {
        return new LateSpanController(tracer);
    }

    @Bean
    HeldRequestController heldRequestController(Tracer tracer) {
        return new HeldRequestController(tracer);
    }

    @Bean
    RequestThreadObservations requestThreadObservations() {
        return new RequestThreadObservations();
    }

    @Bean
    ValidationFixtureController validationFixtureController() {
        return new ValidationFixtureController();
    }

    @Bean
    VisitorMarkupController visitorMarkupController(DataSource dataSource, Tracer tracer) {
        return new VisitorMarkupController(dataSource, tracer);
    }

    @Bean
    LiteralStatementsFixtureController literalStatementsFixtureController(DataSource dataSource) {
        return new LiteralStatementsFixtureController(dataSource);
    }

    @Bean
    PersonSearchFixtureController personSearchFixtureController(EntityManager entityManager) {
        return new PersonSearchFixtureController(entityManager);
    }

    @Bean
    PlainStatementFixtureController plainStatementFixtureController(DataSource dataSource) {
        return new PlainStatementFixtureController(dataSource);
    }

    @Bean
    StoredProcedureFixtureController storedProcedureFixtureController(@Qualifier("inventory") DataSource inventory) {
        return new StoredProcedureFixtureController(inventory);
    }

    @Bean
    HeldConnectionFixtureController heldConnectionFixtureController(
            OrderRepository orders,
            PlatformTransactionManager transactionManager,
            RestClient.Builder restClientBuilder,
            LocalPortSupplier localPort) {
        return new HeldConnectionFixtureController(orders, transactionManager, restClientBuilder, localPort);
    }
}

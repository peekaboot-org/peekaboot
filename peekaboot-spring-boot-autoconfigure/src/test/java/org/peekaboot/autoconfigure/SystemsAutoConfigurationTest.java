package org.peekaboot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.ConnectionString;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.systems.CatalogueEntry;
import org.peekaboot.backend.systems.DeclaredSystem;
import org.peekaboot.backend.systems.DeclaredSystems;
import org.peekaboot.backend.systems.DeclaredSystemsReader;
import org.peekaboot.backend.systems.SystemCatalogues;
import org.peekaboot.backend.systems.SystemKey;
import org.peekaboot.backend.systems.config.RedisSystems;
import org.peekaboot.backend.systems.traffic.LiveTraffic;
import org.peekaboot.backend.systems.traffic.TrafficKey;
import org.peekaboot.backend.systems.traffic.TrafficWindow;
import org.peekaboot.backend.systems.web.SystemsController;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.mongodb.autoconfigure.MongoConnectionDetails;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.web.context.ConfigurableWebApplicationContext;

/** Reads the declared systems of real contexts, each the way the app reads them once it is ready. */
class SystemsAutoConfigurationTest {

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SystemsAutoConfiguration.class))
            .withUserConfiguration(HealthConnectionSourcesConfiguration.class)
            .withPropertyValues("peekaboot.enabled=true");

    private static List<DeclaredSystem> declared(DeclaredSystems systems) {
        systems.markReady();
        return systems.current().declared();
    }

    private static DataSource pool(String poolName, String schema) {
        HikariDataSource pool = new HikariDataSource();
        pool.setPoolName(poolName);
        pool.setJdbcUrl("jdbc:h2:mem:" + poolName);
        pool.setSchema(schema);
        return pool;
    }

    /** A real implementation, since the interface's only abstract method would also fit a lambda. */
    private static final class Kafka implements KafkaConnectionDetails {

        @Override
        public List<String> getBootstrapServers() {
            return List.of("broker-a:9092", "broker-b:9092");
        }
    }

    private static final class Mongo implements MongoConnectionDetails {

        @Override
        public ConnectionString getConnectionString() {
            return new ConnectionString("mongodb://app:s3cret@db1:27017,db2:27018/shop");
        }
    }

    @Test
    void theCatalogueListsWhatTheAppDeclares() {
        contextRunner
                .withBean("orders", DataSource.class, () -> pool("orders-db", "sales"))
                .run(context -> {
                    context.getBean(DeclaredSystems.class).markReady();

                    assertThat(context.getBean(SystemCatalogues.class).current().entries())
                            .extracting(CatalogueEntry::name)
                            .containsExactly("orders-db");
                });
    }

    @Test
    void kafkaBootstrapServersAreDeclared() {
        contextRunner.withBean(KafkaConnectionDetails.class, Kafka::new).run(context -> {
            assertThat(declared(context.getBean(DeclaredSystems.class)))
                    .singleElement()
                    .satisfies(system -> {
                        assertThat(system.key()).isEqualTo(SystemKey.kafkaBootstrap("broker-a:9092"));
                        assertThat(system.details().bootstrapServers())
                                .containsExactly("broker-a:9092", "broker-b:9092");
                    });
            assertThat(context.getBean(DeclaredSystems.class).current().onlyKafka())
                    .isEqualTo(SystemKey.kafkaBootstrap("broker-a:9092"));
        });
    }

    @Test
    void aMongoConnectionStringIsDeclaredByItsHostsAndDatabaseAlone() {
        contextRunner.withBean(MongoConnectionDetails.class, Mongo::new).run(context -> {
            List<DeclaredSystem> declared = declared(context.getBean(DeclaredSystems.class));

            assertThat(declared).singleElement().satisfies(system -> {
                assertThat(system.key()).isEqualTo(SystemKey.store("mongodb", "db1:27017"));
                assertThat(system.details().hosts()).containsExactly("db1:27017", "db2:27018");
                assertThat(system.details().database()).isEqualTo("shop");
            });
            assertThat(declared.toString()).doesNotContain("s3cret").doesNotContain("app:");
        });
    }

    @Test
    void aMongoHostWithoutAPortIsKeyedWithTheDefaultPortAsASpanNamesIt() {
        contextRunner
                .withBean(MongoConnectionDetails.class, () -> () -> new ConnectionString("mongodb://db1/shop"))
                .run(context -> assertThat(declared(context.getBean(DeclaredSystems.class)))
                        .singleElement()
                        .satisfies(
                                system -> assertThat(system.key()).isEqualTo(SystemKey.store("mongodb", "db1:27017"))));
    }

    @Test
    void dataSourcesAreDeclaredWithTheirPoolAndSchema() {
        contextRunner
                .withBean("orders", DataSource.class, () -> pool("orders-db", "sales"))
                .run(context -> assertThat(declared(context.getBean(DeclaredSystems.class)))
                        .singleElement()
                        .satisfies(system -> {
                            assertThat(system.key()).isEqualTo(SystemKey.sqlPool("orders-db"));
                            assertThat(system.details().schema()).isEqualTo("sales");
                            assertThat(system.details().bean()).isEqualTo("orders");
                        }));
    }

    @Test
    void aRedisFactoryAndAMailSenderAreDeclared() {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost("smtp.example.org");
        sender.setPort(587);
        contextRunner
                .withBean(
                        "cacheFactory", RedisConnectionFactory.class, () -> new LettuceConnectionFactory("cache", 6379))
                .withBean("mailSender", JavaMailSenderImpl.class, () -> sender)
                .run(context -> {
                    DeclaredSystems systems = context.getBean(DeclaredSystems.class);

                    assertThat(declared(systems))
                            .extracting(DeclaredSystem::key)
                            .containsExactlyInAnyOrder(
                                    SystemKey.storeFactory("redis", "cacheFactory"),
                                    SystemKey.mail("smtp.example.org:587"));
                    assertThat(systems.current().redisFactories()).hasSize(1);
                    assertThat(systems.current().redisFactoryBeans()).isEqualTo(1);
                });
    }

    @Test
    void urlValuedPropertiesAreDeclaredAsHttpServices() {
        contextRunner
                .withPropertyValues("app.payment-service.url=http://127.0.0.1:18093/pay")
                .run(context -> assertThat(declared(context.getBean(DeclaredSystems.class)))
                        .extracting(DeclaredSystem::key)
                        .containsExactly(SystemKey.httpKey("app.payment-service.url")));
    }

    @Test
    void contextStartsWithoutKafkaMongoOrRedisOnTheClasspath() {
        contextRunner
                .withClassLoader(new FilteredClassLoader(
                        KafkaConnectionDetails.class, MongoConnectionDetails.class, RedisConnectionFactory.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(DeclaredSystems.class).doesNotHaveBean(RedisSystems.class);
                    assertThat(context.getBeansOfType(DeclaredSystemsReader.class))
                            .doesNotContainKeys("peekabootKafkaSystems", "peekabootMongoSystems");
                });
    }

    @Test
    void theReadyEventOfTheOwnContextEndsTheWaitAndAChildsDoesNot() {
        contextRunner.run(context -> {
            DeclaredSystems systems = context.getBean(DeclaredSystems.class);

            try (GenericApplicationContext other = new GenericApplicationContext()) {
                context.publishEvent(
                        new ApplicationReadyEvent(new SpringApplication(), new String[0], other, Duration.ZERO));
                assertThat(systems.isReady()).isFalse();
            }

            // the runner's context is a proxy, and the event names the context the application built
            ConfigurableWebApplicationContext own =
                    context.getSourceApplicationContext(ConfigurableWebApplicationContext.class);
            context.publishEvent(new ApplicationReadyEvent(new SpringApplication(), new String[0], own, Duration.ZERO));
            assertThat(systems.isReady()).isTrue();
        });
    }

    @Test
    void theCatalogueNamesWhatTheLiveTrafficSaw() {
        contextRunner.run(context -> {
            LiveTraffic traffic = context.getBean(LiveTraffic.class);
            traffic.markReady();

            traffic.spanFinished(TraceFixtures.connection("orders-db", "orders"));

            assertThat(context.getBean(SystemCatalogues.class).current().entries())
                    .extracting(CatalogueEntry::name)
                    .containsExactly("orders-db");
        });
    }

    /** The span finished while the context refreshed; the app's own ready event counts it. */
    @Test
    void aSpanBeforeTheReadyEventIsCountedOnceItArrives() {
        contextRunner.run(context -> {
            LiveTraffic traffic = context.getBean(LiveTraffic.class);
            traffic.spanFinished(TraceFixtures.query("select 1"));
            assertThat(traffic.numbers(TrafficWindow.RUN)).isEmpty();

            ConfigurableWebApplicationContext own =
                    context.getSourceApplicationContext(ConfigurableWebApplicationContext.class);
            context.publishEvent(new ApplicationReadyEvent(new SpringApplication(), new String[0], own, Duration.ZERO));

            assertThat(traffic.numbers(TrafficWindow.RUN))
                    .containsOnlyKeys(new TrafficKey.Outgoing(SystemKey.sqlProduct("sql")));
        });
    }

    @Test
    void theSystemsAreServedBesideTheDashboardsOtherEndpoints() {
        contextRunner
                .withConfiguration(AutoConfigurations.of(
                        PeekabootAutoConfiguration.class,
                        DispatcherServletAutoConfiguration.class,
                        PeekabootPathsAutoConfiguration.class))
                .run(context -> assertThat(context)
                        .hasSingleBean(SystemsController.class)
                        .hasBean("peekabootSystemsController")
                        .hasBean("peekabootSystemsService"));
    }

    /** The resolver the callers' names come from belongs to the dashboard, so without it nothing is served. */
    @Test
    void withoutTheDashboardTheSystemsAreNotServed() {
        contextRunner.run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(SystemsController.class));
    }
}

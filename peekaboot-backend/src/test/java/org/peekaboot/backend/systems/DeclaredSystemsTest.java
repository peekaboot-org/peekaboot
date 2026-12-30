package org.peekaboot.backend.systems;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.datasource.DataSourceMatcher;
import org.peekaboot.backend.domain.health.HealthConnection.Host;
import org.peekaboot.backend.systems.config.HttpService;
import org.peekaboot.testsupport.LogCapture;

class DeclaredSystemsTest {

    private final AtomicInteger reads = new AtomicInteger();
    private final AtomicInteger matcherReads = new AtomicInteger();
    private final AtomicInteger httpReads = new AtomicInteger();
    private final AtomicInteger redisReads = new AtomicInteger();
    private final List<DeclaredSystem> declared = new ArrayList<>();
    private List<HttpService> http = List.of();
    private List<RedisFactories.Factory> redisFactories = List.of();
    private DataSourceMatcher matcher;

    private DeclaredSystems systems() {
        DeclaredSystemsReader counting = () -> {
            reads.incrementAndGet();
            return declared;
        };
        return new DeclaredSystems(
                () -> List.of(counting),
                () -> {
                    matcherReads.incrementAndGet();
                    return matcher;
                },
                () -> {
                    httpReads.incrementAndGet();
                    return http;
                },
                () -> {
                    redisReads.incrementAndGet();
                    return redisFactories;
                },
                () -> redisFactories.size() + 1);
    }

    private static DeclaredSystem sql(String bean, String pool) {
        SystemDetails details = SystemDetails.empty().withBean(bean).withPool(pool);
        return new DeclaredSystem(pool == null ? SystemKey.sqlBean(bean) : SystemKey.sqlPool(pool), details);
    }

    private static DeclaredSystem kafka(String server) {
        return new DeclaredSystem(
                SystemKey.kafkaBootstrap(server), SystemDetails.empty().withBootstrapServers(List.of(server)));
    }

    @Test
    void nothingIsReadBeforeTheAppIsReady() {
        DeclaredSystems systems = systems();

        assertThat(systems.current()).isSameAs(SystemConfiguration.NONE);
        assertThat(systems.current()).isSameAs(SystemConfiguration.NONE);

        assertThat(reads).hasValue(0);
        assertThat(matcherReads).hasValue(0);
        assertThat(httpReads).hasValue(0);
        assertThat(redisReads).hasValue(0);
    }

    @Test
    void configurationIsReadOnceAndKeptOnceTheAppIsReady() {
        DeclaredSystems systems = systems();
        systems.markReady();

        SystemConfiguration first = systems.current();
        SystemConfiguration second = systems.current();

        assertThat(second).isSameAs(first);
        assertThat(reads).hasValue(1);
        assertThat(httpReads).hasValue(1);
    }

    @Test
    void oneDeclaredKafkaClaimsEveryKafkaSpan() {
        DeclaredSystems systems = systems();
        systems.markReady();
        assertThat(systems.current().onlyKafka()).isNull();

        declared.add(kafka("broker-a:9092"));
        DeclaredSystems one = systems();
        one.markReady();
        assertThat(one.current().onlyKafka()).isEqualTo(SystemKey.kafkaBootstrap("broker-a:9092"));

        declared.add(kafka("broker-b:9092"));
        DeclaredSystems two = systems();
        two.markReady();
        assertThat(two.current().onlyKafka()).isNull();
    }

    @Test
    void aBeansKeyIsItsPoolWhenThePoolHasANameOfItsOwn() {
        declared.add(sql("dataSource", "orders-db"));
        declared.add(sql("inventoryDataSource", null));
        DeclaredSystems systems = systems();
        systems.markReady();

        assertThat(systems.current().sqlKeyByBean())
                .containsEntry("dataSource", SystemKey.sqlPool("orders-db"))
                .containsEntry("inventoryDataSource", SystemKey.sqlBean("inventoryDataSource"));
    }

    @Test
    void theHttpServicesAreDeclaredAndMatchedByTheirUrls() {
        http = List.of(new HttpService(
                "app.payment-service.url", "http", "127.0.0.1", 18093, List.of(), "http://127.0.0.1:18093"));
        DeclaredSystems systems = systems();
        systems.markReady();

        SystemConfiguration configuration = systems.current();

        assertThat(configuration.declared()).singleElement().satisfies(system -> {
            assertThat(system.key()).isEqualTo(SystemKey.httpKey("app.payment-service.url"));
            assertThat(system.details().configKey()).isEqualTo("app.payment-service.url");
            assertThat(system.details().baseUrl()).isEqualTo("http://127.0.0.1:18093");
        });
        assertThat(configuration.http().match("http://127.0.0.1:18093/pay")).isPresent();
    }

    @Test
    void aKeyDeclaredTwiceIsDeclaredOnce() {
        declared.add(kafka("broker-a:9092"));
        declared.add(kafka("broker-a:9092"));
        DeclaredSystems systems = systems();
        systems.markReady();

        assertThat(systems.current().declared()).hasSize(1);
    }

    @Test
    void theRedisFactoriesAndTheirBeanCountReachTheConfiguration() {
        redisFactories = List.of(new RedisFactories.Factory(
                "cache", List.of(new Host("cache", 6379)), 2, SystemKey.storeFactory("redis", "cache")));
        DeclaredSystems systems = systems();
        systems.markReady();

        assertThat(systems.current().redisFactories()).isEqualTo(redisFactories);
        assertThat(systems.current().redisFactoryBeans()).isEqualTo(2);
    }

    @Test
    void theDataSourcesAreResolvedOnceForTheRun() {
        DataSource dataSource = new JdbcDataSource();
        matcher = new DataSourceMatcher(Map.of("dataSource", dataSource), source -> Optional.empty());
        DeclaredSystems systems = systems();
        systems.markReady();

        assertThat(systems.current().dataSources()).isNotNull();
        assertThat(systems.current().dataSources().beanFor("anything")).contains("dataSource");
        assertThat(matcherReads).hasValue(1);
    }

    @Test
    void anApplicationWithoutDataSourcesResolvesNone() {
        DeclaredSystems systems = systems();
        systems.markReady();

        assertThat(systems.current().dataSources()).isNull();
    }

    @Test
    void aReaderThatThrowsNamesNothingAndIsReadOnce() {
        AtomicInteger failingReads = new AtomicInteger();
        DeclaredSystemsReader failing = () -> {
            failingReads.incrementAndGet();
            throw new IllegalStateException("no connection details");
        };
        declared.add(kafka("broker-a:9092"));
        DeclaredSystemsReader working = () -> declared;
        DeclaredSystems systems = new DeclaredSystems(
                () -> List.of(failing, working), () -> null, () -> http, () -> redisFactories, () -> 0);
        systems.markReady();

        try (LogCapture log = LogCapture.attach(DeclaredSystems.class)) {
            SystemConfiguration first = systems.current();
            SystemConfiguration second = systems.current();

            assertThat(second).isSameAs(first);
            assertThat(failingReads).hasValue(1);
            assertThat(first.declared())
                    .extracting(DeclaredSystem::key)
                    .containsExactly(SystemKey.kafkaBootstrap("broker-a:9092"));
            assertThat(log.events()).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .matches("Peekaboot systems: could not read the systems .* declares"
                                + " \\(java.lang.IllegalStateException: no connection details\\); it names none");
            });
        }
    }

    @Test
    void aSourceThatThrowsNamesNothingWhileTheOthersStillCount() {
        redisFactories = List.of(new RedisFactories.Factory(
                "cache", List.of(new Host("cache", 6379)), 1, SystemKey.storeFactory("redis", "cache")));
        DeclaredSystems systems = new DeclaredSystems(
                List::of,
                () -> {
                    throw new IllegalStateException("beans");
                },
                () -> {
                    throw new IllegalStateException("keys");
                },
                () -> redisFactories,
                () -> {
                    throw new IllegalStateException("count");
                });
        systems.markReady();

        try (LogCapture log = LogCapture.attach(DeclaredSystems.class)) {
            SystemConfiguration configuration = systems.current();

            assertThat(configuration.dataSources()).isNull();
            assertThat(configuration.http().match("http://127.0.0.1:1/x")).isEmpty();
            assertThat(configuration.redisFactories()).isEqualTo(redisFactories);
            assertThat(configuration.redisFactoryBeans()).isZero();
            assertThat(log.events())
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly(
                            "Peekaboot systems: could not read the systems the HTTP service keys declares"
                                    + " (java.lang.IllegalStateException: keys); it names none",
                            "Peekaboot systems: could not read the systems the data sources declares"
                                    + " (java.lang.IllegalStateException: beans); it names none",
                            "Peekaboot systems: could not read the systems the Redis connection factory beans declares"
                                    + " (java.lang.IllegalStateException: count); it names none");
        }
    }
}

package org.peekaboot.backend.systems;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.tracing.Span;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.analysis.CallTypes;
import org.peekaboot.backend.datasource.DataSourceMatcher;
import org.peekaboot.backend.domain.health.HealthConnection.Host;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.systems.SystemCall.Direction;
import org.peekaboot.backend.systems.SystemCall.Topic;
import org.peekaboot.backend.systems.config.HttpService;
import org.peekaboot.backend.systems.config.HttpServiceMatcher;
import org.peekaboot.backend.tracing.event.CapturedExceptionInfo;
import org.peekaboot.backend.tracing.event.SpanData;

class SpanSystemsTest {

    private static final Instant START = Instant.parse("2026-12-30T10:00:00Z");

    private final SpanSystems systems = new SpanSystems(new MaskingEngine());

    private static SpanData span(
            String name, Span.@Nullable Kind kind, @Nullable String parentId, Map<String, String> tags) {
        return new SpanData("t", "s", parentId, false, name, kind, START, START, tags, List.of(), null, 1);
    }

    private static SpanData span(String name, Span.@Nullable Kind kind, Map<String, String> tags) {
        return span(name, kind, "p", tags);
    }

    private static SpanData failedSpan(String name, Span.Kind kind, Map<String, String> tags) {
        return new SpanData(
                "t",
                "s",
                "p",
                false,
                name,
                kind,
                START,
                START,
                tags,
                List.of(),
                new CapturedExceptionInfo("java.io.IOException", "refused", null),
                1);
    }

    private SystemCall call(SpanData span, SystemConfiguration config) {
        SystemCall call = systems.of(span, CallTypes.of(span, false), config);
        assertThat(call).isNotNull();
        return call;
    }

    private static SystemConfiguration configWith(
            DataSourceMatcher.@Nullable Resolved dataSources,
            Map<String, SystemKey> sqlKeyByBean,
            List<RedisFactories.Factory> redisFactories,
            int redisFactoryBeans,
            @Nullable SystemKey onlyKafka,
            List<HttpService> http) {
        return new SystemConfiguration(
                List.of(),
                dataSources,
                new HttpServiceMatcher(http),
                sqlKeyByBean,
                redisFactories,
                redisFactoryBeans,
                onlyKafka);
    }

    private static SystemConfiguration withHttp(HttpService... services) {
        return configWith(null, Map.of(), List.of(), 0, null, List.of(services));
    }

    private static SystemConfiguration withRedis(List<RedisFactories.Factory> factories) {
        return configWith(null, Map.of(), factories, factories.size(), null, List.of());
    }

    private static RedisFactories.Factory redisFactory(String bean, String host, int port) {
        return new RedisFactories.Factory(
                bean, List.of(new Host(host, port)), 0, SystemKey.storeFactory("redis", bean));
    }

    private static Map<String, String> redisCommand(String address, String port) {
        return Map.of(
                "db.system", "redis", "db.operation", "get", "net.sock.peer.addr", address, "net.sock.peer.port", port);
    }

    private static Map<String, String> statement(Map<String, String> extra) {
        Map<String, String> tags = new HashMap<>(Map.of("db.system.name", "mysql", "db.query.text", "select 1"));
        tags.putAll(extra);
        return tags;
    }

    @Test
    void aGeneratedDatabaseNamespaceNamesNoDatabase() {
        SystemCall call = call(
                span(
                        "select",
                        Span.Kind.CLIENT,
                        statement(Map.of("db.namespace", "2f0d6a3c-8b1e-4c57-9a4e-6d1b0c7e5f21"))),
                SystemConfiguration.NONE);

        assertThat(call.key()).isEqualTo(SystemKey.sqlProduct("mysql"));
        assertThat(call.seen().database()).isNull();
    }

    @Test
    void aStatementOnANamedPoolBelongsToThatPool() {
        SystemCall call = call(
                span("select", Span.Kind.CLIENT, statement(Map.of("jdbc.datasource.pool", "orders-db"))),
                SystemConfiguration.NONE);

        assertThat(call.key()).isEqualTo(SystemKey.sqlPool("orders-db"));
        assertThat(call.counted()).isTrue();
        assertThat(call.seen().pool()).isEqualTo("orders-db");
    }

    @Test
    void aStatementOnAnUnnamedPoolBelongsToItsBean() {
        DataSource dataSource = new JdbcDataSource();
        DataSourceMatcher.Resolved resolved =
                new DataSourceMatcher(Map.of("dataSource", dataSource), source -> Optional.empty()).resolve();
        SystemConfiguration config = configWith(
                resolved, Map.of("dataSource", SystemKey.sqlBean("dataSource")), List.of(), 0, null, List.of());

        SystemCall call = call(
                span("select", Span.Kind.CLIENT, statement(Map.of("jdbc.datasource.pool", "HikariPool-1"))), config);

        assertThat(call.key()).isEqualTo(SystemKey.sqlBean("dataSource"));
        assertThat(call.seen().bean()).isEqualTo("dataSource");
        assertThat(call.seen().pool()).isNull();
    }

    @Test
    void anEndedRunNamesSqlByPoolThenDatabase() {
        SystemCall call = call(
                span(
                        "select",
                        Span.Kind.CLIENT,
                        statement(Map.of("jdbc.datasource.pool", "HikariPool-2", "db.namespace", "inventory"))),
                SystemConfiguration.NONE);

        assertThat(call.key()).isEqualTo(SystemKey.sqlDatabase("inventory"));
        assertThat(call.seen().database()).isEqualTo("inventory");
        assertThat(call.seen().product()).isEqualTo("MySQL");
    }

    @Test
    void aGeneratedH2DatabaseNameIsNoDatabase() {
        SystemCall call = call(
                span(
                        "connection",
                        Span.Kind.CLIENT,
                        Map.of(
                                "jdbc.datasource.name", "8c1e5d0a-3f4b-4c7e-9a21-6b0d7e3f1a52",
                                "jdbc.query[0]", "select 1",
                                "peekaboot.db.product", "H2")),
                SystemConfiguration.NONE);

        assertThat(call.key()).isEqualTo(SystemKey.sqlProduct("h2"));
        assertThat(call.seen().database()).isNull();
    }

    @Test
    void aStatementWithNoProductEitherIsPlainSql() {
        SystemCall call =
                call(span("query", Span.Kind.CLIENT, Map.of("jdbc.query[0]", "select 1")), SystemConfiguration.NONE);

        assertThat(call.key()).isEqualTo(SystemKey.sqlProduct("sql"));
    }

    @Test
    void connectionAndResultSetSpansReferenceButDoNotCount() {
        Map<String, String> pool = Map.of("jdbc.datasource.pool", "orders-db", "jdbc.datasource.name", "orders");
        SystemCall connection = call(span("connection", Span.Kind.CLIENT, pool), SystemConfiguration.NONE);
        SystemCall resultSet = call(
                span(
                        "result-set",
                        Span.Kind.CLIENT,
                        Map.of("jdbc.row-count", "3", "jdbc.datasource.pool", "orders-db")),
                SystemConfiguration.NONE);

        assertThat(connection.key()).isEqualTo(SystemKey.sqlPool("orders-db"));
        assertThat(connection.counted()).isFalse();
        assertThat(resultSet.key()).isEqualTo(SystemKey.sqlPool("orders-db"));
        assertThat(resultSet.counted()).isFalse();
    }

    @Test
    void aFailedConnectionCountsAsAFailedCall() {
        SystemCall call = call(
                failedSpan(
                        "connection",
                        Span.Kind.CLIENT,
                        Map.of("jdbc.datasource.pool", "orders-db", "jdbc.datasource.name", "orders")),
                SystemConfiguration.NONE);

        assertThat(call.counted()).isTrue();
        assertThat(call.failed()).isTrue();
    }

    @Test
    void aRedisCommandBelongsToTheOnlyFactory() {
        SystemConfiguration config = withRedis(List.of(redisFactory("cache", "cache", 6379)));

        SystemCall call = call(span("get", Span.Kind.CLIENT, redisCommand("elsewhere", "1")), config);

        assertThat(call.key()).isEqualTo(SystemKey.storeFactory("redis", "cache"));
        assertThat(call.counted()).isTrue();
        assertThat(call.seen().bean()).isEqualTo("cache");
    }

    @Test
    void aRedisCommandOfSeveralFactoriesGoesByPeer() {
        SystemConfiguration config =
                withRedis(List.of(redisFactory("cache", "cache", 6379), redisFactory("sessions", "sessions", 6380)));

        SystemCall call = call(span("get", Span.Kind.CLIENT, redisCommand("sessions", "6380")), config);

        assertThat(call.key()).isEqualTo(SystemKey.storeFactory("redis", "sessions"));
    }

    @Test
    void anEndedRunKeysAStoreByHost() {
        SystemCall call =
                call(span("get", Span.Kind.CLIENT, redisCommand("10.0.0.5", "6379")), SystemConfiguration.NONE);

        assertThat(call.key()).isEqualTo(SystemKey.store("redis", "10.0.0.5:6379"));
        assertThat(call.seen().hosts()).containsExactly("10.0.0.5:6379");
        assertThat(call.seen().product()).isEqualTo("Redis");
    }

    @Test
    void aStoreWithoutAHostIsKeyedByItsProduct() {
        SystemCall call = call(
                span("find", Span.Kind.CLIENT, Map.of("db.system", "cassandra", "db.operation", "select")),
                SystemConfiguration.NONE);

        assertThat(call.key()).isEqualTo(SystemKey.storeProduct("cassandra"));
    }

    @Test
    void aMongoSpanMatchesItsDeclaredSystemWhateverTheConnectionStringLeavesOut() {
        Map<String, String> tags =
                Map.of("db.system", "mongodb", "db.operation", "find", "server.address", "db1", "server.port", "27017");

        SystemCall call = call(span("find", Span.Kind.CLIENT, tags), SystemConfiguration.NONE);

        assertThat(call.key()).isEqualTo(SystemKey.store("mongodb", "db1"));
        assertThat(call.key()).isEqualTo(SystemKey.store("mongodb", "db1:27017"));
    }

    @Test
    void aMongoSpanOnAnotherPortIsAnotherSystem() {
        Map<String, String> tags =
                Map.of("db.system", "mongodb", "db.operation", "find", "server.address", "db1", "server.port", "27018");

        SystemCall call = call(span("find", Span.Kind.CLIENT, tags), SystemConfiguration.NONE);

        assertThat(call.key()).isNotEqualTo(SystemKey.store("mongodb", "db1"));
    }

    private static DeclaredSystem declaredMongo(String... hosts) {
        return new DeclaredSystem(
                SystemKey.store("mongodb", hosts[0]),
                SystemDetails.empty().withProduct("MongoDB").withHosts(List.of(hosts)));
    }

    private static SystemConfiguration declaring(DeclaredSystem... systems) {
        return new SystemConfiguration(
                List.of(systems), null, new HttpServiceMatcher(List.of()), Map.of(), List.of(), 0, null);
    }

    private SystemCall mongoSpan(String host, String port, SystemConfiguration config) {
        Map<String, String> tags =
                Map.of("db.system", "mongodb", "db.operation", "find", "server.address", host, "server.port", port);
        return call(span("find", Span.Kind.CLIENT, tags), config);
    }

    @Test
    void aSpanToAnyHostOfAReplicaSetNamesTheConfiguredSystem() {
        SystemConfiguration config =
                declaring(declaredMongo("db1:27017", "db2:27017", "db3:27017"), declaredMongo("audit1:27017"));

        assertThat(mongoSpan("db2", "27017", config).key()).isEqualTo(SystemKey.store("mongodb", "db1:27017"));
        assertThat(mongoSpan("audit1", "27017", config).key()).isEqualTo(SystemKey.store("mongodb", "audit1"));
    }

    @Test
    void aReplicaSetHostWrittenWithoutAPortMatchesItsDefaultPort() {
        SystemConfiguration config = declaring(declaredMongo("db1", "db2"), declaredMongo("audit1"));

        assertThat(mongoSpan("db2", "27017", config).key()).isEqualTo(SystemKey.store("mongodb", "db1"));
    }

    @Test
    void aMongoSpanToAHostNoStoreListsKeepsItsOwnSystemWhereSeveralAreConfigured() {
        SystemConfiguration config = declaring(declaredMongo("db1:27017", "db2:27017"), declaredMongo("audit1:27017"));

        assertThat(mongoSpan("elsewhere", "27017", config).key())
                .isEqualTo(SystemKey.store("mongodb", "elsewhere:27017"));
    }

    @Test
    void theOnlyConfiguredMongoStoreTakesEverySpanOfItsProduct() {
        SystemConfiguration config = declaring(declaredMongo("cluster0.abc.mongodb.net"));

        SystemCall call = mongoSpan("ac-1-shard-00-01.abc.mongodb.net", "27017", config);

        assertThat(call.key()).isEqualTo(SystemKey.store("mongodb", "cluster0.abc.mongodb.net"));
        assertThat(call.seen().hosts()).containsExactly("ac-1-shard-00-01.abc.mongodb.net:27017");
    }

    @Test
    void aConfiguredMongoStoreClaimsNoSpanOfAnotherProduct() {
        SystemConfiguration config = declaring(declaredMongo("db1:27017"));

        SystemCall call = call(
                span("find", Span.Kind.CLIENT, Map.of("db.system", "cassandra", "db.operation", "select")), config);

        assertThat(call.key()).isEqualTo(SystemKey.storeProduct("cassandra"));
    }

    @Test
    void kafkaSpansBelongToTheOneDeclaredCluster() {
        SystemKey only = SystemKey.kafkaBootstrap("broker:9092");
        SystemConfiguration config = configWith(null, Map.of(), List.of(), 0, only, List.of());

        SystemCall call = call(
                span(
                        "orders.placed send",
                        Span.Kind.PRODUCER,
                        Map.of("messaging.system", "kafka", "peer.service", "Apache Kafka: abc")),
                config);

        assertThat(call.key()).isEqualTo(only);
    }

    @Test
    void kafkaSpansOfAnEndedRunGoByClusterId() {
        SystemCall call = call(
                span(
                        "orders.placed send",
                        Span.Kind.PRODUCER,
                        Map.of("messaging.system", "kafka", "peer.service", "Apache Kafka: abc")),
                SystemConfiguration.NONE);

        assertThat(call.key()).isEqualTo(SystemKey.kafkaCluster("abc"));
        assertThat(call.seen().clusterId()).isEqualTo("abc");
    }

    @Test
    void aBrokerWithoutAClusterIdIsOneSystemPerProduct() {
        SystemCall call = call(
                span("orders send", Span.Kind.PRODUCER, Map.of("messaging.system", "rabbitmq")),
                SystemConfiguration.NONE);

        assertThat(call.key()).isEqualTo(SystemKey.broker("rabbitmq"));
    }

    @Test
    void aProducerSendsAndAConsumerReceivesItsTopic() {
        SystemCall sent = call(
                span(
                        "orders.placed send",
                        Span.Kind.PRODUCER,
                        Map.of("messaging.system", "kafka", "messaging.destination.name", "orders.placed")),
                SystemConfiguration.NONE);
        SystemCall received = call(
                span(
                        "orders.placed process",
                        Span.Kind.CONSUMER,
                        Map.of("messaging.system", "kafka", "messaging.source.name", "orders.placed")),
                SystemConfiguration.NONE);

        assertThat(sent.topic()).isEqualTo(new Topic("orders.placed", Direction.SEND));
        assertThat(sent.counted()).isTrue();
        assertThat(received.topic()).isEqualTo(new Topic("orders.placed", Direction.RECEIVE));
        assertThat(received.counted()).isTrue();
    }

    @Test
    void aConsumersTopicMayComeFromEitherTag() {
        SystemCall received = call(
                span(
                        "orders.placed process",
                        Span.Kind.CONSUMER,
                        Map.of("messaging.system", "rabbitmq", "messaging.destination.name", "orders.placed")),
                SystemConfiguration.NONE);

        assertThat(received.topic()).isEqualTo(new Topic("orders.placed", Direction.RECEIVE));
    }

    private static HttpService paymentService() {
        return new HttpService(
                "app.payment-service.url", "http", "127.0.0.1", 18093, List.of(), "http://127.0.0.1:18093");
    }

    @Test
    void anOutgoingCallBelongsToTheLongestMatchingKey() {
        HttpService whole = new HttpService(
                "app.other.url", "http", "127.0.0.1", 18093, List.of("delay"), "http://127.0.0.1:18093");

        SystemCall call = call(
                span(
                        "http get",
                        Span.Kind.CLIENT,
                        Map.of("http.url", "http://127.0.0.1:18093/delay/0.8", "method", "GET")),
                withHttp(paymentService(), whole));

        assertThat(call.key()).isEqualTo(SystemKey.httpKey("app.other.url"));
        assertThat(call.seen().configKey()).isEqualTo("app.other.url");
        assertThat(call.seen().baseUrl()).isEqualTo("http://127.0.0.1:18093");
        assertThat(call.counted()).isTrue();
    }

    @Test
    void anOutgoingCallToTheKeysRootBelongsToTheKey() {
        SystemCall call = call(
                span("http get", Span.Kind.CLIENT, Map.of("http.url", "http://127.0.0.1:18093/x", "method", "GET")),
                withHttp(paymentService()));

        assertThat(call.key()).isEqualTo(SystemKey.httpKey("app.payment-service.url"));
    }

    @Test
    void anOutgoingCallWithoutKeyBelongsToItsOrigin() {
        SystemCall call = call(
                span("http get", Span.Kind.CLIENT, Map.of("http.url", "http://h:8080/a/b?x=1", "method", "GET")),
                SystemConfiguration.NONE);

        assertThat(call.key()).isEqualTo(SystemKey.httpOrigin("http://h:8080"));
        assertThat(call.seen().baseUrl()).isEqualTo("http://h:8080");
    }

    @Test
    void anOutgoingUrlWithUserinfoNeverReachesTheSystem() {
        SystemCall call = call(
                span("http get", Span.Kind.CLIENT, Map.of("http.url", "http://u:p@h/x", "method", "GET")),
                SystemConfiguration.NONE);

        assertThat(call.key().toString()).doesNotContain("u:p");
        assertThat(call.seen().toString()).doesNotContain("u:p");
        assertThat(call.key()).isEqualTo(SystemKey.httpOrigin("http://h:80"));
    }

    @Test
    void anOutgoingUrlOfTheMaskingGapShapeNamesNoSystem() {
        Map<String, String> tags = Map.of("http.url", "http://user:12345/x@host/path", "method", "GET");
        SpanData span = span("http get", Span.Kind.CLIENT, tags);

        assertThat(systems.of(span, CallType.OUTGOING, SystemConfiguration.NONE))
                .isNull();
        assertThat(systems.of(span, CallType.OUTGOING, withHttp(paymentService())))
                .isNull();
    }

    @Test
    void anOutgoingSpanWithoutAUrlNamesNoSystem() {
        assertThat(systems.of(
                        span("something", Span.Kind.CLIENT, Map.of("method", "GET")),
                        CallType.OUTGOING,
                        SystemConfiguration.NONE))
                .isNull();
    }

    @Test
    void incomingBackgroundAndAppSpansCallNoSystem() {
        SpanData server = span("http get", Span.Kind.SERVER, Map.of("http.url", "/x"));
        SpanData app = span("method", null, Map.of());

        assertThat(systems.of(server, CallType.INCOMING, SystemConfiguration.NONE))
                .isNull();
        assertThat(systems.of(app, CallType.BACKGROUND, SystemConfiguration.NONE))
                .isNull();
        assertThat(systems.of(app, CallType.APP_CODE, SystemConfiguration.NONE)).isNull();
    }

    @Test
    void aMaintenanceRootIsUpkeep() {
        Map<String, String> pool = Map.of("jdbc.datasource.pool", "orders-db", "jdbc.datasource.name", "orders");

        assertThat(SpanSystems.isUpkeep(span("connection", Span.Kind.CLIENT, null, pool)))
                .isTrue();
        assertThat(SpanSystems.isUpkeep(span("connection", Span.Kind.CLIENT, "parent", pool)))
                .isFalse();
    }

    @Test
    void anIncomingFiveHundredIsFailed() {
        assertThat(SpanSystems.failed(span("http get", Span.Kind.SERVER, Map.of("status", "503", "method", "GET"))))
                .isTrue();
        assertThat(SpanSystems.failed(span("http get", Span.Kind.SERVER, Map.of("status", "404", "method", "GET"))))
                .isFalse();
        assertThat(SpanSystems.failed(span("http get", Span.Kind.CLIENT, Map.of("status", "503", "method", "GET"))))
                .isFalse();
    }
}

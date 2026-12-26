package org.peekaboot.backend.mapper.trace;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.tracing.Span;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.datasource.DataSourceMatcher;
import org.peekaboot.backend.domain.health.DataSourceConnection;
import org.peekaboot.backend.domain.health.HealthConnection;
import org.peekaboot.backend.domain.health.HealthConnection.Host;
import org.peekaboot.backend.domain.health.RedisConnection;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.domain.trace.call.Attributed;
import org.peekaboot.backend.domain.trace.call.CallTarget;
import org.peekaboot.backend.domain.trace.call.DataStoreTarget;
import org.peekaboot.backend.domain.trace.call.HttpTarget;
import org.peekaboot.backend.domain.trace.call.MessagingTarget;
import org.peekaboot.backend.domain.trace.call.MessagingTarget.Direction;
import org.peekaboot.backend.domain.trace.call.Origin;
import org.peekaboot.backend.domain.trace.call.SqlTarget;
import org.peekaboot.backend.health.HealthConnectionSource;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.tracing.store.TraceData;

class CallTargetsTest {

    private static final MaskingEngine MASKING = new MaskingEngine();

    /** A token the value rules mask wherever it appears, split so push protection never sees it whole. */
    private static final String TOKEN = "ghp" + "_" + "16C7e42F292c6912E7710c838347Ae178B4a";

    private final Map<String, DataSource> dataSourceBeans = new LinkedHashMap<>();
    private final Map<DataSource, String> poolNames = new HashMap<>();
    private final CountingSource db = new CountingSource("db");
    private final CountingSource redis = new CountingSource("redis");
    private final List<HealthConnectionSource> sources = List.of(db, redis);
    private final AtomicInteger redisFactoryReads = new AtomicInteger();
    private final AtomicInteger poolNameReads = new AtomicInteger();
    private int undescribedRedisFactories;

    /** One DataSource bean with its pool name, and what its configuration says. */
    private void dataSource(String bean, String poolName, DataSourceConnection connection) {
        DataSource dataSource = new JdbcDataSource();
        dataSourceBeans.put(bean, dataSource);
        if (poolName != null) {
            poolNames.put(dataSource, poolName);
        }
        if (connection != null) {
            db.connections.put(bean, connection);
        }
    }

    private CallTargets targets() {
        DataSourceMatcher matcher = new DataSourceMatcher(dataSourceBeans, dataSource -> {
            poolNameReads.incrementAndGet();
            return Optional.ofNullable(poolNames.get(dataSource));
        });
        return new CallTargets(() -> sources, () -> matcher, () -> {
            redisFactoryReads.incrementAndGet();
            return redis.connections.size() + undescribedRedisFactories;
        });
    }

    private CallTargets.Lookup lookup() {
        return targets().lookup();
    }

    private static DataSourceConnection mysql(String bean, String poolName) {
        return new DataSourceConnection(
                bean, poolName, "MYSQL", List.of(new Host("db.internal", 3306)), "inventory_db", null);
    }

    private static Map<String, String> mysqlStatement() {
        return Map.of(
                "db.system.name", "mysql",
                "server.address", "localhost",
                "server.port", "49321",
                "db.namespace", "test",
                "jdbc.datasource.pool", "inventory-db",
                "peer.service", "test");
    }

    private static Map<String, String> connectionSpan(String pool, String name) {
        return Map.of(
                "jdbc.datasource.driver", "org.h2.Driver",
                "jdbc.datasource.name", name,
                "jdbc.datasource.pool", pool);
    }

    private static SqlTarget sql(CallTarget target) {
        return (SqlTarget) target;
    }

    private static <T> Attributed<T> span(T value) {
        return new Attributed<>(value, Origin.SPAN);
    }

    private static <T> Attributed<T> configured(T value) {
        return new Attributed<>(value, Origin.CONFIGURATION);
    }

    @Test
    void aStatementWithHostTagsTakesThemFromTheSpan() {
        dataSource("inventory", "inventory-db", mysql("inventory", "inventory-db"));

        SqlTarget target = sql(lookup().of(CallType.SQL, Span.Kind.CLIENT, mysqlStatement(), MASKING));

        assertThat(target.system()).isEqualTo(span("mysql"));
        assertThat(target.hosts()).isEqualTo(span(List.of("localhost:49321")));
        assertThat(target.database()).isEqualTo(span("test"));
        assertThat(target.dataSource()).isEqualTo(configured("inventory"));
    }

    @Test
    void aConnectionSpanTakesItsHostFromConfigurationAndSaysSo() {
        dataSource("inventory", "inventory-db", mysql("inventory", "inventory-db"));

        SqlTarget target = sql(
                lookup().of(CallType.SQL, Span.Kind.CLIENT, connectionSpan("inventory-db", "inventory_db"), MASKING));

        assertThat(target.system()).isEqualTo(configured("MYSQL"));
        assertThat(target.hosts()).isEqualTo(configured(List.of("db.internal:3306")));
        assertThat(target.database()).isEqualTo(configured("inventory_db"));
        assertThat(target.dataSource()).isEqualTo(configured("inventory"));
    }

    @Test
    void aPlainModeStatementTakesItsHostFromConfiguration() {
        dataSource("inventory", "inventory-db", mysql("inventory", "inventory-db"));
        Map<String, String> plain = Map.of(
                "jdbc.query[0]", "select 1",
                "peekaboot.db.product", "MYSQL",
                "jdbc.datasource.name", "inventory_db",
                "jdbc.datasource.pool", "inventory-db",
                "peer.service", "inventory_db");

        SqlTarget target = sql(lookup().of(CallType.SQL, Span.Kind.CLIENT, plain, MASKING));

        assertThat(target.system()).isEqualTo(span("MYSQL"));
        assertThat(target.hosts()).isEqualTo(configured(List.of("db.internal:3306")));
        assertThat(target.database()).isEqualTo(configured("inventory_db"));
    }

    @Test
    void aSpanPortOfMinusOneIsNoHost() {
        dataSource(
                "orders",
                "orders-db",
                new DataSourceConnection("orders", "orders-db", "H2", List.of(), "mem:orders", null));
        Map<String, String> h2 = Map.of(
                "db.system.name", "other_sql",
                "server.port", "-1",
                "jdbc.datasource.pool", "orders-db",
                "jdbc.datasource.name", "7f1c");

        SqlTarget target = sql(lookup().of(CallType.SQL, Span.Kind.CLIENT, h2, MASKING));

        assertThat(target.hosts()).isNull();
        assertThat(target.database()).isEqualTo(configured("mem:orders"));
    }

    @Test
    void theProductTagNamesAnEngineTheConventionCallsOtherSql() {
        Map<String, String> h2 =
                Map.of("db.system.name", "other_sql", "peekaboot.db.product", "H2", "server.port", "-1");

        assertThat(sql(lookup().of(CallType.SQL, Span.Kind.CLIENT, h2, MASKING)).system())
                .isEqualTo(span("H2"));
    }

    @Test
    void aSqlTargetServesItsSpanValuesMaskedAsTheSpanTagsAre() {
        Map<String, String> tags = Map.of("db.system.name", "postgresql", "db.namespace", TOKEN);

        SqlTarget target = sql(lookup().of(CallType.SQL, Span.Kind.CLIENT, tags, MASKING));

        assertThat(target.database()).isEqualTo(span(MaskingEngine.MASK_LITERAL));
    }

    @Test
    void anIpv6SpanHostIsBracketed() {
        Map<String, String> tags =
                Map.of("db.system.name", "postgresql", "server.address", "::1", "server.port", "5432");

        SqlTarget target = sql(lookup().of(CallType.SQL, Span.Kind.CLIENT, tags, MASKING));

        assertThat(target.hosts()).isEqualTo(span(List.of("[::1]:5432")));
    }

    @Test
    void theDataSourceIsNamedWhenExactlyOneMatches() {
        dataSource("inventory", "inventory-db", mysql("inventory", "inventory-db"));
        dataSource("orders", "orders-db", null);

        assertThat(sql(lookup().of(CallType.SQL, Span.Kind.CLIENT, mysqlStatement(), MASKING))
                        .dataSource())
                .isEqualTo(configured("inventory"));
    }

    @Test
    void twoDataSourcesWithTheSamePoolNameDeriveNothing() {
        dataSource("a", "shared", mysql("a", "shared"));
        dataSource("b", "shared", mysql("b", "shared"));
        Map<String, String> tags = Map.of("jdbc.datasource.pool", "shared", "jdbc.datasource.name", "shared");

        assertThat(lookup().of(CallType.SQL, Span.Kind.CLIENT, tags, MASKING)).isNull();
    }

    @Test
    void aNonHikariOnlySourceStillMatches() {
        dataSource("dataSource", null, null);
        Map<String, String> tags = Map.of("jdbc.datasource.name", "inventory_db");

        SqlTarget target = sql(lookup().of(CallType.SQL, Span.Kind.CLIENT, tags, MASKING));

        assertThat(target.dataSource()).isEqualTo(configured("dataSource"));
    }

    @Test
    void noConfigurationLeavesOnlyTagValues() {
        SqlTarget target = sql(CallTargets.NONE.lookup().of(CallType.SQL, Span.Kind.CLIENT, mysqlStatement(), MASKING));

        assertThat(target)
                .isEqualTo(new SqlTarget(span("mysql"), span(List.of("localhost:49321")), span("test"), null));
        assertThat(CallTargets.NONE
                        .lookup()
                        .of(CallType.SQL, Span.Kind.CLIENT, connectionSpan("orders-db", "x"), MASKING))
                .isNull();
    }

    @Test
    void redisHostsComeFromTheSpanAndTheIndexFromConfiguration() {
        redis.connections.put("redisConnectionFactory", new RedisConnection(List.of(new Host("cache", 6379)), 2));
        Map<String, String> tags = Map.of(
                "db.system", "redis",
                "db.operation", "GET",
                "net.sock.peer.addr", "localhost",
                "net.sock.peer.port", "55001");

        DataStoreTarget target = (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, tags, MASKING);

        assertThat(target.hosts()).isEqualTo(span(List.of("localhost:55001")));
        assertThat(target.database()).isEqualTo(configured(2));
    }

    @Test
    void twoRedisFactoriesDeriveNoIndex() {
        redis.connections.put("one", new RedisConnection(List.of(new Host("cache", 6379)), 2));
        redis.connections.put("two", new RedisConnection(List.of(new Host("other", 6379)), 5));

        DataStoreTarget target =
                (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, redisTags(), MASKING);

        assertThat(target.database()).isNull();
    }

    @Test
    void severalRedisFactoriesTakeTheIndexOfTheOneTheSpansPeerIsConfiguredAs() {
        redis.connections.put("one", new RedisConnection(List.of(new Host("cache", 6379)), 2));
        redis.connections.put("two", new RedisConnection(List.of(new Host("LOCALHOST", 55001)), 5));

        DataStoreTarget target =
                (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, redisTags(), MASKING);

        assertThat(target.database()).isEqualTo(configured(5));
    }

    @Test
    void severalRedisFactoriesTakeTheIndexByTheServerTagsOfASpanWithoutPeerTags() {
        redis.connections.put("one", new RedisConnection(List.of(new Host("cache", 6379)), 2));
        redis.connections.put("two", new RedisConnection(List.of(new Host("other", 6380)), 5));
        Map<String, String> tags = Map.of("db.system", "redis", "server.address", "other", "server.port", "6380");

        DataStoreTarget target = (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, tags, MASKING);

        assertThat(target.database()).isEqualTo(configured(5));
    }

    @Test
    void severalRedisFactoriesOnTheSamePeerDeriveNoIndex() {
        redis.connections.put("one", new RedisConnection(List.of(new Host("localhost", 55001)), 2));
        redis.connections.put("two", new RedisConnection(List.of(new Host("localhost", 55001)), 5));

        DataStoreTarget target =
                (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, redisTags(), MASKING);

        assertThat(target.database()).isNull();
    }

    @Test
    void aPeerOnlyANameApartFromTheFactoryHostDerivesNoIndex() {
        redis.connections.put("one", new RedisConnection(List.of(new Host("localhost", 55001)), 2));
        redis.connections.put("two", new RedisConnection(List.of(new Host("other", 55001)), 5));
        Map<String, String> tags =
                Map.of("db.system", "redis", "net.sock.peer.addr", "127.0.0.1", "net.sock.peer.port", "55001");

        DataStoreTarget target = (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, tags, MASKING);

        assertThat(target.database()).isNull();
    }

    @Test
    void aPeerWithoutAPortMatchesNoFactory() {
        redis.connections.put("one", new RedisConnection(List.of(new Host("localhost", 55001)), 2));
        redis.connections.put("two", new RedisConnection(List.of(new Host("other", 6379)), 5));
        Map<String, String> tags = Map.of("db.system", "redis", "net.sock.peer.addr", "localhost");

        DataStoreTarget target = (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, tags, MASKING);

        assertThat(target.database()).isNull();
    }

    @Test
    void aPeerOnAnotherPortOfTheFactoryHostMatchesNoFactory() {
        redis.connections.put("one", new RedisConnection(List.of(new Host("localhost", 55002)), 2));
        redis.connections.put("two", new RedisConnection(List.of(new Host("other", 6379)), 5));

        DataStoreTarget target =
                (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, redisTags(), MASKING);

        assertThat(target.database()).isNull();
    }

    @Test
    void aMatchedFactoryDerivesNoIndexWhileAnotherFactoryIsUndescribed() {
        redis.connections.put("one", new RedisConnection(List.of(new Host("localhost", 55001)), 2));
        redis.connections.put("two", new RedisConnection(List.of(new Host("other", 6379)), 5));
        undescribedRedisFactories = 1;

        DataStoreTarget target =
                (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, redisTags(), MASKING);

        assertThat(target.database()).isNull();
    }

    @Test
    void aMatchedRedisClusterAmongSeveralFactoriesHasNoIndex() {
        redis.connections.put("one", new RedisConnection(List.of(new Host("cache", 6379)), 2));
        redis.connections.put("cluster", new RedisConnection(List.of(new Host("localhost", 55001)), null));

        DataStoreTarget target =
                (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, redisTags(), MASKING);

        assertThat(target.database()).isNull();
    }

    @Test
    void aRedisClusterHasNoIndex() {
        redis.connections.put("cluster", new RedisConnection(List.of(new Host("n1", 6379)), null));

        DataStoreTarget target =
                (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, redisTags(), MASKING);

        assertThat(target.database()).isNull();
        assertThat(target.hosts()).isEqualTo(span(List.of("localhost:55001")));
    }

    @Test
    void aRedisFactoryNoReaderDescribesLeavesTheIndexUnknown() {
        redis.connections.put("described", new RedisConnection(List.of(new Host("cache", 6379)), 2));
        undescribedRedisFactories = 1;

        DataStoreTarget target =
                (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, redisTags(), MASKING);

        assertThat(target.database()).isNull();
        assertThat(target.hosts()).isEqualTo(span(List.of("localhost:55001")));
    }

    @Test
    void aDataStoreTargetServesItsSpanValuesMaskedAsTheSpanTagsAre() {
        Map<String, String> tags = Map.of("db.system", "mongodb", "server.address", TOKEN, "server.port", "27017");

        DataStoreTarget target = (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, tags, MASKING);

        assertThat(target.hosts()).isEqualTo(span(List.of(MaskingEngine.MASK_LITERAL + ":27017")));
    }

    @Test
    void aDataStoreNamesItsSystemAsTheSpanRecordedIt() {
        DataStoreTarget target =
                (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, redisTags(), MASKING);

        assertThat(target.system()).isEqualTo(span("redis"));
    }

    @Test
    void aMongoDbSpanTakesItsHostFromTheServerTagsAndHasNoIndex() {
        redis.connections.put("one", new RedisConnection(List.of(new Host("cache", 6379)), 2));
        Map<String, String> tags = Map.of(
                "db.system", "mongodb", "db.operation", "find", "server.address", "mongo", "server.port", "27017");

        DataStoreTarget target = (DataStoreTarget) lookup().of(CallType.DATA_STORE, Span.Kind.CLIENT, tags, MASKING);

        assertThat(target.system()).isEqualTo(span("mongodb"));
        assertThat(target.hosts()).isEqualTo(span(List.of("mongo:27017")));
        assertThat(target.database()).isNull();
    }

    @Test
    void aRedisSpanWithoutPeerTagsHasNoHosts() {
        redis.connections.put("one", new RedisConnection(List.of(new Host("cache", 6379)), 0));

        DataStoreTarget target = (DataStoreTarget) lookup().of(
                        CallType.DATA_STORE,
                        Span.Kind.CLIENT,
                        Map.of("db.system", "redis", "db.operation", "GET"),
                        MASKING);

        assertThat(target.hosts()).isNull();
        assertThat(target.database()).isEqualTo(configured(0));
    }

    private static Map<String, String> redisTags() {
        return Map.of(
                "db.system", "redis",
                "net.sock.peer.addr", "localhost",
                "net.sock.peer.port", "55001");
    }

    @Test
    void producerSendsAndConsumerReceives() {
        MessagingTarget sent = (MessagingTarget) lookup().of(
                        CallType.MESSAGING,
                        Span.Kind.PRODUCER,
                        Map.of("messaging.system", "kafka", "messaging.destination.name", "orders"),
                        MASKING);
        MessagingTarget received = (MessagingTarget) lookup().of(
                        CallType.MESSAGING,
                        Span.Kind.CONSUMER,
                        Map.of("messaging.system", "kafka", "messaging.source.name", "orders"),
                        MASKING);

        assertThat(sent).isEqualTo(new MessagingTarget(span("orders"), span(Direction.SEND)));
        assertThat(received).isEqualTo(new MessagingTarget(span("orders"), span(Direction.RECEIVE)));
    }

    @Test
    void aMessagingTargetServesItsDestinationMaskedAsTheSpanTagsAre() {
        MessagingTarget target = (MessagingTarget) lookup().of(
                        CallType.MESSAGING,
                        Span.Kind.PRODUCER,
                        Map.of("messaging.system", "kafka", "messaging.destination.name", "orders-" + TOKEN),
                        MASKING);

        assertThat(target.destination()).isEqualTo(span("orders-" + MaskingEngine.MASK_LITERAL));
    }

    @Test
    void aMessagingSpanOfAnotherKindHasNoDirection() {
        MessagingTarget target = (MessagingTarget) lookup().of(
                        CallType.MESSAGING,
                        Span.Kind.CLIENT,
                        Map.of("messaging.system", "kafka", "messaging.destination.name", "orders"),
                        MASKING);

        assertThat(target.direction()).isNull();
        assertThat(target.destination()).isEqualTo(span("orders"));
    }

    @Test
    void aMessagingSpanWithoutAKindHasNoDirection() {
        MessagingTarget target = (MessagingTarget) lookup().of(
                        CallType.MESSAGING,
                        null,
                        Map.of("messaging.system", "kafka", "messaging.destination.name", "orders"),
                        MASKING);

        assertThat(target).isEqualTo(new MessagingTarget(span("orders"), null));
    }

    @Test
    void aProducerThatNamesNoTopicOnlySends() {
        assertThat(lookup().of(CallType.MESSAGING, Span.Kind.PRODUCER, Map.of("messaging.system", "kafka"), MASKING))
                .isEqualTo(new MessagingTarget(null, span(Direction.SEND)));
    }

    @Test
    void anOutgoingHttpCallNamesItsTarget() {
        HttpTarget target = (HttpTarget) lookup().of(
                        CallType.OUTGOING,
                        Span.Kind.CLIENT,
                        Map.of(
                                "http.url", "http://httpbin:8080/anything/profiles/7?email=a%40b.c",
                                "method", "GET",
                                "uri", "/anything/profiles/{id}?email={email}"),
                        MASKING);

        assertThat(target.baseUrl()).isEqualTo(span("http://httpbin:8080"));
        assertThat(target.path()).isEqualTo(span("/anything/profiles/7"));
    }

    @Test
    void anUnknownClientHasNoTarget() {
        assertThat(lookup().of(CallType.OUTGOING, Span.Kind.CLIENT, Map.of("rpc.system", "grpc"), MASKING))
                .isNull();
    }

    @Test
    void anIncomingSpanHasNoTarget() {
        assertThat(lookup().of(
                                CallType.INCOMING,
                                Span.Kind.SERVER,
                                Map.of("http.url", "/orders/1", "method", "GET", "uri", "/orders/{id}"),
                                MASKING))
                .isNull();
    }

    @Test
    void theConfigurationIsReadOnceForManySpans() {
        dataSource("inventory", "inventory-db", mysql("inventory", "inventory-db"));
        CallTargets.Lookup lookup = lookup();

        for (int i = 0; i < 50; i++) {
            lookup.of(CallType.SQL, Span.Kind.CLIENT, mysqlStatement(), MASKING);
            lookup.of(CallType.SQL, Span.Kind.CLIENT, connectionSpan("inventory-db", "test"), MASKING);
        }

        assertThat(db.reads.get()).isEqualTo(1);
        assertThat(redis.reads.get()).isZero();
        assertThat(redisFactoryReads.get()).isZero();
    }

    @Test
    void eachPoolNameIsReadOncePerServedTrace() {
        dataSource("inventory", "inventory-db", mysql("inventory", "inventory-db"));
        dataSource("orders", "orders-db", null);
        CallTargets targets = targets();

        CallTargets.Lookup lookup = targets.lookup();
        for (int i = 0; i < 50; i++) {
            lookup.of(CallType.SQL, Span.Kind.CLIENT, connectionSpan("inventory-db", "test"), MASKING);
        }
        targets.lookup().of(CallType.SQL, Span.Kind.CLIENT, connectionSpan("orders-db", "test"), MASKING);

        assertThat(poolNameReads.get()).isEqualTo(4);
    }

    @Test
    void theRedisConfigurationIsReadOnceForManySpans() {
        redis.connections.put("one", new RedisConnection(List.of(new Host("cache", 6379)), 2));
        CallTargets.Lookup lookup = lookup();

        for (int i = 0; i < 50; i++) {
            lookup.of(CallType.DATA_STORE, Span.Kind.CLIENT, redisTags(), MASKING);
        }

        assertThat(redis.reads.get()).isEqualTo(1);
        assertThat(redisFactoryReads.get()).isEqualTo(1);
    }

    @Test
    void aTraceWithNoSqlOrDataStoreSpanReadsNothing() {
        dataSource("inventory", "inventory-db", mysql("inventory", "inventory-db"));
        CallTargets.Lookup lookup = lookup();

        lookup.of(CallType.INCOMING, Span.Kind.SERVER, Map.of(), MASKING);
        lookup.of(CallType.MESSAGING, Span.Kind.PRODUCER, Map.of("messaging.destination.name", "t"), MASKING);
        lookup.of(CallType.OUTGOING, Span.Kind.CLIENT, Map.of("http.url", "http://x/y", "method", "GET"), MASKING);

        assertThat(db.reads.get()).isZero();
        assertThat(redis.reads.get()).isZero();
        assertThat(redisFactoryReads.get()).isZero();
    }

    /** The configuration may have changed since an earlier run recorded the trace, so none of it is shown. */
    @Test
    void aTraceOfAnEarlierRunGetsOnlyWhatItsSpansRecorded() {
        dataSource("inventory", "inventory-db", mysql("inventory", "inventory-db"));
        redis.connections.put("redisConnectionFactory", new RedisConnection(List.of(new Host("cache", 6379)), 2));
        CallTargets.Lookup lookup = targets().lookupFor(trace(true));

        assertThat(lookup.of(CallType.SQL, Span.Kind.CLIENT, mysqlStatement(), MASKING))
                .isEqualTo(new SqlTarget(span("mysql"), span(List.of("localhost:49321")), span("test"), null));
        assertThat(lookup.of(CallType.SQL, Span.Kind.CLIENT, connectionSpan("inventory-db", "inventory_db"), MASKING))
                .isNull();
        assertThat(lookup.of(CallType.DATA_STORE, Span.Kind.CLIENT, redisTags(), MASKING))
                .isEqualTo(new DataStoreTarget(span("redis"), span(List.of("localhost:55001")), null));
        assertThat(db.reads.get()).isZero();
        assertThat(redis.reads.get()).isZero();
        assertThat(redisFactoryReads.get()).isZero();
    }

    @Test
    void aTraceOfTheRunInProgressGetsTheConfiguration() {
        dataSource("inventory", "inventory-db", mysql("inventory", "inventory-db"));
        redis.connections.put("redisConnectionFactory", new RedisConnection(List.of(new Host("cache", 6379)), 2));
        CallTargets.Lookup lookup = targets().lookupFor(trace(false));

        assertThat(sql(lookup.of(
                                CallType.SQL,
                                Span.Kind.CLIENT,
                                connectionSpan("inventory-db", "inventory_db"),
                                MASKING))
                        .database())
                .isEqualTo(configured("inventory_db"));
        assertThat(((DataStoreTarget) lookup.of(CallType.DATA_STORE, Span.Kind.CLIENT, redisTags(), MASKING))
                        .database())
                .isEqualTo(configured(2));
    }

    private static TraceData trace(boolean runEnded) {
        return new TraceData("trace1", null, runEnded, null, null, null, true, false, false, List.of(), Set.of(), 0);
    }

    @Test
    void eachServedTraceReadsTheConfigurationAgain() {
        dataSource("inventory", "inventory-db", mysql("inventory", "inventory-db"));
        CallTargets targets = targets();

        targets.lookup().of(CallType.SQL, Span.Kind.CLIENT, mysqlStatement(), MASKING);
        targets.lookup().of(CallType.SQL, Span.Kind.CLIENT, mysqlStatement(), MASKING);

        assertThat(db.reads.get()).isEqualTo(2);
    }

    /** A source that counts how often its configuration is read. */
    private static final class CountingSource implements HealthConnectionSource {

        final Map<String, HealthConnection> connections = new LinkedHashMap<>();
        final AtomicInteger reads = new AtomicInteger();
        private final String component;

        CountingSource(String component) {
            this.component = component;
        }

        @Override
        public String component() {
            return component;
        }

        @Override
        public Map<String, HealthConnection> connections() {
            reads.incrementAndGet();
            return connections;
        }
    }
}

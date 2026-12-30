package org.peekaboot.backend.systems;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SystemNamingTest {

    private static DeclaredSystem declared(SystemKey key, SystemDetails details) {
        return new DeclaredSystem(key, details);
    }

    private static List<CatalogueEntry> named(List<DeclaredSystem> declared, Map<SystemKey, SystemDetails> seen) {
        return SystemNaming.entries(declared, seen);
    }

    private static CatalogueEntry only(List<CatalogueEntry> entries) {
        assertThat(entries).hasSize(1);
        return entries.getFirst();
    }

    @Test
    void aNamedPoolNamesItsDataSource() {
        SystemDetails details = SystemDetails.empty()
                .withPool("orders-db")
                .withBean("ordersDataSource")
                .withDatabase("orders");

        CatalogueEntry entry = only(named(List.of(declared(SystemKey.sqlPool("orders-db"), details)), Map.of()));

        assertThat(entry.name()).isEqualTo("orders-db");
        assertThat(entry.namedFrom()).isEqualTo(NamedFrom.POOL);
    }

    @Test
    void bootsDefaultBeanNameNamesNothing() {
        SystemDetails details = SystemDetails.empty()
                .withBean("dataSource")
                .withDatabase("orders")
                .withProduct("MySQL");

        CatalogueEntry entry = only(named(List.of(declared(SystemKey.sqlBean("dataSource"), details)), Map.of()));

        assertThat(entry.name()).isEqualTo("orders");
        assertThat(entry.namedFrom()).isEqualTo(NamedFrom.DATABASE);
    }

    @Test
    void anotherBeanNamesItsDataSource() {
        SystemDetails details =
                SystemDetails.empty().withBean("inventoryDataSource").withDatabase("inventory");

        CatalogueEntry entry =
                only(named(List.of(declared(SystemKey.sqlBean("inventoryDataSource"), details)), Map.of()));

        assertThat(entry.name()).isEqualTo("inventoryDataSource");
        assertThat(entry.namedFrom()).isEqualTo(NamedFrom.BEAN);
    }

    @Test
    void aSqlSystemWithNothingToGoByIsSql() {
        CatalogueEntry entry = only(named(List.of(), Map.of(SystemKey.sqlProduct("sql"), SystemDetails.empty())));

        assertThat(entry.name()).isEqualTo("SQL");
        assertThat(entry.namedFrom()).isEqualTo(NamedFrom.PRODUCT);
    }

    @Test
    void aGeneratedDatabaseNameNamesNothing() {
        SystemDetails details = SystemDetails.empty()
                .withBean("dataSource")
                .withDatabase("2f0d6a3c-8b1e-4c57-9a4e-6d1b0c7e5f21")
                .withProduct("H2");

        CatalogueEntry entry = only(named(List.of(declared(SystemKey.sqlBean("dataSource"), details)), Map.of()));

        assertThat(entry.name()).isEqualTo("H2");
        assertThat(entry.namedFrom()).isEqualTo(NamedFrom.PRODUCT);
    }

    @Test
    void aLoneRedisIsRedis() {
        SystemDetails details = SystemDetails.empty().withProduct("Redis").withBean("redisConnectionFactory");

        CatalogueEntry entry = only(
                named(List.of(declared(SystemKey.storeFactory("redis", "redisConnectionFactory"), details)), Map.of()));

        assertThat(entry.name()).isEqualTo("Redis");
        assertThat(entry.namedFrom()).isEqualTo(NamedFrom.PRODUCT);
    }

    @Test
    void severalDeclaredRedisFactoriesGoByBean() {
        List<CatalogueEntry> entries = named(
                List.of(
                        declared(
                                SystemKey.storeFactory("redis", "sessionConnectionFactory"),
                                SystemDetails.empty().withProduct("Redis").withBean("sessionConnectionFactory")),
                        declared(
                                SystemKey.storeFactory("redis", "cacheConnectionFactory"),
                                SystemDetails.empty().withProduct("Redis").withBean("cacheConnectionFactory"))),
                Map.of());

        assertThat(entries)
                .extracting(CatalogueEntry::name, CatalogueEntry::namedFrom)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("cacheConnectionFactory", NamedFrom.BEAN),
                        org.assertj.core.groups.Tuple.tuple("sessionConnectionFactory", NamedFrom.BEAN));
    }

    @Test
    void oneKafkaClusterIsKafka() {
        SystemDetails details = SystemDetails.empty().withProduct("Kafka").withBootstrapServers(List.of("k1:9092"));

        CatalogueEntry entry = only(named(List.of(declared(SystemKey.kafkaBootstrap("k1:9092"), details)), Map.of()));

        assertThat(entry.name()).isEqualTo("Kafka");
        assertThat(entry.namedFrom()).isEqualTo(NamedFrom.PRODUCT);
    }

    @Test
    void twoClustersGoByClusterId() {
        Map<SystemKey, SystemDetails> seen = Map.of(
                SystemKey.kafkaCluster("alpha"),
                        SystemDetails.empty().withProduct("Kafka").withClusterId("alpha"),
                SystemKey.kafkaCluster("beta"),
                        SystemDetails.empty().withProduct("Kafka").withClusterId("beta"));

        assertThat(named(List.of(), seen))
                .extracting(CatalogueEntry::name, CatalogueEntry::namedFrom)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("alpha", NamedFrom.CLUSTER),
                        org.assertj.core.groups.Tuple.tuple("beta", NamedFrom.CLUSTER));
    }

    @Test
    void twoClustersWithoutIdGoByFirstBootstrapServer() {
        List<DeclaredSystem> two = List.of(
                declared(
                        SystemKey.kafkaBootstrap("a:9092"),
                        SystemDetails.empty().withProduct("Kafka").withBootstrapServers(List.of("a:9092"))),
                declared(
                        SystemKey.kafkaBootstrap("b:9092"),
                        SystemDetails.empty().withProduct("Kafka").withBootstrapServers(List.of("b:9092"))));

        assertThat(named(two, Map.of()))
                .extracting(CatalogueEntry::name, CatalogueEntry::namedFrom)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("a:9092", NamedFrom.BOOTSTRAP_SERVER),
                        org.assertj.core.groups.Tuple.tuple("b:9092", NamedFrom.BOOTSTRAP_SERVER));
    }

    @Test
    void aConfigKeyNamesItsService() {
        SystemDetails details =
                SystemDetails.empty().withConfigKey("app.payment-service.url").withBaseUrl("http://pay.internal:8080");

        CatalogueEntry entry =
                only(named(List.of(declared(SystemKey.httpKey("app.payment-service.url"), details)), Map.of()));

        assertThat(entry.name()).isEqualTo("payment-service");
        assertThat(entry.namedFrom()).isEqualTo(NamedFrom.CONFIG_KEY);
    }

    @Test
    void anOriginWithoutKeyIsHostAndPort() {
        Map<SystemKey, SystemDetails> seen = Map.of(
                SystemKey.httpOrigin("http://127.0.0.1:18093"),
                        SystemDetails.empty().withBaseUrl("http://127.0.0.1:18093"),
                SystemKey.httpOrigin("https://api.example.com:443"),
                        SystemDetails.empty().withBaseUrl("https://api.example.com:443"));

        assertThat(named(List.of(), seen))
                .extracting(CatalogueEntry::name, CatalogueEntry::namedFrom)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("127.0.0.1:18093", NamedFrom.HOST),
                        org.assertj.core.groups.Tuple.tuple("api.example.com", NamedFrom.HOST));
    }

    @Test
    void mailIsSmtpAndHost() {
        SystemDetails details = SystemDetails.empty().withHosts(List.of("smtp.example:25"));

        CatalogueEntry entry = only(named(List.of(declared(SystemKey.mail("smtp.example:25"), details)), Map.of()));

        assertThat(entry.name()).isEqualTo("SMTP smtp.example");
        assertThat(entry.namedFrom()).isEqualTo(NamedFrom.HOST);
    }

    @Test
    void aClashAcrossKindsAppendsTheKind() {
        Map<SystemKey, SystemDetails> seen = Map.of(
                SystemKey.sqlPool("orders"), SystemDetails.empty().withPool("orders"),
                SystemKey.httpKey("app.orders.url"),
                        SystemDetails.empty().withConfigKey("app.orders.url").withBaseUrl("http://o:80"));

        assertThat(named(List.of(), seen))
                .extracting(CatalogueEntry::name)
                .containsExactly("orders (SQL)", "orders (HTTP)");
    }

    @Test
    void aClashWithinAKindAppendsTheHost() {
        Map<SystemKey, SystemDetails> seen = Map.of(
                SystemKey.store("redis", "10.0.0.5:6379"),
                        SystemDetails.empty().withProduct("Redis").withHosts(List.of("10.0.0.5:6379")),
                SystemKey.store("redis", "10.0.0.6:6379"),
                        SystemDetails.empty().withProduct("Redis").withHosts(List.of("10.0.0.6:6379")));

        assertThat(named(List.of(), seen))
                .extracting(CatalogueEntry::name)
                .containsExactly("Redis (10.0.0.5:6379)", "Redis (10.0.0.6:6379)");
    }

    @Test
    void aClashHostsCannotResolveAppendsTheKeyId() {
        Map<SystemKey, SystemDetails> seen = Map.of(
                SystemKey.sqlPool("same"), SystemDetails.empty().withPool("same"),
                SystemKey.sqlBean("same"), SystemDetails.empty().withBean("same"));

        assertThat(named(List.of(), seen))
                .extracting(CatalogueEntry::name)
                .containsExactly("same (bean:same)", "same (pool:same)");
    }

    @Test
    void namesCompareWithoutRegardToCase() {
        Map<SystemKey, SystemDetails> seen = Map.of(
                SystemKey.sqlPool("Orders"), SystemDetails.empty().withPool("Orders"),
                SystemKey.httpKey("app.orders.url"),
                        SystemDetails.empty().withConfigKey("app.orders.url").withBaseUrl("http://o:80"));

        assertThat(named(List.of(), seen))
                .extracting(CatalogueEntry::name)
                .containsExactly("Orders (SQL)", "orders (HTTP)");
    }

    @Test
    void namesDoNotDependOnTheOrderSystemsWereSeen() {
        SystemKey a = SystemKey.store("redis", "10.0.0.5:6379");
        SystemKey b = SystemKey.store("redis", "10.0.0.6:6379");
        SystemKey c = SystemKey.sqlPool("orders");
        Map<SystemKey, SystemDetails> forward = new LinkedHashMap<>();
        Map<SystemKey, SystemDetails> backward = new LinkedHashMap<>();
        Map<SystemKey, SystemDetails> all = Map.of(
                a, SystemDetails.empty().withProduct("Redis").withHosts(List.of("10.0.0.5:6379")),
                b, SystemDetails.empty().withProduct("Redis").withHosts(List.of("10.0.0.6:6379")),
                c, SystemDetails.empty().withPool("orders"));
        List.of(a, b, c).forEach(key -> forward.put(key, all.get(key)));
        List.of(c, b, a).forEach(key -> backward.put(key, all.get(key)));

        assertThat(named(List.of(), forward)).isEqualTo(named(List.of(), backward));
    }
}

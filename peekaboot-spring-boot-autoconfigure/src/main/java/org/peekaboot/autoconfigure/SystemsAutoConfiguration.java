package org.peekaboot.autoconfigure;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.peekaboot.backend.datasource.DataSourceMatcher;
import org.peekaboot.backend.datasource.HikariPoolInfo;
import org.peekaboot.backend.dns.ReverseDns;
import org.peekaboot.backend.health.HealthConnectionSource;
import org.peekaboot.backend.lifecycle.ContextEvents;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.systems.DeclaredSystems;
import org.peekaboot.backend.systems.DeclaredSystemsReader;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemCatalogues;
import org.peekaboot.backend.systems.SystemsService;
import org.peekaboot.backend.systems.config.HttpServiceKeys;
import org.peekaboot.backend.systems.config.MailSystems;
import org.peekaboot.backend.systems.config.RedisSystems;
import org.peekaboot.backend.systems.config.SqlSystems;
import org.peekaboot.backend.systems.traffic.LiveTraffic;
import org.peekaboot.backend.systems.web.SystemsController;
import org.peekaboot.backend.tracing.store.TraceStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.mongodb.autoconfigure.MongoConnectionDetails;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * The systems the app is configured for. Every reader looks at beans when the app is ready, never while the context
 * refreshes, so a reader for a library the app does not have is simply absent.
 */
@AutoConfiguration(after = PeekabootAutoConfiguration.class)
@ConditionalOnPeekabootTracing
@Import(MaskingConfiguration.class)
public class SystemsAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public DeclaredSystems peekabootDeclaredSystems(
            ObjectProvider<DeclaredSystemsReader> readers,
            ObjectProvider<DataSourceMatcher> matcher,
            ObjectProvider<RedisSystems> redis,
            ConfigurableEnvironment environment,
            MaskingEngine maskingEngine,
            ConfigurableListableBeanFactory beanFactory) {
        return new DeclaredSystems(
                () -> readers.orderedStream().toList(),
                matcher::getIfAvailable,
                () -> HttpServiceKeys.read(environment, maskingEngine),
                () -> redis.stream()
                        .flatMap(systems -> systems.factories().stream())
                        .toList(),
                () -> PeekabootAutoConfiguration.redisConnectionFactories(beanFactory));
    }

    @Bean
    @ConditionalOnMissingBean
    public SpanSystems peekabootSpanSystems(MaskingEngine maskingEngine) {
        return new SpanSystems(maskingEngine);
    }

    /** The trace store's listener feeds it every span the app finishes, from the first one on. */
    @Bean
    @ConditionalOnMissingBean
    public LiveTraffic peekabootLiveTraffic(SpanSystems spanSystems, DeclaredSystems declaredSystems) {
        return new LiveTraffic(Clock.systemUTC(), spanSystems, declaredSystems);
    }

    @Bean
    @ConditionalOnMissingBean
    public SystemCatalogues peekabootSystemCatalogues(
            DeclaredSystems declaredSystems,
            SpanSystems spanSystems,
            LiveTraffic liveTraffic,
            ObjectProvider<TraceStore> traceStore) {
        return new SystemCatalogues(declaredSystems, spanSystems, liveTraffic::seen, traceStore::getIfAvailable);
    }

    /**
     * Only the app's own context counts: a child context's ready event reaches this one too. The live traffic
     * marks the declared systems ready before it counts the spans it held until now.
     */
    @Bean
    @ConditionalOnMissingBean(name = "peekabootDeclaredSystemsReadyListener")
    public ApplicationListener<ApplicationReadyEvent> peekabootDeclaredSystemsReadyListener(
            LiveTraffic liveTraffic, ApplicationContext applicationContext) {
        return event -> {
            if (ContextEvents.fromOwnContext(event, applicationContext)) {
                liveTraffic.markReady();
            }
        };
    }

    /** Served beside the dashboard's other endpoints, which bring the resolver the callers' names come from. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(ReverseDns.class)
    static class Endpoint {

        @Bean
        @ConditionalOnMissingBean
        public SystemsService peekabootSystemsService(
                SystemCatalogues systemCatalogues,
                LiveTraffic liveTraffic,
                ObjectProvider<TraceStore> traceStore,
                ReverseDns reverseDns) {
            return new SystemsService(systemCatalogues, liveTraffic, traceStore::getIfAvailable, reverseDns);
        }

        @Bean
        @ConditionalOnMissingBean
        public SystemsController peekabootSystemsController(SystemsService systemsService) {
            return new SystemsController(systemsService);
        }
    }

    @Bean
    @ConditionalOnMissingBean(name = "peekabootMailSystems")
    public MailSystems peekabootMailSystems(ObjectProvider<HealthConnectionSource> sources) {
        return new MailSystems(connectionSources(sources));
    }

    private static Supplier<List<HealthConnectionSource>> connectionSources(
            ObjectProvider<HealthConnectionSource> sources) {
        return () -> sources.orderedStream().toList();
    }

    /** Without Hikari no source describes a data source, so there is nothing to read. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "com.zaxxer.hikari.HikariDataSource")
    static class Sql {

        @Bean
        @ConditionalOnMissingBean(name = "peekabootSqlSystems")
        public SqlSystems peekabootSqlSystems(
                ObjectProvider<HealthConnectionSource> sources, ConfigurableListableBeanFactory beanFactory) {
            HikariPoolInfo hikari = new HikariPoolInfo();
            return new SqlSystems(
                    connectionSources(sources),
                    bean -> Optional.ofNullable(ApplicationBeans.ofType(beanFactory, DataSource.class)
                                    .get(bean))
                            .flatMap(hikari::schemaOf));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.data.redis.connection.RedisConnectionFactory")
    static class Redis {

        @Bean
        @ConditionalOnMissingBean(name = "peekabootRedisSystems")
        public RedisSystems peekabootRedisSystems(ObjectProvider<HealthConnectionSource> sources) {
            return new RedisSystems(connectionSources(sources));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails")
    static class Kafka {

        @Bean
        @ConditionalOnMissingBean(name = "peekabootKafkaSystems")
        public DeclaredSystemsReader peekabootKafkaSystems(ObjectProvider<KafkaConnectionDetails> details) {
            return new KafkaSystemsReader(details);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(
            name = {
                "org.springframework.boot.mongodb.autoconfigure.MongoConnectionDetails",
                "com.mongodb.ConnectionString"
            })
    static class Mongo {

        @Bean
        @ConditionalOnMissingBean(name = "peekabootMongoSystems")
        public DeclaredSystemsReader peekabootMongoSystems(ObjectProvider<MongoConnectionDetails> details) {
            return new MongoSystemsReader(details);
        }
    }
}

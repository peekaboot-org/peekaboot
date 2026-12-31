package org.peekaboot.autoconfigure;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.Optional;
import javax.sql.DataSource;
import org.peekaboot.backend.actuator.ActuatorReadings;
import org.peekaboot.backend.actuator.InsightsSource;
import org.peekaboot.backend.actuator.parsed.ActuatorResponseParser;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.config.PeekabootProperties;
import org.peekaboot.backend.config.PeekabootWebConfig;
import org.peekaboot.backend.controller.ErrorDigestController;
import org.peekaboot.backend.controller.HealthController;
import org.peekaboot.backend.controller.LogController;
import org.peekaboot.backend.controller.PeekabootApiController;
import org.peekaboot.backend.controller.PeekabootController;
import org.peekaboot.backend.controller.QueryParameterBinding;
import org.peekaboot.backend.controller.TraceController;
import org.peekaboot.backend.datasource.DataSourceMatcher;
import org.peekaboot.backend.datasource.DataSourceMetadataList;
import org.peekaboot.backend.datasource.HikariPoolInfo;
import org.peekaboot.backend.dns.ReverseDns;
import org.peekaboot.backend.domain.api.ApiDocument;
import org.peekaboot.backend.domain.features.Features;
import org.peekaboot.backend.health.HealthConnectionSource;
import org.peekaboot.backend.insights.InsightsService;
import org.peekaboot.backend.insights.config.InsightsProperties;
import org.peekaboot.backend.lifecycle.ApplicationGitProperties;
import org.peekaboot.backend.lifecycle.web.LifecycleController;
import org.peekaboot.backend.mapper.trace.CallTargets;
import org.peekaboot.backend.mapper.trace.HibernateSqlFormatter;
import org.peekaboot.backend.mapper.trace.SqlFormatter;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.problem.ApiProblemHandler;
import org.peekaboot.backend.service.ActuatorInsightsService;
import org.peekaboot.backend.service.ErrorDigestService;
import org.peekaboot.backend.service.LogSearchService;
import org.peekaboot.backend.service.MetricsService;
import org.peekaboot.backend.service.TraceInsightsService;
import org.peekaboot.backend.stacktrace.StackTraceRules;
import org.peekaboot.backend.systems.SystemCatalogues;
import org.peekaboot.backend.tracing.bridge.otel.OtelSpanExporter;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.digest.ErrorDigest;
import org.peekaboot.backend.tracing.store.TraceStore;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.actuate.autoconfigure.info.ConditionalOnEnabledInfoContributor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.util.ClassUtils;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Core auto-configuration: the dashboard controllers, the actuator/trace services and the
 * servlet web config, each an explicit {@link Bean @Bean} method. Every
 * bean is {@link ConditionalOnMissingBean @ConditionalOnMissingBean}, so an application
 * bean of the same type replaces the default instead of colliding with it. Each bean name takes a
 * {@code peekaboot} prefix, because component scanning names a host's own bean after its class
 * and a second definition under that name stops the context from starting.
 * {@code ServerUrlResolver#DASHBOARD_CONFIG_BEAN_NAME} names the one bean looked up by name.
 *
 * <p>Binds the tracing and insights properties whatever their switches say, so the Config
 * tab shows the switch that turned a feature off.
 */
@AutoConfiguration(after = {PeekabootTracingAutoConfiguration.class, OtelTracingAutoConfiguration.class})
@ConditionalOnPeekabootServlet
@ConditionalOnClass({HealthEndpoint.class, WebMvcConfigurer.class})
@EnableConfigurationProperties({PeekabootProperties.class, PeekabootTracingProperties.class, InsightsProperties.class})
@Import({StackTraceRulesConfiguration.class, MaskingConfiguration.class, ApplicationGitPropertiesConfiguration.class})
public class PeekabootAutoConfiguration {

    private static final String REDIS_CONNECTION_FACTORY =
            "org.springframework.data.redis.connection.RedisConnectionFactory";

    /**
     * Dashboard resource handlers, redirects, interceptor and JSON converter.
     * {@code ServerUrlResolver} checks for this bean by name to decide whether the
     * application serves the dashboard.
     */
    @Bean
    @ConditionalOnMissingBean
    public PeekabootWebConfig peekabootWebConfig() {
        return new PeekabootWebConfig();
    }

    @Bean
    @ConditionalOnMissingBean
    public ActuatorResponseParser peekabootActuatorResponseParser() {
        return new ActuatorResponseParser();
    }

    @Bean
    @ConditionalOnMissingBean
    public ActuatorReadings peekabootActuatorReadings(ObjectProvider<InsightsSource> sources) {
        return new ActuatorReadings(sources.orderedStream().toList());
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public ReverseDns peekabootReverseDns(PeekabootProperties properties) {
        return ReverseDns.start(properties.getReverseDns().isEnabled());
    }

    @Bean
    @ConditionalOnMissingBean
    public ActuatorInsightsService peekabootActuatorInsightsService(
            ActuatorReadings actuatorReadings,
            ActuatorResponseParser actuatorResponseParser,
            MaskingEngine maskingEngine,
            ObjectProvider<DataSourceMetadataList> dataSourceMetadataList,
            ApplicationGitProperties applicationGitProperties,
            ObjectProvider<OverviewGitConfiguration> infoGitContributorOn,
            PeekabootProperties properties,
            InsightsProperties insightsProperties,
            ReverseDns reverseDns) {
        return new ActuatorInsightsService(
                actuatorReadings,
                actuatorResponseParser,
                maskingEngine,
                dataSourceMetadataList,
                infoGitContributorOn.getIfAvailable() != null ? applicationGitProperties : null,
                properties,
                insightsProperties.getHostDetails().isEnabled(),
                reverseDns);
    }

    /** Present exactly where Boot's git info contributor is on, since a host that turns it off keeps git off the Overview too. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnEnabledInfoContributor("git")
    static class OverviewGitConfiguration {}

    /** The registry is absent on an application without Boot's metrics auto-configuration; the service then reports itself unavailable. */
    @Bean
    @ConditionalOnMissingBean
    public MetricsService peekabootMetricsService(
            ObjectProvider<MeterRegistry> meterRegistry,
            MaskingEngine maskingEngine,
            InsightsProperties insightsProperties) {
        return new MetricsService(
                meterRegistry.getIfAvailable(),
                maskingEngine,
                insightsProperties.getHostDetails().isEnabled());
    }

    /** The trace store is absent while {@code peekaboot.tracing.enabled} is false; the service then reports tracing unavailable. */
    @Bean
    @ConditionalOnMissingBean
    public TraceInsightsService peekabootTraceInsightsService(
            ObjectProvider<TraceStore> traceStore,
            MaskingEngine maskingEngine,
            ObjectProvider<SqlFormatter> sqlFormatter,
            PeekabootTracingProperties tracingProperties,
            StackTraceRules stackTraceRules,
            CallTargets callTargets,
            ObjectProvider<SystemCatalogues> systemCatalogues) {
        return new TraceInsightsService(
                traceStore.getIfAvailable(),
                maskingEngine,
                sqlFormatter.getIfAvailable(() -> SqlFormatter.NONE),
                tracingProperties,
                stackTraceRules,
                callTargets,
                systemCatalogues.getIfAvailable(() -> SystemCatalogues.NONE));
    }

    /**
     * Reads the health connection sources and the matcher when a trace is served, not when this bean is built: the
     * sources are absent without the health report, and the data sources are not all created yet.
     */
    @Bean
    @ConditionalOnMissingBean
    public CallTargets peekabootCallTargets(
            ObjectProvider<HealthConnectionSource> sources,
            ObjectProvider<DataSourceMatcher> matcher,
            ConfigurableListableBeanFactory beanFactory) {
        return new CallTargets(
                () -> sources.orderedStream().toList(),
                matcher::getIfAvailable,
                () -> redisConnectionFactories(beanFactory));
    }

    /** Found as the Redis health source finds them, so a factory it cannot describe still counts. */
    static int redisConnectionFactories(ConfigurableListableBeanFactory beanFactory) {
        ClassLoader classLoader = beanFactory.getBeanClassLoader();
        return ClassUtils.isPresent(REDIS_CONNECTION_FACTORY, classLoader)
                ? ApplicationBeans.ofType(
                                beanFactory, ClassUtils.resolveClassName(REDIS_CONNECTION_FACTORY, classLoader))
                        .size()
                : 0;
    }

    /**
     * Beside the health report's own sources, not in them: those describe HikariCP pools only, and an application can
     * exclude the health auto-configuration alone. Without HikariCP no pool has a name, so the one DataSource an
     * application has is still the match.
     */
    @Configuration(proxyBeanMethods = false)
    // every member is a nested configuration, but Spring instantiates a configuration class whatever it holds
    @SuppressWarnings("PMD.InstantiableUtilityClass")
    static class DataSourceMatcherConfiguration {

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(name = "com.zaxxer.hikari.HikariDataSource")
        static class WithHikari {

            @Bean
            @ConditionalOnMissingBean
            public DataSourceMatcher peekabootDataSourceMatcher(ConfigurableListableBeanFactory beanFactory) {
                return new DataSourceMatcher(
                        ApplicationBeans.ofType(beanFactory, DataSource.class), new HikariPoolInfo()::poolNameOf);
            }
        }

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnMissingClass("com.zaxxer.hikari.HikariDataSource")
        static class WithoutHikari {

            @Bean
            @ConditionalOnMissingBean
            public DataSourceMatcher peekabootDataSourceMatcher(ConfigurableListableBeanFactory beanFactory) {
                return new DataSourceMatcher(
                        ApplicationBeans.ofType(beanFactory, DataSource.class), dataSource -> Optional.empty());
            }
        }
    }

    /** The features are read once: every input is settled by the time the context has built this bean. */
    @Bean
    @ConditionalOnMissingBean
    public PeekabootController peekabootController(
            ActuatorInsightsService actuatorInsightsService,
            TraceInsightsService traceInsightsService,
            MetricsService metricsService,
            PeekabootProperties properties,
            PeekabootTracingProperties tracingProperties,
            ObjectProvider<InsightsService> insightsService,
            ObjectProvider<OtelSpanExporter> otelSpanExporter,
            ObjectProvider<LifecycleController> lifecycleController,
            ObjectProvider<HealthController> healthController,
            ListableBeanFactory beanFactory) {
        Features features = new Features(
                traceInsightsService.isTracingAvailable(),
                otelSpanExporter.getIfAvailable() != null,
                metricsService.isAvailable(),
                properties.getUnmasking().isEnabled(),
                insightsService.getIfAvailable() != null,
                lifecycleController.getIfAvailable() != null,
                healthController.getIfAvailable() != null,
                SqlStudioAutoConfiguration.registered(beanFactory),
                tracingProperties.getSlowSpanThreshold().toMillis(),
                tracingProperties.getVerySlowSpanThreshold().toMillis(),
                tracingProperties.getSlowQueryThreshold().toMillis(),
                MaskingEngine.MASK_LITERAL);
        return new PeekabootController(actuatorInsightsService, metricsService, features);
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceController peekabootTraceController(TraceInsightsService traceInsightsService) {
        return new TraceController(traceInsightsService);
    }

    /** The trace store is absent while {@code peekaboot.tracing.enabled} is false; the search then finds nothing. */
    @Bean
    @ConditionalOnMissingBean
    public LogSearchService peekabootLogSearchService(
            ObjectProvider<TraceStore> traceStore, MaskingEngine maskingEngine, StackTraceRules stackTraceRules) {
        return new LogSearchService(traceStore.getIfAvailable(), maskingEngine, stackTraceRules);
    }

    @Bean
    @ConditionalOnMissingBean
    public LogController peekabootLogController(LogSearchService logSearchService) {
        return new LogController(logSearchService);
    }

    /** The digest and the store are absent while {@code peekaboot.tracing.enabled} is false; the digest then lists nothing. */
    @Bean
    @ConditionalOnMissingBean
    public ErrorDigestService peekabootErrorDigestService(
            ObjectProvider<ErrorDigest> errorDigest, ObjectProvider<TraceStore> traceStore) {
        return new ErrorDigestService(errorDigest.getIfAvailable(), traceStore.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    public ErrorDigestController peekabootErrorDigestController(ErrorDigestService errorDigestService) {
        return new ErrorDigestController(errorDigestService);
    }

    @Bean
    @ConditionalOnMissingBean
    public PeekabootApiController peekabootApiController(PeekabootPaths peekabootPaths) {
        return new PeekabootApiController(ApiDocument.bundled(), peekabootPaths);
    }

    @Bean
    @ConditionalOnMissingBean
    public ApiProblemHandler peekabootApiProblemHandler() {
        return new ApiProblemHandler();
    }

    @Bean
    @ConditionalOnMissingBean
    public QueryParameterBinding peekabootQueryParameterBinding() {
        return new QueryParameterBinding();
    }

    /** Only with Hibernate on the classpath; without it every query's {@code formatted} SQL is null. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.hibernate.engine.jdbc.internal.FormatStyle")
    static class HibernateSqlFormatterConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public SqlFormatter peekabootHibernateSqlFormatter() {
            return new HibernateSqlFormatter();
        }
    }
}

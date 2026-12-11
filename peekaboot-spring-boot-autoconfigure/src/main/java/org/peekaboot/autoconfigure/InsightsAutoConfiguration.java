package org.peekaboot.autoconfigure;

import io.micrometer.core.instrument.MeterRegistry;
import org.peekaboot.backend.config.PeekabootJson;
import org.peekaboot.backend.config.PeekabootProperties;
import org.peekaboot.backend.insights.InsightsDataReader;
import org.peekaboot.backend.insights.InsightsService;
import org.peekaboot.backend.insights.config.InsightsProperties;
import org.peekaboot.backend.insights.web.InsightsController;
import org.peekaboot.backend.insights.web.InsightsSsePublisher;
import org.peekaboot.backend.storage.StorageDirectory;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ResourceLoader;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Auto-configuration for the Peekaboot insights dashboard: the metrics
 * collector/service, its SSE fan-out and the REST/streaming controller.
 * Requires a {@link MeterRegistry} bean, since insights has nothing to sample
 * without one - and that bean comes from Boot's metrics auto-configuration, which
 * sorts after every {@code org.peekaboot} class unless an edge says otherwise.
 * Requires Spring MVC as well, since the stream is an {@link SseEmitter}.
 */
@AutoConfiguration(
        after = {PeekabootAutoConfiguration.class, PeekabootStorageAutoConfiguration.class},
        afterName = "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration")
@ConditionalOnPeekabootServlet
@ConditionalOnClass(SseEmitter.class)
@ConditionalOnBooleanProperty(name = PeekabootPropertyKeys.INSIGHTS_ENABLED, matchIfMissing = true)
@ConditionalOnBean(MeterRegistry.class)
@EnableConfigurationProperties({InsightsProperties.class, PeekabootProperties.class, PeekabootTracingProperties.class})
public class InsightsAutoConfiguration {

    /**
     * Peekaboot's own mapper, like the REST responses: the SSE payloads are read by the
     * same dashboard. A user-supplied replacement takes over the whole lifecycle role -
     * it is the listener the service publishes through AND the SmartLifecycle whose
     * stop() completes the open emitters on context shutdown.
     */
    @Bean
    @ConditionalOnMissingBean
    public InsightsSsePublisher peekabootInsightsSsePublisher() {
        return new InsightsSsePublisher(PeekabootJson.MAPPER);
    }

    @Bean
    @ConditionalOnMissingBean
    public InsightsService peekabootInsightsService(
            MeterRegistry meterRegistry,
            InsightsProperties properties,
            ResourceLoader resourceLoader,
            InsightsSsePublisher insightsSsePublisher,
            ObjectProvider<StorageDirectory> storageDirectory,
            PeekabootProperties peekabootProperties) {
        return new InsightsService(
                meterRegistry,
                properties,
                resourceLoader,
                insightsSsePublisher,
                storageDirectory.getIfAvailable(),
                peekabootProperties.getStorage().getInsights());
    }

    /** {@code SLOW_HTTP} judges the HTTP latency by the slow-trace threshold, so both name one slow request. */
    @Bean
    @ConditionalOnMissingBean
    public InsightsDataReader peekabootInsightsDataReader(
            InsightsService insightsService,
            InsightsProperties properties,
            PeekabootTracingProperties tracingProperties) {
        return new InsightsDataReader(
                insightsService,
                properties,
                tracingProperties.getSlowTraceThreshold().toMillis());
    }

    @Bean
    @ConditionalOnMissingBean
    public InsightsController peekabootInsightsController(
            InsightsService insightsService,
            InsightsSsePublisher insightsSsePublisher,
            InsightsDataReader peekabootInsightsDataReader) {
        return new InsightsController(insightsService, insightsSsePublisher, peekabootInsightsDataReader);
    }
}

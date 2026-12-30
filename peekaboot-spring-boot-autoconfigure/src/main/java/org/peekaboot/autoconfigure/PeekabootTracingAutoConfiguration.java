package org.peekaboot.autoconfigure;

import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.config.PeekabootProperties;
import org.peekaboot.backend.mapper.trace.CallTargets;
import org.peekaboot.backend.mapper.trace.SqlFormatter;
import org.peekaboot.backend.mapper.trace.TraceResources;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.stacktrace.StackTraceRules;
import org.peekaboot.backend.storage.StorageDirectory;
import org.peekaboot.backend.systems.SystemCatalogues;
import org.peekaboot.backend.tracing.RecordedTraces;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.digest.ErrorDigest;
import org.peekaboot.backend.tracing.digest.ErrorDigestFile;
import org.peekaboot.backend.tracing.digest.ErrorDigestRecorder;
import org.peekaboot.backend.tracing.journal.TraceJournal;
import org.peekaboot.backend.tracing.store.CaptureEventPublisher;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;
import org.peekaboot.backend.tracing.store.RestorableTraceStore;
import org.peekaboot.backend.tracing.store.TraceStore;
import org.peekaboot.backend.tracing.store.TraceStoreEventListener;
import org.peekaboot.backend.tracing.store.TrafficFeed;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Servlet-only because everything that reads the store - the trace service, controller and filters - is.
 * After storage, whose directory the trace journal writes into. Imports the masking engine and the stack
 * trace rules, which the error digest maps a failed trace's summary with.
 */
@AutoConfiguration(after = PeekabootStorageAutoConfiguration.class)
@ConditionalOnPeekabootTracing
@EnableConfigurationProperties(PeekabootTracingProperties.class)
@Import({MaskingConfiguration.class, StackTraceRulesConfiguration.class})
public class PeekabootTracingAutoConfiguration {

    /** Typed as its class, which the trace journal's parameter is matched against before the bean exists. */
    @Bean
    @ConditionalOnMissingBean(TraceStore.class)
    public InMemoryTraceStore peekabootTraceStore(PeekabootTracingProperties properties) {
        return new InMemoryTraceStore(properties);
    }

    @Bean
    @ConditionalOnMissingBean
    public ErrorDigest peekabootErrorDigest() {
        return new ErrorDigest();
    }

    /** No SQL formatting: the digest reads a summary's cause and route, which none touches. */
    @Bean
    @ConditionalOnMissingBean
    public ErrorDigestRecorder peekabootErrorDigestRecorder(
            TraceStore traceStore,
            ErrorDigest errorDigest,
            MaskingEngine maskingEngine,
            PeekabootTracingProperties properties,
            StackTraceRules stackTraceRules) {
        return new ErrorDigestRecorder(
                traceStore,
                errorDigest,
                new TraceResources(
                        maskingEngine,
                        SqlFormatter.NONE,
                        properties,
                        stackTraceRules,
                        CallTargets.NONE,
                        SystemCatalogues.NONE));
    }

    /**
     * Hands every input to the trace journal where one runs, else to the store and then the error digest, and
     * every finished span to the live traffic counters.
     */
    @Bean
    @ConditionalOnMissingBean
    public TraceStoreEventListener peekabootTraceStoreEventListener(
            ErrorDigestRecorder errorDigestRecorder,
            ObjectProvider<TraceJournal> traceJournal,
            TraceStore traceStore,
            ApplicationContext applicationContext,
            ObjectProvider<TrafficFeed> trafficFeed) {
        TraceJournal journal = traceJournal.getIfAvailable();
        return new TraceStoreEventListener(
                journal != null ? journal : errorDigestRecorder.liveInputs(),
                traceStore,
                applicationContext,
                trafficFeed.getIfAvailable(() -> TrafficFeed.NONE));
    }

    /** What capture publishes through, so that no listener of the application hears a span, a line or a request. */
    @Bean
    @ConditionalOnMissingBean
    public CaptureEventPublisher peekabootCaptureEventPublisher(TraceStoreEventListener listener) {
        return new CaptureEventPublisher(listener);
    }

    /**
     * Beside Peekaboot's own store only. A nested class registers before this class's bean methods, so
     * the condition ignores the store's definition rather than waiting for it.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingBean(value = TraceStore.class, ignored = InMemoryTraceStore.class)
    static class RecordedTracesConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public RecordedTraces peekabootRecordedTraces(
                InMemoryTraceStore traceStore, ErrorDigest errorDigest, PeekabootProperties properties) {
            return new RecordedTraces(
                    traceStore, errorDigest, properties.getStorage().isEnabled());
        }
    }

    /** Storage on, and traces not switched off on their own; nested, since each element keeps one boolean-property condition. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBooleanProperty(PeekabootPropertyKeys.STORAGE_ENABLED)
    @ConditionalOnBean(StorageDirectory.class)
    static class TraceJournalConfiguration {

        /** Null where another running instance writes the directory: no journal runs, and no trace or digest file is written. */
        @Bean(destroyMethod = "close")
        @ConditionalOnMissingBean
        @ConditionalOnBooleanProperty(name = PeekabootPropertyKeys.STORAGE_TRACES_ENABLED, matchIfMissing = true)
        public @Nullable TraceJournal peekabootTraceJournal(
                RestorableTraceStore traceStore,
                ErrorDigestRecorder errorDigestRecorder,
                ErrorDigest errorDigest,
                StorageDirectory storageDirectory,
                PeekabootProperties properties,
                PeekabootTracingProperties tracingProperties) {
            if (storageDirectory.file(ErrorDigestFile.FILE_NAME).isEmpty()) {
                return null;
            }
            return TraceJournal.start(
                    traceStore,
                    errorDigestRecorder.liveInputs(),
                    new ErrorDigestFile(storageDirectory.root(), errorDigest),
                    storageDirectory.root(),
                    properties.getStorage().getTraces(),
                    tracingProperties);
        }
    }
}

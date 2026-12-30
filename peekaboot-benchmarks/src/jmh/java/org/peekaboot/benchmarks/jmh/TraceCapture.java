package org.peekaboot.benchmarks.jmh;

import ch.qos.logback.classic.LoggerContext;
import io.micrometer.tracing.Tracer;
import java.time.Clock;
import java.util.List;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.config.PeekabootProperties;
import org.peekaboot.backend.mapper.trace.CallTargets;
import org.peekaboot.backend.mapper.trace.SqlFormatter;
import org.peekaboot.backend.mapper.trace.TraceResources;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.stacktrace.StackTraceRules;
import org.peekaboot.backend.systems.DeclaredSystems;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemCatalogues;
import org.peekaboot.backend.systems.traffic.LiveTraffic;
import org.peekaboot.backend.tracing.bridge.otel.OtelSpanExporter;
import org.peekaboot.backend.tracing.capture.FailedRequestThrowables;
import org.peekaboot.backend.tracing.capture.MdcKeys;
import org.peekaboot.backend.tracing.capture.PeekabootLogbackAppender;
import org.peekaboot.backend.tracing.capture.RequestCaptureFilter;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.digest.ErrorDigest;
import org.peekaboot.backend.tracing.digest.ErrorDigestRecorder;
import org.peekaboot.backend.tracing.store.CaptureEventPublisher;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;
import org.peekaboot.backend.tracing.store.TraceStoreEventListener;
import org.springframework.context.support.GenericApplicationContext;

/**
 * Peekaboot's capture side at default properties, wired as the auto-configurations wire it in a deployment, where
 * storage is off and no trace journal runs. It holds the store, the publisher every hook writes through, and the
 * hooks.
 */
final class TraceCapture {

    private final MaskingEngine maskingEngine = new MaskingEngine();
    private final PeekabootProperties properties = new PeekabootProperties();
    private final FailedRequestThrowables failures = new FailedRequestThrowables();
    private final InMemoryTraceStore store;
    private final ErrorDigest errorDigest = new ErrorDigest();
    private final CaptureEventPublisher publisher;

    /**
     * As {@code PeekabootTracingAutoConfiguration} builds the store and the publisher, after the app is ready, with
     * the live traffic counters an app without declared systems has.
     */
    TraceCapture() {
        PeekabootTracingProperties tracing = new PeekabootTracingProperties();
        PeekabootProperties.StackTrace stackTrace = properties.getStackTrace();
        store = new InMemoryTraceStore(tracing);
        ErrorDigestRecorder errorDigestRecorder = new ErrorDigestRecorder(
                store,
                errorDigest,
                new TraceResources(
                        maskingEngine,
                        SqlFormatter.NONE,
                        tracing,
                        StackTraceRules.resolve(stackTrace.isFold(), stackTrace.getExclude(), null, List.of()),
                        CallTargets.NONE,
                        SystemCatalogues.NONE));
        LiveTraffic liveTraffic = new LiveTraffic(
                Clock.systemUTC(),
                new SpanSystems(maskingEngine),
                new DeclaredSystems(List::of, () -> null, List::of, List::of, () -> 0));
        liveTraffic.markReady();
        publisher = new CaptureEventPublisher(new TraceStoreEventListener(
                errorDigestRecorder.liveInputs(), store, new GenericApplicationContext(), liveTraffic));
    }

    InMemoryTraceStore store() {
        return store;
    }

    ErrorDigest errorDigest() {
        return errorDigest;
    }

    /** As {@code TraceCaptureAutoConfiguration} builds it. */
    RequestCaptureFilter requestCaptureFilter(Tracer tracer) {
        return new RequestCaptureFilter(
                tracer,
                publisher,
                maskingEngine,
                PeekabootPaths.defaults(),
                properties.getMasking().getRequestHeaders(),
                failures);
    }

    /** As {@code LogbackAppenderRegistrar} builds and starts it, at Boot's default MDC keys. */
    PeekabootLogbackAppender logbackAppender(LoggerContext loggerContext) {
        PeekabootLogbackAppender appender = new PeekabootLogbackAppender(publisher, MdcKeys.DEFAULTS, failures);
        appender.setContext(loggerContext);
        appender.start();
        return appender;
    }

    /** As {@code OtelTracingAutoConfiguration} builds it. */
    OtelSpanExporter otelSpanExporter() {
        return new OtelSpanExporter(publisher, PeekabootPaths.defaults());
    }
}

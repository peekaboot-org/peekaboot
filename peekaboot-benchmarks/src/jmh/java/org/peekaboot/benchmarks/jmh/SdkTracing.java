package org.peekaboot.benchmarks.jmh;

import io.micrometer.tracing.otel.bridge.OtelBaggageManager;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.util.List;

/** The OpenTelemetry SDK a Boot application traces with, at its default sampler, which samples every span. */
final class SdkTracing {

    private SdkTracing() {}

    static Tracer tracer() {
        // Since OTel 1.67 a provider without a processor hands out no-op spans; Boot always registers one.
        return SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(SpanExporter.composite()))
                .build()
                .get("peekaboot-benchmarks");
    }

    /** The bridge Boot's {@code OpenTelemetryTracingAutoConfiguration} builds over the SDK, which Peekaboot injects. */
    static io.micrometer.tracing.Tracer micrometerTracer(Tracer sdkTracer) {
        OtelCurrentTraceContext currentTraceContext = new OtelCurrentTraceContext();
        return new OtelTracer(
                sdkTracer,
                currentTraceContext,
                event -> {},
                new OtelBaggageManager(currentTraceContext, List.of(), List.of()));
    }

    /** Every span the SDK tracer starts is a {@link ReadableSpan}; ending it fixes what a processor would export. */
    static SpanData ended(Span span) {
        span.end();
        return ((ReadableSpan) span).toSpanData();
    }
}

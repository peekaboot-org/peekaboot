package org.peekaboot.benchmarks.jmh;

import ch.qos.logback.classic.spi.LoggingEvent;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.ArrayList;
import java.util.List;

/** What a failed request leaves: its spans, innermost first, and the line logged under the innermost. */
record FailedRequest(LoggingEvent line, List<SpanData> spans) {

    static FailedRequest of(Tracer tracer, OwnerLogEvents events) {
        Span server = tracer.spanBuilder("http get /owners/{ownerId}")
                .setNoParent()
                .setSpanKind(SpanKind.SERVER)
                .setAttribute("exception", "IllegalStateException")
                .setAttribute("method", "GET")
                .setAttribute("outcome", "SERVER_ERROR")
                .setAttribute("status", "500")
                .setAttribute("uri", "/owners/{ownerId}")
                .setAttribute("http.url", "/owners/42")
                .startSpan();
        Span handler = tracer.spanBuilder("spring.handler")
                .setParent(Context.root().with(server))
                .startSpan();
        Span service = tracer.spanBuilder("owner.find")
                .setParent(Context.root().with(handler))
                .startSpan();
        LoggingEvent line = events.ownerNotFoundIn(service);
        List<SpanData> spans = new ArrayList<>();
        for (Span span : List.of(service, handler, server)) {
            span.recordException(events.ownerFailure());
            span.setStatus(StatusCode.ERROR);
            spans.add(SdkTracing.ended(span));
        }
        return new FailedRequest(line, spans);
    }
}

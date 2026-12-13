package org.peekaboot.testingapp.showcase;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** The trace of the request being handled, for links that must name it. */
@Component
public class CurrentTrace {

    private final Tracer tracer;

    public CurrentTrace(Tracer tracer) {

        this.tracer = tracer;
    }

    public Optional<String> id() {

        return Optional.ofNullable(tracer.currentSpan()).map(Span::context).map(TraceContext::traceId);
    }
}

package org.peekaboot.benchmarks.jmh;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.tracing.capture.MdcKeys;
import org.slf4j.MDC;

/**
 * Lines PetClinic's owner controller logs, each while a span of its own is current, so the tracing bridge has put
 * the span's ids in the MDC. Each comes prepared as the console appender, which runs before Peekaboot's, leaves it:
 * message formatted, MDC copied.
 */
final class OwnerLogEvents {

    private static final int FRAMES = 60;

    /** The classes a Spring MVC request passes on its way to a controller, cycled through for the frames. */
    private static final String[] FRAME_CLASSES = {
        "org.springframework.samples.petclinic.owner.OwnerController",
        "org.springframework.web.method.support.InvocableHandlerMethod",
        "org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter",
        "org.springframework.web.servlet.DispatcherServlet",
        "jakarta.servlet.http.HttpServlet",
        "org.apache.catalina.core.ApplicationFilterChain",
        "org.springframework.web.filter.OncePerRequestFilter",
        "org.apache.catalina.core.StandardWrapperValve",
        "org.apache.coyote.http11.Http11Processor",
        "org.apache.tomcat.util.net.NioEndpoint"
    };

    private final Logger logger;
    private final Tracer tracer = SdkTracing.tracer();
    private final IllegalStateException failure = failure();

    OwnerLogEvents(LoggerContext loggerContext) {
        logger = loggerContext.getLogger("org.springframework.samples.petclinic.owner.OwnerController");
    }

    LoggingEvent ownersFound() {
        return underNewSpan(Level.INFO, "Found {} owners for last name {}", null, new Object[] {3, "Davis"});
    }

    /** With a {@value #FRAMES}-frame exception. */
    LoggingEvent ownerNotFound() {
        return underNewSpan(Level.ERROR, "Could not show owner {}", failure, new Object[] {42});
    }

    /** The exception every span of a failed request records, as Spring hands the same one to each. */
    IllegalStateException ownerFailure() {
        return failure;
    }

    /** As {@link #ownerNotFound()}, logged under the ids of a span the caller owns. */
    LoggingEvent ownerNotFoundIn(Span span) {
        return logged(span, Level.ERROR, "Could not show owner {}", failure, new Object[] {42});
    }

    private LoggingEvent underNewSpan(Level level, String message, @Nullable Throwable throwable, Object[] arguments) {
        Span span = tracer.spanBuilder("http get /owners/{ownerId}").startSpan();
        try {
            return logged(span, level, message, throwable, arguments);
        } finally {
            span.end();
        }
    }

    private LoggingEvent logged(
            Span span, Level level, String message, @Nullable Throwable throwable, Object[] arguments) {
        MDC.put(MdcKeys.DEFAULTS.traceId(), span.getSpanContext().getTraceId());
        MDC.put(MdcKeys.DEFAULTS.spanId(), span.getSpanContext().getSpanId());
        try {
            LoggingEvent event = new LoggingEvent(Logger.class.getName(), logger, level, message, throwable, arguments);
            event.prepareForDeferredProcessing();
            return event;
        } finally {
            MDC.remove(MdcKeys.DEFAULTS.traceId());
            MDC.remove(MdcKeys.DEFAULTS.spanId());
        }
    }

    private static IllegalStateException failure() {
        IllegalStateException failure = new IllegalStateException("Owner 42 not found");
        StackTraceElement[] frames = new StackTraceElement[FRAMES];
        for (int i = 0; i < FRAMES; i++) {
            String className = FRAME_CLASSES[i % FRAME_CLASSES.length];
            String fileName = className.substring(className.lastIndexOf('.') + 1) + ".java";
            frames[i] = new StackTraceElement(className, "invoke", fileName, i + 1);
        }
        failure.setStackTrace(frames);
        return failure;
    }
}

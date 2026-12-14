package org.peekaboot.backend.tracing.capture;

import io.micrometer.tracing.TraceContext;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.io.PrintWriter;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.tracing.tags.StaticResourceMarker;

/**
 * Names the request's trace in a Server-Timing entry, added when the body is first opened or the
 * response otherwise commits: by then the status says whether a static resource keeps its trace,
 * and a response whose trace is dropped must not name one the toolbar would wait on. It joins any
 * entry the application added rather than replacing it.
 */
final class TraceNamingResponse extends HttpServletResponseWrapper {

    static final String HEADER = "Server-Timing";

    private final HttpServletRequest request;
    private final @Nullable String serverTiming;
    private boolean decided;

    /** @param trace the request's server span */
    TraceNamingResponse(HttpServletRequest request, HttpServletResponse response, TraceContext trace) {
        super(response);
        this.request = request;
        this.serverTiming = serverTiming(trace);
    }

    /** Null where the span has no id to name. */
    private static @Nullable String serverTiming(TraceContext trace) {
        String traceId = trace.traceId();
        String spanId = trace.spanId();
        if (traceId == null || spanId == null) {
            return null;
        }
        String traceFlags = Boolean.TRUE.equals(trace.sampled()) ? "01" : "00";
        return "trace;desc=\"00-" + traceId + "-" + spanId + "-" + traceFlags + "\"";
    }

    /**
     * Only the first call decides; the filter makes one for a response nothing committed.
     * Synchronized: an async handler's thread can open the body while the filter's own call runs.
     */
    synchronized void nameTrace(int status, boolean failed) {
        if (decided) {
            return;
        }
        decided = true;
        if (serverTiming != null && !leavesNoTrace(status, failed)) {
            addHeader(HEADER, serverTiming);
        }
    }

    /** The rule the header follows, for the capture to follow too. */
    boolean leavesNoTrace(int status, boolean failed) {
        return StaticResourceMarker.leavesNoTrace(request, status, failed);
    }

    @Override
    public ServletOutputStream getOutputStream() throws IOException {
        nameTrace(getStatus(), false);
        return super.getOutputStream();
    }

    @Override
    public PrintWriter getWriter() throws IOException {
        nameTrace(getStatus(), false);
        return super.getWriter();
    }

    @Override
    public void flushBuffer() throws IOException {
        nameTrace(getStatus(), false);
        super.flushBuffer();
    }

    @Override
    public void sendError(int sc, String msg) throws IOException {
        nameTrace(sc, false);
        super.sendError(sc, msg);
    }

    @Override
    public void sendError(int sc) throws IOException {
        nameTrace(sc, false);
        super.sendError(sc);
    }

    // the wrapper sends each overload straight to the response, so each is caught here
    @Override
    public void sendRedirect(String location) throws IOException {
        nameTrace(SC_FOUND, false);
        super.sendRedirect(location);
    }

    @Override
    public void sendRedirect(String location, int sc) throws IOException {
        nameTrace(sc, false);
        super.sendRedirect(location, sc);
    }

    @Override
    public void sendRedirect(String location, boolean clearBuffer) throws IOException {
        nameTrace(SC_FOUND, false);
        super.sendRedirect(location, clearBuffer);
    }

    @Override
    public void sendRedirect(String location, int sc, boolean clearBuffer) throws IOException {
        nameTrace(sc, false);
        super.sendRedirect(location, sc, clearBuffer);
    }
}

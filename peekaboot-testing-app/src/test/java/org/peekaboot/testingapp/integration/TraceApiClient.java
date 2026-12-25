package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;
import org.awaitility.core.ConditionTimeoutException;
import org.peekaboot.backend.domain.trace.RootActionType;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import tools.jackson.databind.JsonNode;

/**
 * Drives the testing app and reads back what Peekaboot captured, through the same public
 * API the dashboard uses.
 *
 * <p>Spans reach the {@code TraceStore} asynchronously via the OTel BatchSpanProcessor
 * (50ms in the test profile), so every read is a poll with a deadline rather than a
 * single fetch, and a caller names the fact it is about to assert on as the condition.
 */
class TraceApiClient {

    /**
     * The request's own root span has reached the store. Only a SERVER-kind root classifies
     * HTTP_REQUEST, the root is the last span of a request to end, and the exporter hands
     * spans over in the order they ended, so every span that ended before it is there too.
     * Logs need no wait of their own: they are captured synchronously during the request.
     */
    static final Predicate<JsonNode> ROOT_SPAN_EXPORTED = trace -> RootActionType.HTTP_REQUEST
            .name()
            .equals(trace.path("summary").path("rootActionType").asString(""));

    /** The trace's root has arrived: {@code complete} is the API's own word for it, so nothing is inferred from the tree. */
    static final Predicate<JsonNode> COMPLETE =
            trace -> trace.path("summary").path("complete").asBoolean(false);

    /** The trace carries the ERROR line the container writes for a request that ended in an exception. */
    static final Predicate<JsonNode> CONTAINER_ERROR_LOGGED = trace -> trace.path("data")
            .path("logs")
            .valueStream()
            .anyMatch(log -> "ERROR".equals(log.path("level").asString(""))
                    && log.path("message").asString("").startsWith("Servlet.service()"));

    private final PeekabootApi api;

    TraceApiClient(int port) {
        this.api = new PeekabootApi(port);
    }

    /** The plain API client underneath, for a request whose answer is not a trace. */
    PeekabootApi api() {
        return api;
    }

    /**
     * Requests {@code path} and returns the trace id its response named in Server-Timing,
     * for any content type and any status: /boom answers 500 by design and is captured all
     * the same.
     */
    String get(String path) {
        return traceIdOf(api.headersOf(path));
    }

    /** Requests {@code path} and waits for its trace to complete, for a test that reads the request or the spans. */
    String getAndAwaitComplete(String path) {
        String traceId = get(path);
        awaitTrace(traceId, COMPLETE);
        return traceId;
    }

    /**
     * Requests {@code path} the way a caller that sends a traceparent does, under a fresh trace id
     * of the caller's, and returns that id: the one the request's spans are stored under.
     */
    String getContinuingACallersTrace(String path) {
        return getContinuingACallersTrace(path, new HttpHeaders()).callerTraceId();
    }

    /** Like {@link #getContinuingACallersTrace(String)} with {@code headers} added, for a test that reads the status too. */
    CallerTraceAnswer getContinuingACallersTrace(String path, HttpHeaders headers) {
        String callerTraceId = randomHex(16);
        ResponseEntity<Void> answer = api.restClient()
                .get()
                .uri(path)
                .headers(sent -> sent.addAll(headers))
                .header("traceparent", "00-" + callerTraceId + "-" + randomHex(8) + "-01")
                .retrieve()
                .toBodilessEntity();
        return new CallerTraceAnswer(callerTraceId, answer.getStatusCode());
    }

    /** What a request that continued a caller's trace answered, and that caller's trace id. */
    record CallerTraceAnswer(String callerTraceId, HttpStatusCode status) {}

    /**
     * Fails unless a request to {@code path} leaves no trace. It continues a caller's trace, so the id
     * its spans would be stored under is known up front, and its skipped server span takes them along.
     */
    void assertLeavesNoTrace(String path) {
        assertLeftNoTrace(path, getContinuingACallersTrace(path));
    }

    /** Fails unless the request to {@code path} that continued caller trace {@code callerTraceId} left no trace. */
    void assertLeftNoTrace(String path, String callerTraceId) {
        // the request's spans ended before the marker began, so they are stored once the marker's root is
        awaitTrace(get("/persons"), ROOT_SPAN_EXPORTED);
        // awaited: the caller has its answer before the server span ends, so that span may follow the marker's root
        await().atMost(PeekabootApi.ASYNC_TIMEOUT)
                .untilAsserted(() -> assertThat(api.statusOf("/peekaboot/api/traces/" + callerTraceId)
                                .value())
                        .as("the trace of %s, continuing caller trace %s", path, callerTraceId)
                        .isEqualTo(404));
    }

    /** The trace carries an ERROR log whose message is exactly {@code message}. */
    static Predicate<JsonNode> errorLogged(String message) {
        return trace -> trace.path("data")
                .path("logs")
                .valueStream()
                .anyMatch(log -> "ERROR".equals(log.path("level").asString(""))
                        && message.equals(log.path("message").asString("")));
    }

    /** The trace id a captured response names in Server-Timing, for a request made some other way. */
    static String traceIdOf(HttpHeaders headers) {
        return ServerTiming.traceId(headers.getFirst("Server-Timing"));
    }

    /**
     * Polls the trace's own endpoint until {@code ready} holds and returns the trace
     * as served at that moment. A 404 counts as "not yet": the endpoint knows a trace only once
     * its first span, log or request is stored. The predicate is the assertion's precondition
     * ({@link #ROOT_SPAN_EXPORTED} for most), so a test asserts on what it waited for rather
     * than on whatever had arrived.
     */
    JsonNode awaitTrace(String traceId, Predicate<JsonNode> ready) {
        String uri = "/peekaboot/api/traces/" + traceId;
        AtomicReference<JsonNode> lastSeen = new AtomicReference<>();
        try {
            return await().atMost(PeekabootApi.ASYNC_TIMEOUT)
                    .pollInterval(PeekabootApi.POLL_INTERVAL)
                    .until(
                            () -> {
                                JsonNode trace = fetchOrNull(uri);
                                lastSeen.set(trace);
                                return trace;
                            },
                            trace -> trace != null && ready.test(trace));
        } catch (ConditionTimeoutException e) {
            throw new AssertionError(
                    "trace " + traceId + " never became ready within " + PeekabootApi.ASYNC_TIMEOUT
                            + "; last response: " + lastSeen.get(),
                    e);
        }
    }

    /**
     * Waits for the caller's own trace to be listed in {@code bucket}. The bucket is the
     * assertion: a trace the backend classified elsewhere never arrives here. Pinned by id
     * rather than by a name fragment, since every other class fills the same listing.
     */
    JsonNode awaitTraceInBucket(String bucket, String traceId) {
        return awaitListedTrace(
                "bucket=" + bucket,
                trace -> traceId.equals(traceId(trace)),
                TraceApiClient::rootOperation,
                "trace " + traceId + " in the " + bucket + " bucket");
    }

    /**
     * Waits for a trace of {@code rootOperation} that was not listed when this call started.
     * The fallback for work that answers no request and runs through no scheduled-task
     * observation, so nothing hands the caller an id: a direct method call.
     */
    JsonNode awaitTraceAppearing(String rootOperation, Runnable trigger) {
        Predicate<JsonNode> named = trace -> rootOperation.equals(rootOperation(trace));
        Set<String> listedBefore = new HashSet<>();
        for (JsonNode trace :
                api.getJson("/peekaboot/api/traces?view=full&bucket=all").path("traces")) {
            if (named.test(trace)) {
                listedBefore.add(traceId(trace));
            }
        }
        trigger.run();
        return awaitListedTrace(
                "bucket=all",
                trace -> named.test(trace) && !listedBefore.contains(traceId(trace)),
                TraceApiClient::rootOperation,
                "a new '" + rootOperation + "' trace");
    }

    /**
     * The first listed {@code type} trace that {@code match} accepts. The predicate is not
     * optional decoration: the listing is shared with every other test exercising the same
     * application, so the type alone names a trace some other actor produced just as readily
     * as the one the caller is asserting about. {@code label} names each listed trace in the
     * failure, so a match that never comes shows what the listing held instead.
     */
    JsonNode awaitTraceOfType(RootActionType type, Predicate<JsonNode> match, Function<JsonNode, String> label) {
        return awaitListedTrace("rootActionType=" + type.name(), match, label, "a " + type + " trace");
    }

    /**
     * The traces the listing endpoint returns for {@code query} ({@code rootActionType=*},
     * {@code bucket=errors}), every one of them; an empty query is the dashboard's default listing.
     * A full page holds at most a hundred rows, so the rest is read by following {@code next}.
     */
    List<JsonNode> listedTraces(String query) {
        String uri = "/peekaboot/api/traces?view=full" + (query.isEmpty() ? "" : "&" + query);
        List<JsonNode> listed = new ArrayList<>();
        JsonNode page = api.getJson(uri);
        page.path("traces").forEach(listed::add);
        while (page.path("next").isString()) {
            page = api.getJson(uri + "&cursor={cursor}", page.path("next").asString());
            page.path("traces").forEach(listed::add);
        }
        return listed;
    }

    List<String> listedTraceIds(String query) {
        return listedTraces(query).stream().map(TraceApiClient::traceId).toList();
    }

    /**
     * Polls the listing endpoint with {@code query} until a listed trace satisfies
     * {@code match}. A trace lists once its request or a log is stored, before any span, with
     * {@code complete} false. Spans that arrived without their root hold back only the trace's own
     * row; its async tasks' rows list sooner. A caller that asserts on spans waits for them with
     * {@link #awaitTrace} first.
     */
    private JsonNode awaitListedTrace(
            String query, Predicate<JsonNode> match, Function<JsonNode, String> label, String description) {
        String uri = "/peekaboot/api/traces?view=full&" + query;
        // written on Awaitility's poll thread, read on the test thread once the wait gave up
        AtomicReference<List<String>> lastListing = new AtomicReference<>(List.of());
        try {
            return await().atMost(PeekabootApi.ASYNC_TIMEOUT)
                    .pollInterval(PeekabootApi.POLL_INTERVAL)
                    .until(
                            () -> {
                                List<String> listed = new ArrayList<>();
                                for (JsonNode trace : api.getJson(uri).path("traces")) {
                                    listed.add(label.apply(trace));
                                    if (match.test(trace)) {
                                        return trace;
                                    }
                                }
                                lastListing.set(listed);
                                return null;
                            },
                            trace -> trace != null);
        } catch (ConditionTimeoutException e) {
            throw new AssertionError(
                    description + " was not listed within " + PeekabootApi.ASYNC_TIMEOUT + "; the listing held: "
                            + lastListing.get(),
                    e);
        }
    }

    static String rootOperation(JsonNode trace) {
        return trace.path("summary").path("rootOperation").asString("");
    }

    static String traceId(JsonNode trace) {
        return trace.path("summary").path("traceId").asString("");
    }

    /** The captured request's headers as served, names in lower case since HTTP compares them that way. */
    static Map<String, String> requestHeadersOf(JsonNode trace) {
        Map<String, String> headers = new HashMap<>();
        trace.path("data")
                .path("httpExchange")
                .path("request")
                .path("headers")
                .properties()
                .forEach(header -> headers.put(
                        header.getKey().toLowerCase(Locale.ROOT),
                        header.getValue().asString()));
        return headers;
    }

    /** The row of {@code listing} for {@code traceId}; fails naming the listing when there is none. */
    static JsonNode rowOf(JsonNode listing, String traceId) {
        return listing.path("traces")
                .valueStream()
                .filter(row -> traceId.equals(traceId(row)))
                .findFirst()
                .orElseThrow(() -> new AssertionError("trace " + traceId + " is not listed in " + listing));
    }

    /** The row of the routes listing for {@code method} {@code route}; fails naming the listing when there is none. */
    static JsonNode routeRowOf(JsonNode routes, String method, String route) {
        return routes.path("routes")
                .valueStream()
                .filter(row -> method.equals(row.path("method").asString(""))
                        && route.equals(row.path("route").asString("")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no row for " + method + " " + route + " in " + routes));
    }

    private static String randomHex(int bytes) {
        byte[] random = new byte[bytes];
        ThreadLocalRandom.current().nextBytes(random);
        return HexFormat.of().formatHex(random);
    }

    private JsonNode fetchOrNull(String uri) {
        try {
            return api.getJson(uri);
        } catch (HttpClientErrorException.NotFound notYetAvailable) {
            // single-trace endpoint returns 404 until anything for the trace is stored
            return null;
        }
    }
}

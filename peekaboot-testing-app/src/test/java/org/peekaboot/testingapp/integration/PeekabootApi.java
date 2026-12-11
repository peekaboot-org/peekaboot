package org.peekaboot.testingapp.integration;

import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.awaitility.core.ConditionTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Peekaboot's HTTP surface on the running app, read the way the dashboard reads it. */
final class PeekabootApi {

    /** How long a test waits for a fact that arrives asynchronously. */
    static final Duration ASYNC_TIMEOUT = Duration.ofSeconds(15);

    /** How often a test looks while it waits. */
    static final Duration POLL_INTERVAL = Duration.ofMillis(50);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final RestClient restClient;

    PeekabootApi(int port) {
        this(RestClient.builder().baseUrl("http://localhost:" + port).build());
    }

    private PeekabootApi(RestClient restClient) {
        this.restClient = restClient;
    }

    /** The same app read as {@code user}, with Basic credentials on every request. */
    PeekabootApi withBasicAuth(String user, String password) {
        return new PeekabootApi(restClient
                .mutate()
                .defaultHeaders(headers -> headers.setBasicAuth(user, password))
                .build());
    }

    /** The same app read by a client that sends {@code name: value} with every request. */
    PeekabootApi withHeader(String name, String value) {
        return new PeekabootApi(restClient.mutate().defaultHeader(name, value).build());
    }

    RestClient restClient() {
        return restClient;
    }

    /** The body of a successful GET; anything but a 2xx throws, so a mistyped path fails here rather than at an assertion. */
    String get(String path) {
        return restClient.get().uri(path).accept(MediaType.ALL).retrieve().body(String.class);
    }

    /** The response headers of a GET, whatever its status: a refused or failing request answers with headers too. */
    HttpHeaders headersOf(String path) {
        return headersOf(restClient.get().uri(path));
    }

    /** Like {@link #headersOf(String)} for a location already encoded, which a path template would encode a second time. */
    HttpHeaders headersOf(URI encoded) {
        return headersOf(restClient.get().uri(encoded));
    }

    private static HttpHeaders headersOf(RestClient.RequestHeadersSpec<?> request) {
        return request.accept(MediaType.ALL)
                .exchange((exchangedRequest, response) -> HttpHeaders.copyOf(response.getHeaders()));
    }

    /** The status of a GET, whatever it is. */
    HttpStatusCode statusOf(String path) {
        return restClient
                .get()
                .uri(path)
                .accept(MediaType.ALL)
                .exchange((request, response) -> response.getStatusCode());
    }

    /**
     * A form POST the way a browser sends it, answered as served: an error status comes back
     * instead of being thrown, and a redirect is not followed, so a post-redirect-get shows its 302.
     */
    ResponseEntity<String> postForm(String path, MultiValueMap<String, String> form) {
        return answeredAsServed(postAsServed(path)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.TEXT_HTML)
                .body(form));
    }

    /** A JSON POST, answered as served the way {@link #postForm} is. */
    ResponseEntity<String> postJson(String path, Object body) {
        return answeredAsServed(
                postAsServed(path).contentType(MediaType.APPLICATION_JSON).body(body));
    }

    JsonNode getJson(String path, Object... uriVariables) {
        String body = restClient
                .get()
                .uri(path, uriVariables)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(String.class);
        return readJson(body);
    }

    /** Polls {@code path} until {@code ready} holds and returns that answer; fails naming the path and the last answer. */
    JsonNode awaitJson(String path, Predicate<JsonNode> ready) {
        AtomicReference<JsonNode> lastAnswer = new AtomicReference<>();
        try {
            return await().atMost(ASYNC_TIMEOUT)
                    .pollInterval(POLL_INTERVAL)
                    .until(
                            () -> {
                                JsonNode answer = getJson(path);
                                lastAnswer.set(answer);
                                return answer;
                            },
                            ready);
        } catch (ConditionTimeoutException e) {
            throw new AssertionError(
                    path + " never became ready within " + ASYNC_TIMEOUT + "; last answer: " + lastAnswer.get(), e);
        }
    }

    static JsonNode readJson(String json) {
        return JSON.readTree(json);
    }

    private RestClient.RequestBodySpec postAsServed(String path) {
        return restClient
                .mutate()
                // the JDK client's default redirect policy is NEVER
                .requestFactory(new JdkClientHttpRequestFactory())
                .build()
                .post()
                .uri(path);
    }

    private static ResponseEntity<String> answeredAsServed(RestClient.RequestHeadersSpec<?> request) {
        return request.retrieve()
                .onStatus(HttpStatusCode::isError, (req, response) -> {})
                .toEntity(String.class);
    }
}

package org.peekaboot.petclinic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads Peekaboot's HTTP API of the running demo, waiting for what the app stores a moment after it answers. */
final class PeekabootApi {

	private static final Pattern TRACE_ID = Pattern.compile("trace;desc=\"00-([0-9a-f]{32})-");

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final HttpClient http = HttpClient.newHttpClient();

	private final int port;

	PeekabootApi(int port) {
		this.port = port;
	}

	static Optional<String> traceIdOf(@Nullable String serverTiming) {
		if (serverTiming == null) {
			return Optional.empty();
		}
		Matcher matcher = TRACE_ID.matcher(serverTiming);
		return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
	}

	static String enc(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}

	HttpResponse<String> get(String path, String... headerNamesAndValues) {
		HttpRequest.Builder request = request(path);
		if (headerNamesAndValues.length > 0) {
			request.headers(headerNamesAndValues);
		}
		return send(request);
	}

	HttpResponse<String> postForm(String path, String urlEncodedForm) {
		return send(request(path).header("Content-Type", "application/x-www-form-urlencoded")
			.POST(HttpRequest.BodyPublishers.ofString(urlEncodedForm)));
	}

	// Spans reach the store as they finish, children first, so the root request names the trace only once it is in.
	JsonNode awaitTrace(String traceId) {
		return awaitTrace(traceId,
				trace -> "HTTP_REQUEST".equals(trace.path("summary").path("rootActionType").asString()));
	}

	JsonNode awaitTrace(String traceId, Predicate<JsonNode> ready) {
		JsonNode[] trace = new JsonNode[1];
		await().pollInterval(Duration.ofMillis(50)).atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
			HttpResponse<String> response = get("/peekaboot/api/traces/" + traceId);
			failUnlessOkOrNotFound(response, "trace " + traceId);
			assertThat(response.statusCode()).as("trace %s is not stored yet", traceId).isEqualTo(200);
			trace[0] = JSON.readTree(response.body());
			assertThat(ready.test(trace[0])).as("trace %s is not ready: %s", traceId, trace[0]).isTrue();
		});
		return trace[0];
	}

	List<JsonNode> awaitListed(String query) {
		List<JsonNode> summaries = new ArrayList<>();
		await().pollInterval(Duration.ofMillis(50)).atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
			HttpResponse<String> response = get("/peekaboot/api/traces?" + query);
			failUnlessOkOrNotFound(response, "listing " + query);
			assertThat(response.statusCode()).as("listing %s", query).isEqualTo(200);
			summaries.clear();
			JSON.readTree(response.body()).path("traces").forEach(row -> summaries.add(row.path("summary")));
			assertThat(summaries).as("no trace listed for %s", query).isNotEmpty();
		});
		return summaries;
	}

	// Lists afresh on every attempt: a trace listed earlier may have been cleared before it is fetched or complete.
	JsonNode awaitListedTrace(String query, Predicate<JsonNode> ready) {
		JsonNode[] trace = new JsonNode[1];
		await().pollInterval(Duration.ofMillis(50)).atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
			HttpResponse<String> listing = get("/peekaboot/api/traces?" + query);
			failUnlessOkOrNotFound(listing, "listing " + query);
			assertThat(listing.statusCode()).as("listing %s", query).isEqualTo(200);
			JsonNode rows = JSON.readTree(listing.body()).path("traces");
			assertThat(rows.size()).as("no trace listed for %s", query).isPositive();
			String traceId = rows.get(0).path("summary").path("traceId").asString();
			HttpResponse<String> response = get("/peekaboot/api/traces/" + traceId);
			failUnlessOkOrNotFound(response, "trace " + traceId);
			assertThat(response.statusCode()).as("trace %s is not stored", traceId).isEqualTo(200);
			trace[0] = JSON.readTree(response.body());
			assertThat(ready.test(trace[0])).as("trace %s is not ready: %s", traceId, trace[0]).isTrue();
		});
		return trace[0];
	}

	// Awaitility retries only assertion errors, so any status but "not yet" fails at once by another exception.
	private static void failUnlessOkOrNotFound(HttpResponse<String> response, String what) {
		if (response.statusCode() != 200 && response.statusCode() != 404) {
			throw new IllegalStateException(what + " answered " + response.statusCode() + ": " + response.body());
		}
	}

	private HttpRequest.Builder request(String path) {
		return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
	}

	private HttpResponse<String> send(HttpRequest.Builder request) {
		try {
			return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

}

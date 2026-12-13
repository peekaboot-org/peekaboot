package org.peekaboot.petclinic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.FileSystemResource;
import org.springframework.samples.petclinic.PetClinicApplication;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PetClinic the way the public demo runs it: the {@code postgres} and {@code demo} profiles against a real
 * PostgreSQL, its password read from a secrets tree and its address from the environment.
 */
// Declared before @SpringBootTest, so the context closes before the container it is wired to stops.
@Testcontainers
@SpringBootTest(classes = PetClinicApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = { "spring.config.import=optional:configtree:target/petclinic-demo-it/secrets/",
				// The container host sets all three, as environment variables.
				"management.endpoint.health.probes.enabled=true",
				"management.endpoint.health.probes.add-additional-paths=true",
				"management.endpoint.health.group.readiness.show-components=always" })
@ActiveProfiles({ "postgres", "demo" })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PetClinicDemoIT {

	private static final Path SECRETS = Path.of("target", "petclinic-demo-it", "secrets");

	private static final Pattern TRACE_ID = Pattern.compile("trace;desc=\"00-([0-9a-f]{32})-");

	private static final Pattern PEEKABOOT_URL = Pattern.compile("(?:src|href)=\"([^\"]*/peekaboot(?:/[^\"]*)?)\"");

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(composeImage("postgres"))
		.withDatabaseName("petclinic")
		.withUsername("petclinic")
		.withPassword(UUID.randomUUID().toString());

	static {
		writeSecret("spring.datasource.password", POSTGRES.getPassword());
	}

	private final HttpClient http = HttpClient.newHttpClient();

	@LocalServerPort
	private int port;

	@DynamicPropertySource
	static void databaseAddress(DynamicPropertyRegistry registry) {
		registry.add("DEMO_POSTGRES_ADDRESS", () -> POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432));
	}

	@Test
	void theOwnersListIsTracedWithItsQueries() {
		HttpResponse<String> owners = get("/owners?lastName=");
		assertThat(owners.statusCode()).isEqualTo(200);

		JsonNode trace = awaitTrace(traceIdOf(owners));

		assertThat(trace.path("summary").path("rootOperation").asString()).isEqualTo("http get /owners");
		List<String> statements = new ArrayList<>();
		trace.path("data").path("queries").forEach(query -> statements.add(query.path("statement").path("text").asString()));
		assertThat(statements).anyMatch(statement -> statement.contains("from owners"));
	}

	@Test
	void pagesCarryTheToolbar() {
		String body = get("/owners?lastName=").body();

		assertThat(body).contains("<script id=\"peekaboot-toolbar-data\"")
			.contains("src=\"/peekaboot/ui/toolbar/toolbar.js\"");
	}

	@Test
	void upstreamsSeedDataIsServedFromPostgres() {
		assertThat(get("/owners/1").body()).contains("George Franklin");
	}

	@Test
	void actuatorExposesHealthAndMetricsOnly() {
		JsonNode actuator = getJson("/actuator");

		assertThat(actuator.path("_links").propertyNames())
			.containsExactlyInAnyOrder("self", "health", "health-path", "metrics", "metrics-requiredMetricName");
	}

	@Test
	void readinessCoversTheDatabase() {
		assertThat(get("/readyz").statusCode()).isEqualTo(200);

		JsonNode readiness = getJson("/actuator/health/readiness");

		assertThat(readiness.path("components").propertyNames()).containsExactlyInAnyOrder("db", "readinessState");
	}

	// The container host drains a deployment until this metric counts no request in flight.
	@Test
	void theInFlightRequestCountIsReadable() {
		get("/");

		JsonNode active = getJson("/actuator/metrics/http.server.requests.active");

		assertThat(active.path("measurements").findValuesAsString("statistic")).contains("ACTIVE_TASKS");
	}

	@Test
	void aForwardedPrefixNeverMovesLinks() {
		String body = send(request("/owners?lastName=").header("X-Forwarded-Prefix", "//evil.example")).body();

		List<String> urls = new ArrayList<>();
		Matcher matcher = PEEKABOOT_URL.matcher(body);
		while (matcher.find()) {
			urls.add(matcher.group(1));
		}
		assertThat(body).doesNotContain("evil.example");
		assertThat(urls).isNotEmpty().allMatch(url -> url.startsWith("/peekaboot"));
	}

	// Spans reach the store as they finish, children first, so the root request names the trace only once it is in.
	private JsonNode awaitTrace(String traceId) {
		JsonNode[] trace = new JsonNode[1];
		await().pollInterval(Duration.ofMillis(50)).atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
			HttpResponse<String> response = get("/peekaboot/api/traces/" + traceId);
			assertThat(response.statusCode()).as("trace %s is not stored yet", traceId).isEqualTo(200);
			trace[0] = JSON.readTree(response.body());
			assertThat(trace[0].path("summary").path("rootActionType").asString()).isEqualTo("HTTP_REQUEST");
		});
		return trace[0];
	}

	private static String traceIdOf(HttpResponse<String> response) {
		Matcher matcher = TRACE_ID.matcher(response.headers().firstValue("Server-Timing").orElse(""));
		assertThat(matcher.find()).as("no Server-Timing trace id: the request was not captured").isTrue();
		return matcher.group(1);
	}

	private JsonNode getJson(String path) {
		return JSON.readTree(get(path).body());
	}

	private HttpResponse<String> get(String path) {
		return send(request(path));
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

	// compose.yml stays the one place the PostgreSQL version lives.
	private static String composeImage(String service) {
		YamlPropertiesFactoryBean compose = new YamlPropertiesFactoryBean();
		compose.setResources(new FileSystemResource("compose.yml"));
		return compose.getObject().getProperty("services." + service + ".image");
	}

	private static void writeSecret(String name, String value) {
		try {
			Files.createDirectories(SECRETS);
			Files.writeString(SECRETS.resolve(name), value);
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

}

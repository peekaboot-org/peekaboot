package org.peekaboot.petclinic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import org.junit.jupiter.api.Test;
import org.peekaboot.backend.errorpage.PeekabootErrorExceptionResolver;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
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
				"management.endpoint.health.group.readiness.show-components=always",
				// Once a year, so no scheduled run races the tests.
				"petclinic.demo.reset-cron=0 0 0 1 1 *" })
@ActiveProfiles({ "postgres", "demo" })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PetClinicDemoIT {

	private static final Path SECRETS = Path.of("target", "petclinic-demo-it", "secrets");

	private static final Pattern TRACE_ID = Pattern.compile("trace;desc=\"00-([0-9a-f]{32})-");

	private static final Pattern PEEKABOOT_URL = Pattern.compile("(?:src|href)=\"([^\"]*/peekaboot(?:/[^\"]*)?)\"");

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Container
	static final PostgreSQLContainer POSTGRES = DemoPostgres.container();

	static {
		writeSecret("spring.datasource.password", POSTGRES.getPassword());
	}

	private final HttpClient http = HttpClient.newHttpClient();

	@LocalServerPort
	private int port;

	@Autowired
	private DemoDataReset reset;

	@Autowired
	private DataSource dataSource;

	@Autowired
	private ConfigurableEnvironment environment;

	@Autowired
	private List<ScheduledTaskHolder> scheduledTaskHolders;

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

	@Test
	void theResetRemovesVisitorDataAndRestoresTheSeed() {
		JdbcClient jdbc = JdbcClient.create(dataSource);
		String insertOwner = "INSERT INTO owners (first_name, last_name, address, city, telephone) "
				+ "VALUES ('Visitor', 'Entry', '1 Road', 'Town', '0123456789') RETURNING id";
		jdbc.sql(insertOwner).query(Integer.class).single();
		jdbc.sql("UPDATE owners SET first_name = 'Renamed' WHERE id = 1").update();

		reset.reset();

		assertThat(jdbc.sql("SELECT count(*) FROM owners WHERE last_name = 'Entry'").query(Integer.class).single())
			.isZero();
		assertThat(jdbc.sql("SELECT first_name || ' ' || last_name FROM owners WHERE id = 1")
			.query(String.class)
			.single()).isEqualTo("George Franklin");
		assertThat(jdbc.sql("SELECT count(*) FROM owners").query(Integer.class).single()).isEqualTo(10);
		// Identities restart after the seed.
		assertThat(jdbc.sql(insertOwner).query(Integer.class).single()).isEqualTo(11);
		reset.reset();
	}

	@Test
	void theDemoServesNoSqlStudio() {
		assertThat(getJson("/peekaboot/api/features").path("sqlStudio").asBoolean()).isFalse();
		assertThat(get("/peekaboot/api/sql-studio/data-sources").statusCode()).isEqualTo(404);
		// said in the profile itself, since a local run would switch it on
		assertThat(environment.getPropertySources()).filteredOn(source -> source.getName().contains("application-demo.yml"))
			.extracting(source -> source.getProperty("peekaboot.sql-studio.enabled"))
			.containsExactly(false);
	}

	@Test
	void theDemoHidesHostDetails() {
		JsonNode runtime = getJson("/peekaboot/api/actuator/all/insights").path("runtime");

		assertThat(runtime.path("hostDetailsHidden").asBoolean()).isTrue();
		assertThat(runtime.path("process").isNull()).isTrue();
	}

	@Test
	void theResetForgetsTheTracesVisitorsLeft() {
		String marker = "pk-visitor-" + UUID.randomUUID();
		String visited = traceIdOf(get("/owners?lastName=" + marker));
		awaitTrace(visited);
		assertThat(get("/peekaboot/api/traces?view=full").body()).contains(marker);

		reset.reset();

		assertThat(get("/peekaboot/api/traces/" + visited).statusCode()).isEqualTo(404);
		assertThat(get("/peekaboot/api/traces?view=full").body()).doesNotContain(marker);
		String after = traceIdOf(get("/owners?lastName="));
		assertThat(awaitTrace(after).path("summary").path("traceId").asString()).isEqualTo(after);
	}

	@Test
	void theResetRunsOnTheConfiguredSchedule() {
		List<CronTask> resets = scheduledTaskHolders.stream()
			.flatMap(holder -> holder.getScheduledTasks().stream())
			.map(ScheduledTask::getTask)
			.filter(CronTask.class::isInstance)
			.map(CronTask.class::cast)
			.filter(task -> task.getRunnable().toString().contains("DemoDataReset.reset"))
			.toList();

		assertThat(resets).singleElement().extracting(CronTask::getExpression).isEqualTo("0 0 0 1 1 *");
	}

	@Test
	void aSubmittedFormNeverPutsTheSessionIdInAUrl() {
		HttpResponse<String> created = send(request("/owners/new").header("Content-Type", "application/x-www-form-urlencoded")
			.POST(HttpRequest.BodyPublishers.ofString(
					"firstName=Ada&lastName=Walker&address=1+Road&city=Town&telephone=0123456789")));

		assertThat(created.statusCode()).isEqualTo(302);
		assertThat(created.headers().firstValue("Location")).hasValueSatisfying(location -> assertThat(location)
			.startsWith("/owners/")
			.doesNotContain(";jsessionid"));
		JsonNode trace = awaitTrace(traceIdOf(created));
		assertThat(trace.path("summary").path("request").path("path").asString()).isEqualTo("/owners/new");
		assertThat(trace.toString()).doesNotContain("jsessionid");
	}

	@Test
	void overviewShowsTheBuildAndPetClinicsCommit() {
		JsonNode application = getJson("/peekaboot/api/actuator/all/insights").path("application");

		assertThat(application.path("build").path("name").asString()).isEqualTo("peekaboot-petclinic");
		assertThat(application.path("git").path("commit").path("id").asString())
			.isNotEmpty()
			.satisfies(id -> assertThat(petClinicCommit()).startsWith(id));
	}

	@Test
	void theErrorPageIsPeekabootsNotPetClinics() {
		// Not additive, so the failure /oups logs on purpose is asserted here and kept off the console.
		Logger resolverLog = (Logger) LoggerFactory.getLogger(PeekabootErrorExceptionResolver.class);
		ListAppender<ILoggingEvent> logged = new ListAppender<>();
		logged.start();
		resolverLog.addAppender(logged);
		resolverLog.setAdditive(false);
		HttpResponse<String> crash;
		try {
			crash = send(request("/oups").header("Accept", "text/html"));
		}
		finally {
			resolverLog.setAdditive(true);
			resolverLog.detachAppender(logged);
		}

		assertThat(crash.statusCode()).isEqualTo(500);
		assertThat(crash.body()).contains("class=\"pk-error\"").doesNotContain("Something happened");
		assertThat(logged.list).singleElement()
			.satisfies(event -> assertThat(event.getFormattedMessage()).startsWith("Request processing failed")
				.contains("Expected: controller used to showcase"));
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

	private static String petClinicCommit() {
		try {
			Process git = new ProcessBuilder("git", "-C", "../spring-petclinic", "rev-parse", "HEAD").start();
			String commit = new String(git.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
			assertThat(git.waitFor()).as("git rev-parse HEAD in the submodule").isZero();
			return commit;
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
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

package org.peekaboot.petclinic;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.samples.petclinic.PetClinicApplication;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.JsonNode;

/**
 * Checks that the demo-data reset's TRUNCATE keeps its SQL text in the scheduled job's trace. It pins a fix that is
 * not released yet, so only the {@code walk} profile runs it.
 */
// Declared before @SpringBootTest, so the context closes before the container it is wired to stops.
@Testcontainers
@SpringBootTest(classes = PetClinicApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = { "petclinic.demo.reset-cron=*/2 * * * * *",
				// A reset still running at context close would fail on a closed pool.
				"spring.task.scheduling.shutdown.await-termination=true",
				"spring.task.scheduling.shutdown.await-termination-period=10s" })
@ActiveProfiles({ "postgres", "demo" })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Tag("walk")
class DemoDataResetWalkIT {

	private static final Pattern TRUNCATE = Pattern
		.compile("TRUNCATE (?<tables>[a-z_]+(?:, [a-z_]+)*) RESTART IDENTITY CASCADE");

	@Container
	static final PostgreSQLContainer POSTGRES = DemoPostgres.container();

	@LocalServerPort
	private int port;

	@DynamicPropertySource
	static void database(DynamicPropertyRegistry registry) {
		DemoPostgres.registerProperties(registry, POSTGRES);
	}

	@Test
	void theResetsTruncateKeepsItsText() {
		PeekabootApi api = new PeekabootApi(port);
		JsonNode trace = api.awaitListedTrace("rootActionType=SCHEDULED_JOB&rootOperation="
				+ PeekabootApi.enc("task demoDataReset.reset") + "&limit=1",
				t -> "SCHEDULED_JOB".equals(t.path("summary").path("rootActionType").asString())
						&& truncateQueryOf(t) != null);
		JsonNode truncate = truncateQueryOf(trace);
		assertThat(truncate).as("a TRUNCATE query in %s", trace).isNotNull();
		String text = truncate.path("statement").path("text").asString();
		Matcher matcher = TRUNCATE.matcher(text);
		assertThat(matcher.matches()).as("TRUNCATE text: %s", text).isTrue();
		assertThat(Set.of(matcher.group("tables").split(", ")))
			.containsExactlyInAnyOrderElementsOf(Arrays.asList("types", "pets", "vets", "vet_specialties",
					"specialties", "owners", "visits"));
		String spanId = truncate.path("spanId").asString();
		assertThat(spanNamed(trace.path("data").path("rootSpan"), spanId)).hasValue("TRUNCATE");
	}

	private static JsonNode truncateQueryOf(JsonNode trace) {
		JsonNode truncate = null;
		for (JsonNode query : trace.path("data").path("queries")) {
			if (query.path("statement").path("text").asString().startsWith("TRUNCATE ")) {
				truncate = query;
			}
		}
		return truncate;
	}

	private static Optional<String> spanNamed(JsonNode span, String spanId) {
		if (spanId.equals(span.path("spanId").asString())) {
			return Optional.of(span.path("name").asString());
		}
		for (JsonNode child : span.path("children")) {
			Optional<String> found = spanNamed(child, spanId);
			if (found.isPresent()) {
				return found;
			}
		}
		return Optional.empty();
	}

}

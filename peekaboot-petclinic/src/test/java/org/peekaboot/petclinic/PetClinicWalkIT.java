package org.peekaboot.petclinic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;

import com.microsoft.playwright.Response;
import com.microsoft.playwright.Route;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.errorpage.PeekabootErrorExceptionResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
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
 * Walks the demo's pages in a browser and checks each page's state and Peekaboot's verdict on its trace. It pins
 * fixes that are not released yet, so only the {@code walk} profile runs it.
 */
// Declared before @SpringBootTest, so the context closes before the container it is wired to stops.
@Testcontainers
@SpringBootTest(classes = PetClinicApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		// Once a year, so no reset wipes data mid-walk.
		properties = "petclinic.demo.reset-cron=0 0 0 1 1 *")
@ActiveProfiles({ "postgres", "demo" })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Tag("walk")
class PetClinicWalkIT extends WalkTestBase {

	@Container
	static final PostgreSQLContainer POSTGRES = DemoPostgres.container();

	@Autowired
	private DataSource dataSource;

	@DynamicPropertySource
	static void database(DynamicPropertyRegistry registry) {
		DemoPostgres.registerProperties(registry, POSTGRES);
	}

	@Test
	void theWelcomePageWorks() {
		Response welcome = visit("/");

		assertPageWorks(welcome, 200);
		assertThat(page.textContent("h2")).isEqualTo("Welcome");
		assertVerdict(traceIdOf(welcome), "OK");
	}

	@Test
	void theFindOwnersLinkOpensTheSearchForm() {
		visit("/");
		Response form = clickThrough("a[href=\"/owners/find\"]");

		assertPageWorks(form, 200);
		assertThat(page.textContent("h2")).isEqualTo("Find Owners");
		assertVerdict(traceIdOf(form), "OK");
	}

	// The toolbar polls its trace until stored; that 404 is the only failure the check forgives.
	@Test
	void thePageCheckForgivesTheToolbarsEarlyPollAlone() {
		AtomicBoolean refused = new AtomicBoolean();
		page.route("**/peekaboot/api/traces/*", route -> {
			if (refused.compareAndSet(false, true)) {
				route.fulfill(new Route.FulfillOptions().setStatus(404));
			}
			else {
				route.resume();
			}
		});
		AtomicReference<Response> welcome = new AtomicReference<>();
		page.waitForResponse(response -> response.status() == 404 && response.url().contains("/peekaboot/api/traces/"),
				() -> welcome.set(visit("/")));

		assertPageWorks(welcome.get(), 200);

		page.route("**/resources/css/petclinic.css",
				route -> route.fulfill(new Route.FulfillOptions().setStatus(404)));
		Response broken = visit("/");

		assertThatThrownBy(() -> assertPageWorks(broken, 200)).isInstanceOf(AssertionError.class)
			.hasMessageContaining("/resources/css/petclinic.css");
	}

	// An asset that fails outright, not by an abort, still breaks the page.
	@Test
	void aRequestThatFailsOutrightBreaksThePage() {
		page.route("**/resources/css/petclinic.css", Route::abort);
		Response broken = visit("/");

		assertThatThrownBy(() -> assertPageWorks(broken, 200)).isInstanceOf(AssertionError.class)
			.hasMessageContaining("/resources/css/petclinic.css");
	}

	@Test
	void aSearchWithNoMatchSaysSo() {
		Response results = search("Zzyzx");

		assertPageWorks(results, 200);
		assertThat(page.textContent("body")).contains("has not been found");
		JsonNode trace = assertVerdict(traceIdOf(results), "OK", "VALIDATION_FAILED");
		assertThat(issue(trace, "VALIDATION_FAILED").path("severity").asString()).isEqualTo("info");
		assertThat(issue(trace, "VALIDATION_FAILED").path("value").asInt()).isEqualTo(1);
	}

	@Test
	void aSearchWithOneMatchOpensTheOwner() {
		visit("/owners/find");
		page.fill("#lastName", "Franklin");
		Instant before = Instant.now();
		Response owner = clickThrough("button[type=submit]");

		assertVerdict(awaitRedirectTraceId("http get /owners", before), "OK");
		assertPageWorks(owner, 200);
		assertThat(page.url()).endsWith("/owners/1");
		assertThat(page.textContent("body")).contains("George Franklin");
		assertVerdict(traceIdOf(owner), "OK");
	}

	@Test
	void aSearchForEveryoneListsTheFirstPage() {
		Response results = search("");

		assertPageWorks(results, 200);
		assertThat(page.textContent("h2")).isEqualTo("Owners");
		assertVerdict(traceIdOf(results), "OK");
	}

	@Test
	void theSecondPageOfOwnersOpens() {
		visit("/owners?lastName=");
		Response second = clickThrough("a[href*=\"page=2\"]");

		assertPageWorks(second, 200);
		assertVerdict(traceIdOf(second), "OK");
	}

	@Test
	void aPageBeyondTheLastFallsBackToTheFirst() {
		Instant before = Instant.now();
		Response first = visit("/owners?page=99");

		assertVerdict(awaitRedirectTraceId("http get /owners", before), "OK");
		assertPageWorks(first, 200);
		assertThat(page.url()).contains("page=1");
		assertVerdict(traceIdOf(first), "OK");
	}

	@Test
	void anOwnerShowsTheirDetails() {
		Response owner = visit("/owners/1");

		assertPageWorks(owner, 200);
		assertThat(page.textContent("h2")).isEqualTo("Owner Information");
		assertVerdict(traceIdOf(owner), "OK");
	}

	@Test
	void anOwnerWithSeveralPetsShowsTheirVisits() {
		Response owner = visit("/owners/6");

		assertPageWorks(owner, 200);
		assertVerdict(traceIdOf(owner), "OK");
	}

	@Test
	void anUnknownOwnerFailsWithItsCauseAndLog() {
		assertFailsWithCauseAndLog("/owners/9999", "Owner not found with id: 9999");
	}

	@Test
	void theVetsListOpens() {
		Response vets = visit("/vets.html");

		assertPageWorks(vets, 200);
		assertThat(page.textContent("h2")).isEqualTo("Veterinarians");
		assertVerdict(traceIdOf(vets), "OK");
	}

	@Test
	void theSecondPageOfVetsOpens() {
		visit("/vets.html");
		Response second = clickThrough("a[href*=\"page=2\"]");

		assertPageWorks(second, 200);
		assertVerdict(traceIdOf(second), "OK");
	}

	@Test
	void oupsFailsWithItsCauseAndLog() {
		assertFailsWithCauseAndLog("/oups", "Expected: controller used to showcase");
	}

	@Test
	void anUnknownPageAnswersNotFound() {
		Response missing = visit("/no-such-page");

		assertPageWorks(missing, 404);
		assertVerdict(traceIdOf(missing), "OK", "CLIENT_ERROR");
	}

	@Test
	void theLanguageSwitchesToGermanAndBack() {
		Response german = visit("/?lang=de");
		assertPageWorks(german, 200);
		assertThat(page.textContent("h2")).isEqualTo("Willkommen");
		assertVerdict(traceIdOf(german), "OK");

		Response vets = visit("/vets.html");
		assertPageWorks(vets, 200);
		assertThat(page.textContent("h2")).isEqualTo("Tier\u00e4rzte");
		assertVerdict(traceIdOf(vets), "OK");

		Response english = visit("/?lang=en");
		assertPageWorks(english, 200);
		assertThat(page.textContent("h2")).isEqualTo("Welcome");
		assertVerdict(traceIdOf(english), "OK");
	}

	@Test
	void theNewOwnerFormOpens() {
		Response form = visit("/owners/new");

		assertPageWorks(form, 200);
		assertVerdict(traceIdOf(form), "OK");
	}

	@Test
	void anInvalidOwnerIsRefusedWithFourErrors() {
		visit("/owners/new");
		page.fill("#firstName", "Walk");
		page.fill("#telephone", "12ab");
		Response refused = clickThrough("button[type=submit]");

		assertPageWorks(refused, 200);
		assertThat(page.locator(".has-error").count()).isEqualTo(4);
		assertValidationFailed(assertVerdict(traceIdOf(refused), "OK", "VALIDATION_FAILED"), 4);
	}

	@Test
	void aValidOwnerIsCreated() {
		// Leaves a 302 on the route first, so the lookup below has to tell this walk's from an older one.
		String owner = "firstName=Walker&lastName=Testwalk&address=" + PeekabootApi.enc("1 Walk St.")
				+ "&city=Madison&telephone=6085551234";
		assertThat(api.postForm("/owners/new", owner).statusCode()).isEqualTo(302);
		visit("/owners/new");
		page.fill("#firstName", "Walker");
		page.fill("#lastName", "Testwalk");
		page.fill("#address", "1 Walk St.");
		page.fill("#city", "Madison");
		page.fill("#telephone", "6085551234");
		Instant before = Instant.now();
		Response created = clickThrough("button[type=submit]");

		assertVerdict(awaitRedirectTraceId("http post /owners/new", before), "OK");
		assertPageWorks(created, 200);
		assertThat(page.url()).matches(".*/owners/\\d+");
		assertThat(page.textContent("body")).contains("Walker Testwalk");
		assertVerdict(traceIdOf(created), "OK");
	}

	@Test
	void anOwnerIsEdited() {
		int owner = newOwner();
		Response form = visit("/owners/" + owner + "/edit");
		assertPageWorks(form, 200);
		assertVerdict(traceIdOf(form), "OK");
		page.fill("#city", "Monona");
		Instant before = Instant.now();
		Response edited = clickThrough("button[type=submit]");

		assertVerdict(awaitRedirectTraceId("http post /owners/{ownerId}/edit", before), "OK");
		assertPageWorks(edited, 200);
		assertThat(page.textContent("body")).contains("Monona");
		assertVerdict(traceIdOf(edited), "OK");
	}

	@Test
	void theNewPetFormOpens() {
		int owner = newOwner();
		Response form = visit("/owners/" + owner + "/pets/new");

		assertPageWorks(form, 200);
		assertVerdict(traceIdOf(form), "OK", "REPEATED_QUERY");
	}

	@Test
	void aBlankPetIsRefusedWithTwoErrors() {
		int owner = newOwner();
		visit("/owners/" + owner + "/pets/new");
		Response refused = clickThrough("button[type=submit]");

		assertPageWorks(refused, 200);
		assertValidationFailed(assertVerdict(traceIdOf(refused), "OK", "REPEATED_QUERY", "VALIDATION_FAILED"), 2);
	}

	@Test
	void aValidPetIsAdded() {
		int owner = newOwner();
		visit("/owners/" + owner + "/pets/new");
		page.fill("#name", "Rex");
		page.fill("#birthDate", "2020-05-01");
		page.selectOption("#type", "dog");
		Instant before = Instant.now();
		Response added = clickThrough("button[type=submit]");

		assertVerdict(awaitRedirectTraceId("http post /owners/{ownerId}/pets/new", before), "OK");
		assertPageWorks(added, 200);
		assertThat(page.textContent("body")).contains("Rex");
		assertVerdict(traceIdOf(added), "OK");
	}

	@Test
	void aDuplicatePetNameIsRefused() {
		int owner = newOwner();
		newPet(owner, "Rex", "dog");
		visit("/owners/" + owner + "/pets/new");
		page.fill("#name", "Rex");
		page.fill("#birthDate", "2021-05-01");
		page.selectOption("#type", "cat");
		Response refused = clickThrough("button[type=submit]");

		assertPageWorks(refused, 200);
		assertThat(page.textContent("body")).contains("is already in use");
		assertValidationFailed(assertVerdict(traceIdOf(refused), "OK", "REPEATED_QUERY", "VALIDATION_FAILED"), 1);
	}

	@Test
	void aPetIsRenamed() {
		int owner = newOwner();
		int pet = newPet(owner, "Rex", "dog");
		Response form = visit("/owners/" + owner + "/pets/" + pet + "/edit");
		assertPageWorks(form, 200);
		assertVerdict(traceIdOf(form), "OK", "REPEATED_QUERY");
		page.fill("#name", "Rexy");
		Instant before = Instant.now();
		Response renamed = clickThrough("button[type=submit]");

		assertVerdict(awaitRedirectTraceId("http post /owners/{ownerId}/pets/{petId}/edit", before), "OK");
		assertPageWorks(renamed, 200);
		assertThat(page.textContent("body")).contains("Rexy");
		assertVerdict(traceIdOf(renamed), "OK");
	}

	@Test
	void theNewVisitFormOpens() {
		int owner = newOwner();
		int pet = newPet(owner, "Rex", "dog");
		Response form = visit("/owners/" + owner + "/pets/" + pet + "/visits/new");

		assertPageWorks(form, 200);
		assertVerdict(traceIdOf(form), "OK");
	}

	// The form's date input carries a minimum, so the browser sends nothing; the server's side is covered over HTTP.
	@Test
	void theBrowserRefusesAVisitInThePast() {
		int owner = newOwner();
		int pet = newPet(owner, "Rex", "dog");
		assertPageWorks(visit("/owners/" + owner + "/pets/" + pet + "/visits/new"), 200);
		String formUrl = page.url();
		page.fill("#date", "2020-01-01");
		page.fill("#description", "walk check");
		page.click("button[type=submit]");

		assertThat(page.url()).isEqualTo(formUrl);
		assertThat(page.evaluate("document.querySelector('#date').validity.rangeUnderflow")).isEqualTo(true);
	}

	@Test
	void aVisitIsBooked() {
		int owner = newOwner();
		int pet = newPet(owner, "Rex", "dog");
		visit("/owners/" + owner + "/pets/" + pet + "/visits/new");
		page.fill("#description", "walk check-up");
		Instant before = Instant.now();
		Response booked = clickThrough("button[type=submit]");

		assertVerdict(awaitRedirectTraceId("http post /owners/{ownerId}/pets/{petId}/visits/new", before), "OK");
		assertPageWorks(booked, 200);
		assertThat(page.textContent("body")).contains("walk check-up");
		assertVerdict(traceIdOf(booked), "OK");
	}

	// Chromium turns a raised error into "<name>: <message>", so the bare WebKit text goes through the predicate.
	@Test
	void thePageCheckForgivesAnAbortedToolbarPollAlone() {
		String pollUrl = baseUrl + "/peekaboot/api/traces/" + "0123456789abcdef".repeat(2);
		String abort = "Fetch API cannot load %s due to access control checks.";

		assertThat(isAbortedToolbarPoll(abort.formatted(pollUrl))).isTrue();
		assertThat(isAbortedToolbarPoll(abort.formatted(baseUrl + "/peekaboot/api/traces"))).isFalse();
		assertThat(isAbortedToolbarPoll(abort.formatted(baseUrl + "/owners/1"))).isFalse();
		assertThat(isAbortedToolbarPoll("Fetch API cannot load " + pollUrl + " for another reason.")).isFalse();
		assertThat(isAbortedToolbarPoll("TypeError: undefined is not a function")).isFalse();

		Response welcome = visit("/");
		raisePageError("Some other failure");
		assertThatThrownBy(() -> assertPageWorks(welcome, 200)).isInstanceOf(AssertionError.class)
			.hasMessageContaining("pageerror")
			.hasMessageContaining("Some other failure");
	}

	private Response search(String lastName) {
		visit("/owners/find");
		page.fill("#lastName", lastName);
		return clickThrough("button[type=submit]");
	}

	// The 500 is the demo's own doing, so its log line is captured here and must reach the trace.
	private void assertFailsWithCauseAndLog(String path, String causeText) {
		Response failed;
		List<ILoggingEvent> logged;
		try (CapturedLog log = captureLog(PeekabootErrorExceptionResolver.class)) {
			failed = visit(path);
			logged = log.events();
		}

		assertPageWorks(failed, 500);
		assertThat(logged).singleElement().satisfies(event -> {
			assertThat(event.getLevel()).isEqualTo(Level.ERROR);
			assertThat(event.getFormattedMessage()).startsWith("Request processing failed").contains(causeText);
		});
		JsonNode trace = assertVerdict(traceIdOf(failed), "ERROR");
		assertThat(trace.path("data").path("logs")).singleElement().satisfies(entry -> {
			assertThat(entry.path("level").asString()).isEqualTo("ERROR");
			assertThat(entry.path("message").asString()).startsWith("Request processing failed");
		});
		assertThat(trace.path("summary").path("reasons")).extracting(reason -> reason.path("kind").asString())
			.contains("ERROR_LOG");
		assertThat(trace.path("summary").path("cause").path("message").asString()).contains(causeText);
	}

	private void raisePageError(String message) {
		AtomicBoolean delivered = new AtomicBoolean();
		// Registered after WalkTestBase's listener, so the walk has seen the error by the time this one fires.
		page.onPageError(error -> delivered.set(true));
		page.evaluate("message => setTimeout(() => { throw new Error(message) }, 0)", message);
		// Playwright delivers events only while the test thread is inside a call.
		page.waitForCondition(delivered::get);
	}

	private static void assertValidationFailed(JsonNode trace, int errors) {
		JsonNode validation = issue(trace, "VALIDATION_FAILED");
		assertThat(validation.path("severity").asString()).isEqualTo("info");
		assertThat(validation.path("value").asInt()).as("errors in %s", validation).isEqualTo(errors);
	}

	private int newOwner() {
		return JdbcClient.create(dataSource)
			.sql("""
					INSERT INTO owners (first_name, last_name, address, city, telephone)
					VALUES ('Walker', 'Testwalk', '1 Walk St.', 'Madison', '6085551234') RETURNING id""")
			.query(Integer.class)
			.single();
	}

	private int newPet(int ownerId, String name, String type) {
		return JdbcClient.create(dataSource)
			.sql("""
					INSERT INTO pets (name, birth_date, type_id, owner_id)
					VALUES (?, DATE '2020-05-01', (SELECT id FROM types WHERE name = ?), ?) RETURNING id""")
			.params(name, type, ownerId)
			.query(Integer.class)
			.single();
	}

}

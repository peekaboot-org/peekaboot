package org.peekaboot.petclinic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import com.microsoft.playwright.Response;
import com.microsoft.playwright.Route;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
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

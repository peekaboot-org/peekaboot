package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.entity.Person;
import org.peekaboot.testingapp.integration.ProfileServiceSidecar;
import org.peekaboot.testingapp.integration.StartsContainers;
import org.peekaboot.testingapp.integration.TestImages;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;

/**
 * The call target in a span's details, on the spans the testing app produced against a real
 * go-httpbin and a real MySQL inventory: what the panel lists is what the trace API served, and a
 * value taken from the configuration says so.
 */
@StartsContainers
@SpringBootTest(classes = TestingApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CallTargetPanelIT extends SeededPersonTestBase implements ProfileServiceSidecar {

    private static final boolean PLAIN = "plain".equals(System.getProperty("peekaboot.it.jdbc-mode"));

    private static final String MARKER = ".pk-call-target__marker";

    private static final String NOTE = ".pk-call-target__note";

    private static final int MAX_TABS_TO_THE_MARKER = 20;

    // No @ServiceConnection: that would hand MySQL to the primary DataSource's connection details.
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer(TestImages.MYSQL);

    @DynamicPropertySource
    static void inventoryOnMySql(DynamicPropertyRegistry registry) {
        registry.add("app.datasource.inventory.url", MYSQL::getJdbcUrl);
        registry.add("app.datasource.inventory.username", MYSQL::getUsername);
        registry.add("app.datasource.inventory.password", MYSQL::getPassword);
    }

    /** The span's attributes panel, opened, once the page's trace has a span chosen by {@code jsSpanTest}. */
    private String openedPanelOfSpanWhere(String path, String jsSpanTest) {
        page.navigate(baseUrl + path);
        String traceId = toolbar.traceId();
        JsonNode span = awaitJson(
                contextPath() + "/peekaboot/api/traces/" + traceId,
                "trace => { const walk = span => (" + jsSpanTest + ")(span) ? span"
                        + " : (span.children || []).map(walk).find(Boolean);"
                        + " return trace.data.rootSpan ? walk(trace.data.rootSpan) : null; }",
                "no matching span in trace " + traceId);
        openTraceDeepLink(traceId);
        String spanId = span.path("spanId").asString();
        overlay.click(".pk-gantt-row[data-span-id='" + spanId + "'] .pk-gantt-name__toggle");
        // double quotes: the selector is spliced into single-quoted script strings
        String panel = "[id=\"pk-span-attrs-" + spanId + "\"]";
        overlay.waitFor(panel + " .pk-call-target");
        return panel;
    }

    /** The panel's rows as label to its parts' text, one line per row. */
    private List<String> rows(String panel) {
        @SuppressWarnings("unchecked")
        List<String> rows = (List<String>) overlay.evaluate("""
                (root, panel) => Array.from(root.querySelectorAll(`${panel} .pk-call-target__row`), row =>
                    row.querySelector('.pk-call-target__label').textContent + ': '
                    + Array.from(row.querySelectorAll('.pk-call-target__part'),
                        part => part.firstChild.textContent).join(' | '))""", panel);
        return rows;
    }

    /** The query is masked on the server, so the panel shows what the API served and never the secret. */
    @Test
    void anOutgoingHttpSpanShowsItsBaseUrlPathAndQuery() {
        String token = "ghp_" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6q7R8";
        person.setEmail(token + "@example.com");
        Person withSecret = personRepository.save(person);

        String panel = openedPanelOfSpanWhere(
                "/persons/" + withSecret.getId(), "span => span.callType === 'OUTGOING' && span.call != null");

        assertThat(rows(panel))
                .containsExactly(
                        "Base URL: " + ProfileServiceSidecar.httpbinUrl(),
                        "Path: /anything/profiles/" + withSecret.getId(),
                        "Query: email = " + MaskingEngine.MASK_LITERAL + "@example.com");
        assertThat(overlay.text(panel)).doesNotContain(token);
        assertThat(overlay.text(panel + " .pk-span-details__method")).isEqualTo("GET");
        assertThat(overlay.evaluate("(root, panel) => root.querySelectorAll(`${panel} " + MARKER + "`).length", panel))
                .as("nothing of an outgoing call comes from the configuration")
                .isEqualTo(0);
    }

    /**
     * The OpenTelemetry JDBC module puts the server and database on a MySQL statement's span; the
     * data source's bean name is the one fact only the configuration has.
     */
    @Test
    void anSqlSpanShowsHostFromTheSpanAndDataSourceFromConfiguration() {
        assumeFalse(PLAIN, "plain JDBC spans name neither host nor database, so both come from the configuration");

        String panel = openedPanelOfSpanWhere(
                "/goods-receipts",
                "span => span.callType === 'SQL' && span.call?.dataSource?.value === 'inventoryDataSource'"
                        + " && span.call.hosts?.origin === 'SPAN'");

        assertThat(rows(panel))
                .containsExactly(
                        "System: MySQL",
                        "Host: " + MYSQL.getHost() + ":" + MYSQL.getMappedPort(3306),
                        "Database: test",
                        "Data source: inventoryDataSource");
        assertThat(overlay.evaluate(
                        "(root, panel) => Array.from(root.querySelectorAll(`${panel} .pk-call-target__row`))"
                                + ".filter(row => row.querySelector('" + MARKER
                                + "')).map(row => row.firstChild.textContent)",
                        panel))
                .as("only the data source is marked")
                .isEqualTo(List.of("Data source"));
    }

    @Test
    void aConfigurationValueSaysSoOnHoverAndFocus() {
        assumeFalse(PLAIN, "see anSqlSpanShowsHostFromTheSpanAndDataSourceFromConfiguration");
        String panel = openedPanelOfSpanWhere(
                "/goods-receipts",
                "span => span.callType === 'SQL' && span.call?.dataSource?.value === 'inventoryDataSource'"
                        + " && span.call.hosts?.origin === 'SPAN'");
        String noteOpacity = "root => getComputedStyle(root.querySelector('" + panel + " " + NOTE + "')).opacity";
        String noteVisibility = "root => getComputedStyle(root.querySelector('" + panel + " " + NOTE + "')).visibility";
        String explanation = "Not recorded on the span; Peekaboot matched it to the configured data source.";

        assertThat(overlay.evaluate(noteOpacity)).as("hidden until asked for").isEqualTo("0");
        assertThat(overlay.evaluate(noteVisibility))
                .as("a screen reader in browse mode does not read it after the marker")
                .isEqualTo("hidden");
        assertThat(overlay.text(panel + " " + MARKER)).isEqualTo("from configuration");

        page.hover(TraceOverlay.HOST + " " + panel + " " + MARKER);
        overlay.waitUntil("root => (" + noteOpacity + ")(root) === '1'");
        assertThat(overlay.evaluate(noteVisibility)).isEqualTo("visible");
        assertThat(overlay.text(panel + " " + NOTE)).isEqualTo(explanation);

        page.mouse().move(0, 0);
        overlay.waitUntil("root => (" + noteOpacity + ")(root) === '0'");
        overlay.waitUntil("root => (" + noteVisibility + ")(root) === 'hidden'");
        String markerFocused = "root => root.activeElement === root.querySelector('" + panel + " " + MARKER + "')";
        // overlay.click() clicks in script and leaves focus where it was, where a user's click focuses the name.
        overlay.evaluate("root => root.querySelector('" + panel
                + "').closest('.pk-gantt-span').querySelector('.pk-gantt-name__toggle').focus()");
        // From the name button the panel was opened with, past the row's other controls.
        for (int presses = 0;
                presses < MAX_TABS_TO_THE_MARKER && !Boolean.TRUE.equals(overlay.evaluate(markerFocused));
                presses++) {
            page.keyboard().press("Tab");
        }
        assertThat(overlay.evaluate(markerFocused)).as("Tab reaches the marker").isEqualTo(true);
        assertThat(overlay.evaluate(
                        "root => root.querySelector('" + panel + " " + MARKER + "').matches(':focus-visible')"))
                .isEqualTo(true);
        overlay.waitUntil("root => (" + noteOpacity + ")(root) === '1'");
        assertThat(overlay.evaluate(
                        "root => root.querySelector('" + panel + " " + MARKER + "').getAttribute('aria-describedby')"
                                + " === root.querySelector('" + panel + " " + NOTE + "').id"))
                .as("a screen reader gets the same explanation")
                .isEqualTo(true);
    }
}

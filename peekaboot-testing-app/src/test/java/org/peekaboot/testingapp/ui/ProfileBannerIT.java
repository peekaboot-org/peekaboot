package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.integration.ProfileServiceSidecar;
import org.peekaboot.testingapp.integration.StartsContainers;
import org.peekaboot.testingapp.profile.ProfileClient;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.boot.test.context.SpringBootTest;

/** The profile scenarios' banners against a real go-httpbin, so each page's trace holds the call its banner points at. */
@StartsContainers
@SpringBootTest(classes = TestingApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProfileBannerIT extends SeededPersonTestBase implements ProfileServiceSidecar {

    /** A JS function of the trace JSON: the id of its outbound HTTP call, or null while it has not arrived. */
    private static final String HTTP_CLIENT_SPAN_ID = """
            trace => {
                const walk = span => span.kind === 'CLIENT' && span.tags['http.url'] != null
                        ? span.spanId
                        : (span.children || []).map(walk).find(Boolean);
                return trace.data.rootSpan ? walk(trace.data.rootSpan) : null;
            }""";

    @BeforeEach
    void captureBrowserConsole() {
        captureBrowserSignals();
    }

    /** The page's SERVER span carries http.url too, and its JDBC spans are CLIENT spans: neither may take the link. */
    @Test
    void theBannerLandsOnTheOutboundCall() {
        assertTheBannerLandsOnTheOutboundCall("");
    }

    @Test
    void theSlowProfileBannerLandsOnTheOutboundCall() {
        assertTheBannerLandsOnTheOutboundCall("?profile=slow");
    }

    /** The failed call is the trace's cause as well, and the client logs it. */
    @Test
    void theUnavailableProfileBannerLandsOnTheOutboundCall() {
        try (LogCapture profileClient = LogCapture.attach(ProfileClient.class)) {
            assertTheBannerLandsOnTheOutboundCall("?profile=unavailable");

            assertThat(profileClient.events())
                    .singleElement()
                    .satisfies(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN));
        }
    }

    private void assertTheBannerLandsOnTheOutboundCall(String query) {
        page.navigate(baseUrl + "/persons/" + person.getId() + query);
        String traceId = toolbar.traceId();
        String call = awaitJson(
                        contextPath() + "/peekaboot/api/traces/" + traceId,
                        HTTP_CLIENT_SPAN_ID,
                        "no outbound call in trace " + traceId)
                .asString();
        page.waitForSelector("#banner-trace:not([hidden])");

        assertThat(page.locator("#banner-trace").evaluate("link => link.href"))
                .isEqualTo(dashboardUrl("#traces/" + traceId + "/spans?span=" + call));
    }
}

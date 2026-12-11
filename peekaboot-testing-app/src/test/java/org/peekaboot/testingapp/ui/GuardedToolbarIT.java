package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.peekaboot.backend.security.DashboardCredentials;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * What Peekaboot's own guard looks like from a real browser. On an ordinary application page the
 * toolbar's script is a subresource the guard refuses, and a challenge on it would raise a
 * credential dialog on every page of the application. Inside the dashboard the same refusal leaves
 * the browser to send the credentials it signed in with on its own.
 */
@SpringBootTest(classes = TestingApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
// inheritProfiles = false because auto-security stands alone: the inherited test profile is not the one that arms the
// guard.
@ActiveProfiles(profiles = "auto-security", inheritProfiles = false)
class GuardedToolbarIT extends PlaywrightTestBase {

    @TempDir
    static Path credentialsDir;

    @Autowired
    private DashboardCredentials credentials;

    @DynamicPropertySource
    static void guardProperties(DynamicPropertyRegistry registry) {
        registry.add(
                "peekaboot.security.credentials-file",
                () -> credentialsDir.resolve("security.properties").toString());
        registry.add("peekaboot.dev-toolbar.enabled", () -> "true");
    }

    @Test
    void anAnonymousPageIsRefusedTheToolbarScriptWithoutAChallenge() {
        try (BrowserContext anonymous = browser().newContext(newContextOptions())) {
            Page anonymousPage = anonymous.newPage();
            List<String> guardedResponses = new CopyOnWriteArrayList<>();
            List<String> challenged = new CopyOnWriteArrayList<>();
            anonymousPage.onResponse(response -> {
                if (response.url().contains("/peekaboot/")) {
                    if (response.headers().containsKey("www-authenticate")) {
                        challenged.add(response.url());
                    }
                    guardedResponses.add(response.url() + " " + response.status());
                }
            });

            anonymousPage.navigate(baseUrl + "/persons");
            // the challenge list is filled before the entry this waits on, so it is complete when the wait ends
            anonymousPage.waitForCondition(() -> guardedResponses.stream().anyMatch(GuardedToolbarIT::isRefusedScript));

            assertThat(challenged).as("responses carrying WWW-Authenticate").isEmpty();
        }
    }

    /** The dashboard's scripts and API calls get no challenge, so they load only if the browser sends its sign-in unasked. */
    @Test
    void aDeepLinkRendersItsTargetAfterOneSignIn() {
        String deepLink = baseUrl + "/peekaboot/ui/dashboard/index.html?probe=1#loggers";
        try (BrowserContext signingIn = browser()
                .newContext(newContextOptions().setHttpCredentials(credentials.username(), credentials.plaintext()))) {
            Page dashboardPage = signingIn.newPage();
            List<String> requested = new CopyOnWriteArrayList<>();
            dashboardPage.onRequest(request -> requested.add(request.url()));

            dashboardPage.navigate(deepLink);
            dashboardPage.waitForSelector(Dashboard.tabReadySelector("loggers"));

            assertThat(requested).anyMatch(url -> url.startsWith(baseUrl + "/peekaboot/?to="));
            assertThat(dashboardPage.url()).isEqualTo(deepLink);
        }
    }

    private static boolean isRefusedScript(String recordedResponse) {
        return recordedResponse.endsWith("/peekaboot/ui/toolbar/toolbar.js 401");
    }
}

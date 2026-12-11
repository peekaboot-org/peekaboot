package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.security.DashboardCredentials;
import org.peekaboot.fixtures.DashboardAsyncDispatchController;
import org.peekaboot.fixtures.DashboardForwardController;
import org.peekaboot.fixtures.DashboardIncludeController;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.StreamUtils;
import tools.jackson.databind.JsonNode;

/**
 * No unit test can see this: a real deployment launch arms Peekaboot's guard and really
 * challenges the dashboard over HTTP, and the generated password really survives a restart. {@code SecuredPeekabootIT}
 * covers the other half: the guard still challenges a user the application's own chain signed
 * in.
 *
 * <p>Runs under the {@code auto-security} profile, the only one in this module that arms
 * Peekaboot's guard. Spring Security's servlet auto-configuration stays excluded there, as in
 * application-test.yml, so the guard is the only thing that challenges a request.
 */
@SpringBootTest(
        classes = {
            TestingApp.class,
            DashboardForwardController.class,
            DashboardIncludeController.class,
            DashboardAsyncDispatchController.class
        },
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("auto-security")
// Its own SpringApplicationBuilder boots skip spring-test's context-load lock; if one is the JVM's first start, a
// concurrent Logback configuration throws ConcurrentModificationException.
@Isolated
class AutoSecuredDashboardIT {

    /** A resource-handler path, not a redirect: the one place an authenticated GET here answers 200 rather than 302. */
    private static final String DASHBOARD_ASSET = "/peekaboot/ui/dashboard/main.js";

    /** Same endpoint {@code SecuredPeekabootIT} uses, kept identical so the two ITs are not read as testing different APIs. */
    private static final String INSIGHTS_API = "/peekaboot/api/actuator/all/insights";

    @TempDir
    static Path credentialsDir;

    @LocalServerPort
    private int port;

    @Autowired
    private DashboardCredentials credentials;

    @DynamicPropertySource
    static void credentialsFile(DynamicPropertyRegistry registry) {
        registry.add(
                "peekaboot.security.credentials-file",
                () -> credentialsDir.resolve("security.properties").toString());
    }

    @Test
    void theDashboardEntryPointRejectsAnAnonymousRequest() {
        assertThat(api().statusOf("/peekaboot/")).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void theRefusalCarriesABasicAuthChallenge() {
        String challenge = api().headersOf("/peekaboot/").getFirst("WWW-Authenticate");

        assertThat(challenge).startsWith("Basic realm=\"Peekaboot\"");
    }

    @Test
    void theRefusalCarriesAProblemBody() {
        JsonNode problem = api().restClient()
                .get()
                .uri(INSIGHTS_API)
                .accept(MediaType.APPLICATION_JSON)
                .exchange((request, response) -> {
                    assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
                    return PeekabootApi.readJson(new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8));
                });

        assertThat(problem.path("status").asInt()).isEqualTo(401);
        assertThat(problem.path("detail").asString("")).contains("HTTP Basic");
    }

    /** The guard refuses before the API's header interceptor runs, so these come from the guard itself. */
    @Test
    void theRefusalIsNeitherStoredNorSniffed() {
        HttpHeaders headers = api().headersOf(INSIGHTS_API);

        assertThat(headers.getCacheControl()).isEqualTo("no-store");
        assertThat(headers.getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    /** A challenge here would scope the browser's sign-in to the parent path, so the bare path only redirects. */
    @Test
    void theBareDashboardPathRedirectsToTheSignInPath() {
        HttpHeaders headers = api().headersOf("/peekaboot");

        assertThat(api().statusOf("/peekaboot")).isEqualTo(HttpStatus.FOUND);
        assertThat(headers.getLocation()).hasPath("/peekaboot/");
        assertThat(headers.getFirst("WWW-Authenticate")).isNull();
    }

    @Test
    void aPageLoadIsSentToTheSignInPathAndBack() {
        PeekabootApi navigating = api().withHeader("Sec-Fetch-Mode", "navigate");
        String page = "/peekaboot/ui/dashboard/index.html?a=1";

        HttpHeaders sentToSignIn = navigating.headersOf(page);
        PeekabootApi signedIn = navigating.withBasicAuth(credentials.username(), credentials.plaintext());
        HttpHeaders sentBack = signedIn.headersOf(sentToSignIn.getLocation());

        assertThat(navigating.statusOf(page)).isEqualTo(HttpStatus.FOUND);
        assertThat(sentToSignIn.getFirst(HttpHeaders.LOCATION))
                .isEqualTo("/peekaboot/?to=%2Fpeekaboot%2Fui%2Fdashboard%2Findex.html%3Fa%3D1");
        assertThat(sentToSignIn.getFirst("WWW-Authenticate")).isNull();
        assertThat(sentBack.getFirst(HttpHeaders.LOCATION)).isEqualTo(page);
    }

    /** A challenge on a script or stylesheet would raise a browser credential dialog for each one. */
    @Test
    void aSubresourceIsRefusedWithoutAChallenge() {
        PeekabootApi subresource = api().withHeader("Sec-Fetch-Mode", "no-cors");
        String toolbarScript = "/peekaboot/ui/toolbar/toolbar.js";

        assertThat(subresource.statusOf(toolbarScript)).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(subresource.headersOf(toolbarScript).getFirst("WWW-Authenticate"))
                .isNull();
    }

    /** The document and the index sit at /peekaboot/api, so the guard challenges them like every endpoint. */
    @ParameterizedTest
    @ValueSource(strings = {"/peekaboot/api/openapi.json", "/peekaboot/api"})
    void theApiDescriptionRejectsAnAnonymousRequest(String path) {
        assertThat(api().statusOf(path)).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void theHealthReportAnswersWithTheGuardsCredentialsAndIsNeverStored() {
        PeekabootApi signedIn = api().withBasicAuth(credentials.username(), credentials.plaintext());

        assertThat(api().statusOf("/peekaboot/api/health")).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(signedIn.statusOf("/peekaboot/api/health")).isEqualTo(HttpStatus.OK);
        assertThat(signedIn.headersOf("/peekaboot/api/health").getCacheControl())
                .isEqualTo("no-store");
    }

    /** The guard's refusal is the 401 the document describes. */
    @Test
    void theRefusalIsTheUnauthorizedTheDocumentDescribes() {
        ApiContract contract =
                ApiContract.servedBy(api().withBasicAuth(credentials.username(), credentials.plaintext()));

        ApiContract.Exchange refusal = ApiContract.exchange(api(), "/peekaboot/api/traces");

        assertThat(refusal.status()).isEqualTo(401);
        contract.assertMatches("/peekaboot/api/traces", refusal);
    }

    @Test
    void theInsightsApiRejectsAnAnonymousRequest() {
        assertThat(api().statusOf(INSIGHTS_API)).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void challengesARequestForwardedIntoTheDashboard() {
        assertThat(api().statusOf(DashboardForwardController.PATH)).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    /** An include ignores the guard's 401, so what proves the guard ran is that the dashboard wrote nothing. */
    @Test
    void challengesAnIncludeIntoTheDashboard() {
        assertThat(api().get(DashboardIncludeController.PATH))
                .isEqualTo(DashboardIncludeController.BEFORE + DashboardIncludeController.AFTER);
    }

    @Test
    void challengesAnAsyncDispatchIntoTheDashboard() {
        assertThat(api().statusOf(DashboardAsyncDispatchController.PATH)).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void servesTheDashboardWithTheGeneratedCredentials() {
        assertThat(api().withBasicAuth(credentials.username(), credentials.plaintext())
                        .statusOf(DASHBOARD_ASSET))
                .isEqualTo(HttpStatus.OK);
    }

    /** The right password after the two shows the guard was still checking and not refusing everyone. */
    @Test
    void rejectsAWrongPasswordEveryTime() {
        PeekabootApi wrong = api().withBasicAuth(credentials.username(), "wrong");

        assertThat(wrong.statusOf(INSIGHTS_API)).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(wrong.statusOf(INSIGHTS_API)).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(api().withBasicAuth(credentials.username(), credentials.plaintext())
                        .statusOf(INSIGHTS_API))
                .isEqualTo(HttpStatus.OK);
    }

    /** The application's own path stays reachable: the guard names only {@code /peekaboot/**}. */
    @Test
    void theApplicationsOwnPathsStayAnonymouslyReachable() {
        assertThat(api().statusOf("/persons")).isEqualTo(HttpStatus.OK);
    }

    @Test
    void persistsOnlyAHashOfTheGeneratedPassword() throws Exception {
        String content = Files.readString(credentialsDir.resolve("security.properties"));

        assertThat(content).contains("pbkdf2-sha256$").doesNotContain(credentials.plaintext());
    }

    /** The search term is the banner's title and never the password, so an echoed query decides nothing. */
    @Test
    void theGeneratedPasswordNeverReachesTheLogApi() {
        String found = api().withBasicAuth(credentials.username(), credentials.plaintext())
                .get("/peekaboot/api/logs?q=Peekaboot Security");

        assertThat(found).doesNotContain(credentials.plaintext());
    }

    /**
     * The central promise: a password generated on one run still opens the dashboard on a
     * genuinely new one. Boots two full applications in sequence against the same credentials
     * file, closing the first before the second starts, and carries only the plaintext password
     * across - everything else is read back from the second application's own context.
     */
    @Test
    void theGeneratedPasswordSurvivesARestart(@TempDir Path restartDir) {
        Path restartCredentialsFile = restartDir.resolve("security.properties");
        String username;
        String password;

        try (ConfigurableApplicationContext firstRun = boot(restartCredentialsFile)) {
            DashboardCredentials firstCredentials = firstRun.getBean(DashboardCredentials.class);
            assertThat(firstCredentials.origin()).isEqualTo(DashboardCredentials.Origin.GENERATED);
            username = firstCredentials.username();
            password = firstCredentials.plaintext();
        }

        try (ConfigurableApplicationContext secondRun = boot(restartCredentialsFile)) {
            DashboardCredentials secondCredentials = secondRun.getBean(DashboardCredentials.class);
            assertThat(secondCredentials.origin()).isEqualTo(DashboardCredentials.Origin.LOADED);
            assertThat(secondCredentials.username()).isEqualTo(username);
            assertThat(secondCredentials.plaintext()).isNull();

            assertThat(apiOf(secondRun).withBasicAuth(username, password).statusOf(DASHBOARD_ASSET))
                    .isEqualTo(HttpStatus.OK);
        }
    }

    /** spring.mvc.servlet.path moves the dashboard under the DispatcherServlet's prefix; the guard moves with it. */
    @Test
    void challengesTheDashboardUnderTheServletPath(@TempDir Path dir) {
        try (ConfigurableApplicationContext app =
                boot(dir.resolve("security.properties"), "--spring.mvc.servlet.path=/app")) {
            DashboardCredentials appCredentials = app.getBean(DashboardCredentials.class);
            PeekabootApi appApi = apiOf(app);

            assertThat(appApi.statusOf("/app" + INSIGHTS_API)).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(appApi.withBasicAuth(appCredentials.username(), appCredentials.plaintext())
                            .statusOf("/app" + INSIGHTS_API))
                    .isEqualTo(HttpStatus.OK);
        }
    }

    /**
     * The rest of the dashboard moves with it: the entry redirect lands under the prefix, the
     * toolbar leaves the dashboard's own pages alone and loads from where the dashboard now is, and
     * the API's document and index name the prefix.
     */
    @Test
    void servesTheDashboardAndToolbarUnderTheServletPath(@TempDir Path dir) {
        try (ConfigurableApplicationContext app = boot(
                dir.resolve("security.properties"),
                "--spring.mvc.servlet.path=/app",
                "--peekaboot.dev-toolbar.enabled=true")) {
            DashboardCredentials appCredentials = app.getBean(DashboardCredentials.class);
            PeekabootApi anonymous = apiOf(app);
            PeekabootApi signedIn = anonymous.withBasicAuth(appCredentials.username(), appCredentials.plaintext());

            assertThat(redirectTarget(signedIn, "/app/peekaboot/")).isEqualTo("/app/peekaboot/ui/dashboard/index.html");
            assertThat(redirectTarget(signedIn, "/app/peekaboot")).isEqualTo("/app/peekaboot/");
            assertThat(signedIn.get("/app/peekaboot/ui/dashboard/index.html")).doesNotContain("peekaboot-toolbar-data");
            assertThat(anonymous.get("/app/persons")).contains("src=\"/app/peekaboot/ui/toolbar/toolbar.js\"");
            assertThat(signedIn.getJson("/app/peekaboot/api/openapi.json")
                            .path("servers")
                            .path(0)
                            .path("url")
                            .asString())
                    .isEqualTo("/app");
            assertThat(signedIn.getJson("/app/peekaboot/api").path("openapi").asString())
                    .isEqualTo("/app/peekaboot/api/openapi.json");
        }
    }

    /** The sign-in redirects name the whole prefix a request was served under, context path and servlet path alike. */
    @Test
    void sendsPageLoadsAndTheBarePathToTheSignInPathUnderTheContextAndServletPath(@TempDir Path dir) {
        try (ConfigurableApplicationContext app = boot(
                dir.resolve("security.properties"),
                "--server.servlet.context-path=/ctx",
                "--spring.mvc.servlet.path=/app")) {
            PeekabootApi navigating = apiOf(app).withHeader("Sec-Fetch-Mode", "navigate");

            assertThat(navigating
                            .headersOf("/ctx/app/peekaboot/ui/dashboard/index.html?a=1")
                            .getFirst(HttpHeaders.LOCATION))
                    .isEqualTo("/ctx/app/peekaboot/"
                            + "?to=%2Fctx%2Fapp%2Fpeekaboot%2Fui%2Fdashboard%2Findex.html%3Fa%3D1");
            assertThat(navigating.headersOf("/ctx/app/peekaboot").getFirst(HttpHeaders.LOCATION))
                    .isEqualTo("/ctx/app/peekaboot/");
        }
    }

    /** The browser never sends the guard's credentials with an app page, so nobody gets inline detail there. */
    @Test
    void theErrorPageWithholdsExceptionDetailBehindTheGuard(@TempDir Path dir) {
        try (ConfigurableApplicationContext app =
                boot(dir.resolve("security.properties"), "--peekaboot.error-page.enabled=true")) {
            DashboardCredentials appCredentials = app.getBean(DashboardCredentials.class);
            PeekabootApi anonymous = apiOf(app);
            PeekabootApi signedIn = anonymous.withBasicAuth(appCredentials.username(), appCredentials.plaintext());

            for (PeekabootApi visitor : new PeekabootApi[] {anonymous, signedIn}) {
                assertThat(errorPageOf(visitor, "/boom"))
                        .contains("pk-error")
                        .doesNotContain("IllegalStateException", "order reconciliation gateway is unreachable");
            }
        }
    }

    /** The body a browser gets for a failing page, whatever the status. */
    private static String errorPageOf(PeekabootApi api, String path) {
        return api.restClient()
                .get()
                .uri(path)
                .accept(MediaType.TEXT_HTML)
                .exchange((request, response) -> StreamUtils.copyToString(response.getBody(), StandardCharsets.UTF_8));
    }

    /** Where a browser following the redirect from {@code entry} lands, relative or absolute as the server wrote it. */
    private static String redirectTarget(PeekabootApi api, String entry) {
        String location = api.headersOf(entry).getFirst(HttpHeaders.LOCATION);
        assertThat(location).as("redirect from " + entry).isNotNull();
        return URI.create("http://localhost" + entry).resolve(location).getPath();
    }

    private static ConfigurableApplicationContext boot(Path credentialsFile, String... extraArgs) {
        String[] args = Stream.concat(
                        Stream.of("--server.port=0", "--peekaboot.security.credentials-file=" + credentialsFile),
                        Stream.of(extraArgs))
                .toArray(String[]::new);
        return new SpringApplicationBuilder(TestingApp.class)
                .profiles("auto-security")
                .run(args);
    }

    private PeekabootApi api() {
        return new PeekabootApi(port);
    }

    private static PeekabootApi apiOf(ConfigurableApplicationContext app) {
        return new PeekabootApi(
                ((WebServerApplicationContext) app).getWebServer().getPort());
    }
}

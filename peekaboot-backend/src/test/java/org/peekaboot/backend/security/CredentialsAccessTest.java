package org.peekaboot.backend.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.Latches.awaitQuietly;
import static org.peekaboot.backend.testsupport.Requests.get;
import static org.peekaboot.backend.testsupport.Requests.request;

import ch.qos.logback.classic.Level;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.config.PeekabootProperties;
import org.peekaboot.backend.testsupport.Credentials;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class CredentialsAccessTest {

    private static final String REALM = "Basic realm=\"Peekaboot\", charset=\"UTF-8\"";
    private static final String PAGE = "/peekaboot/ui/dashboard/index.html";

    /** Behind {@code server.servlet.context-path=/ctx} and {@code spring.mvc.servlet.path=/app}. */
    private static final CredentialsAccess MOVED = new CredentialsAccess(
            Credentials.loaded("s3cret"), new CredentialCache(), new PeekabootPaths("/actuator", "/ctx", "/app"));

    private final CredentialsAccess guard =
            new CredentialsAccess(Credentials.loaded("s3cret"), new CredentialCache(), PeekabootPaths.defaults());
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void releaseTheHeldCheck() {
        release.countDown();
    }

    @Test
    void aWrongPasswordBeyondTheCapIsChallengedUnchecked() throws Exception {
        var gate = new DerivationGate(1);
        hold(gate);
        var access = new CredentialsAccess(
                Credentials.loaded("s3cret"), new CredentialCache(), gate, PeekabootPaths.defaults());

        try (LogCapture logs = LogCapture.attach(DashboardAuthenticationFilter.class, Level.WARN)) {
            assertThat(statusFor(access, "wrong")).isEqualTo(401);
            assertThat(statusFor(access, "wrong again")).isEqualTo(401);

            assertThat(logs.appender().list).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .isEqualTo("Peekaboot refused a sign-in unchecked because 1 password checks were already"
                                + " running. It logs this once.");
            });
        }
    }

    /** Each takes one of the gate's slots, and one waits inside its slot for the other's derivation of the hash. */
    @Test
    void twoFirstSignInsWithDifferentPasswordsEachGetTheirOwnAnswer() throws Exception {
        var security = new PeekabootProperties.Security();
        security.setPassword("s3cret");
        var credentials = new DashboardCredentialsResolver(security, CredentialsFile.unpersisted(), "orders").resolve();
        var access = new CredentialsAccess(credentials, new CredentialCache(), PeekabootPaths.defaults());
        var start = new CountDownLatch(1);

        try (LogCapture logs = LogCapture.attach(DashboardAuthenticationFilter.class, Level.WARN)) {
            var right = signInOnItsOwnThread(access, "s3cret", start);
            var wrong = signInOnItsOwnThread(access, "wrong", start);
            start.countDown();

            assertThat(right.get(10, TimeUnit.SECONDS).admitted()).isTrue();
            var refused = wrong.get(10, TimeUnit.SECONDS);
            assertThat(refused.admitted()).isFalse();
            assertThat(refused.status()).isEqualTo(401);
            assertThat(logs.appender().list).isEmpty();
        }
    }

    @Test
    void stripsControlCharactersFromTheUsernameItLogs() throws Exception {
        assertThat(lineLoggedFor("orders\r\nINFO forged\u001b[31m"))
                .isEqualTo("Rejected credentials for /peekaboot/api/insights - presented username was"
                        + " orders??INFO forged?[31m");
    }

    @Test
    void stripsTheControlCharactersBeyondAsciiToo() throws Exception {
        assertThat(lineLoggedFor("orders\u0085INFO forged\u009b31m"))
                .isEqualTo("Rejected credentials for /peekaboot/api/insights - presented username was"
                        + " orders?INFO forged?31m");
    }

    @Test
    void redirectsTheBarePathToTheSlashedOne() throws Exception {
        var anonymous = answerTo(guard, get("/peekaboot"));
        assertThat(anonymous.getStatus()).isEqualTo(302);
        assertThat(anonymous.getHeader("Location")).isEqualTo("/peekaboot/");
        assertThat(anonymous.getHeader("WWW-Authenticate")).isNull();
        assertThat(anonymous.getContentAsByteArray()).isEmpty();
        assertThat(anonymous.getHeader("Cache-Control")).isEqualTo("no-store");

        var signedIn = get("/peekaboot");
        signedIn.addHeader("Authorization", basic("s3cret"));
        var response = new MockHttpServletResponse();
        assertThat(guard.admit(signedIn, response)).isFalse();
        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getHeader("Location")).isEqualTo("/peekaboot/");
    }

    @Test
    void treatsAHeadLikeAGet() throws Exception {
        var bare = answerTo(guard, navigate("HEAD", "/peekaboot"));
        assertThat(bare.getStatus()).isEqualTo(302);
        assertThat(bare.getHeader("Location")).isEqualTo("/peekaboot/");

        var page = answerTo(guard, navigate("HEAD", PAGE));
        assertThat(page.getStatus()).isEqualTo(302);
        assertThat(page.getHeader("WWW-Authenticate")).isNull();
    }

    @Test
    void refusesANonGetBarePathWithoutAChallenge() throws Exception {
        var response = answerTo(guard, navigate("POST", "/peekaboot"));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isNull();
        assertThat(response.getHeader("Location")).isNull();
    }

    @Test
    void challengesTheSignInPath() throws Exception {
        var response = answerTo(guard, navigate("GET", "/peekaboot/"));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo(REALM);
    }

    @Test
    void sendsAPageLoadToTheSignInPath() throws Exception {
        var response = answerTo(guard, navigate("GET", PAGE));

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getHeader("Location"))
                .isEqualTo("/peekaboot/?to=%2Fpeekaboot%2Fui%2Fdashboard%2Findex.html");
        assertThat(response.getHeader("WWW-Authenticate")).isNull();
        assertThat(response.getContentAsByteArray()).isEmpty();
    }

    @Test
    void carriesTheQueryInTheReturnPath() throws Exception {
        var request = navigate("GET", PAGE);
        request.setQueryString("a=1&b=2");

        var location = answerTo(guard, request).getHeader("Location");

        assertThat(location).startsWith("/peekaboot/?to=");
        assertThat(URLDecoder.decode(location.substring("/peekaboot/?to=".length()), StandardCharsets.UTF_8))
                .isEqualTo(PAGE + "?a=1&b=2");
    }

    @Test
    void returnsToTheTargetAfterSignIn() throws Exception {
        var request = signedIn("GET", "/peekaboot/");
        request.setParameter("to", PAGE + "?a=1");
        var response = new MockHttpServletResponse();

        assertThat(guard.admit(request, response)).isFalse();
        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getHeader("Location")).isEqualTo(PAGE + "?a=1");
    }

    @Test
    void aReturnPathOutsideTheBaseFallsBackToTheDashboard() throws Exception {
        var request = signedIn("GET", "/peekaboot/");
        request.setParameter("to", "/api/peekaboot/api/traces");
        var response = new MockHttpServletResponse();

        assertThat(guard.admit(request, response)).isTrue();
        assertThat(response.getHeader("Location")).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"no-cors", "cors", "same-origin"})
    void refusesASubresourceWithoutAChallenge(String mode) throws Exception {
        var request = get("/peekaboot/ui/toolbar/toolbar.js");
        request.addHeader("Sec-Fetch-Mode", mode);

        var response = answerTo(guard, request);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isNull();
        assertThat(response.getContentType()).isEqualTo("application/problem+json");
        assertThat(response.getContentAsString())
                .contains("\"status\":401")
                .contains("Peekaboot's dashboard and API need Peekaboot's own credentials, sent with HTTP Basic.");
    }

    @Test
    void challengesWithoutFetchMetadata() throws Exception {
        var response = answerTo(guard, get("/peekaboot/api/traces"));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo(REALM);
    }

    /** A redirect would turn it into a GET, and a challenge at its URL could scope a sign-in above the base. */
    @Test
    void refusesANavigatingPostWithoutAChallenge() throws Exception {
        var response = answerTo(guard, navigate("POST", "/peekaboot/api/x"));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isNull();
        assertThat(response.getHeader("Location")).isNull();
        assertThat(response.getContentType()).isEqualTo("application/problem+json");
    }

    @Test
    void wrongCredentialsAreTreatedAsNone() throws Exception {
        var request = navigate("GET", PAGE);
        request.addHeader("Authorization", basic("wrong"));

        var response = answerTo(guard, request);

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getHeader("Location"))
                .isEqualTo("/peekaboot/?to=%2Fpeekaboot%2Fui%2Fdashboard%2Findex.html");
    }

    @Test
    void redirectsUnderContextPathAndServletPrefix() throws Exception {
        var page = moved("GET", "/ctx/app/peekaboot/ui/dashboard/index.html", "/peekaboot/ui/dashboard/index.html");
        page.addHeader("Sec-Fetch-Mode", "navigate");
        assertThat(answerTo(MOVED, page).getHeader("Location"))
                .startsWith("/ctx/app/peekaboot/?to=%2Fctx%2Fapp%2Fpeekaboot%2Fui");

        var bare = moved("GET", "/ctx/app/peekaboot", "/peekaboot");
        assertThat(answerTo(MOVED, bare).getHeader("Location")).isEqualTo("/ctx/app/peekaboot/");
    }

    /** Tomcat maps both spellings to the bare path, so a challenge there would scope the sign-in to /ctx/app/. */
    @ParameterizedTest
    @ValueSource(strings = {"/ctx/app/peekaboot;x", "/ctx/app/peek%61boot"})
    void refusesANavigatingPostToAnotherSpellingOfTheBarePathWithoutAChallenge(String rawUri) throws Exception {
        var request = moved("POST", rawUri, "/peekaboot");
        request.addHeader("Sec-Fetch-Mode", "navigate");

        var response = answerTo(MOVED, request);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isNull();
        assertThat(response.getHeader("Location")).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void redirectsAnotherSpellingOfTheBarePathLikeTheBarePath(boolean navigating) throws Exception {
        var request = moved("GET", "/ctx/app/peekaboot;x", "/peekaboot");
        if (navigating) {
            request.addHeader("Sec-Fetch-Mode", "navigate");
        }

        var response = answerTo(MOVED, request);

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getHeader("Location")).isEqualTo("/ctx/app/peekaboot/");
        assertThat(response.getHeader("WWW-Authenticate")).isNull();
    }

    /** The browser sends the guard's credentials only under the dashboard, so no app page can tell who is looking. */
    @Test
    void withholdsExceptionDetailFromEveryRequest() {
        assertThat(guard.permitsExceptionDetail(navigate("GET", "/boom"))).isFalse();
        assertThat(guard.permitsExceptionDetail(signedIn("GET", "/boom"))).isFalse();
        assertThat(guard.permitsDebugDetail(navigate("GET", "/boom"))).isTrue();
        assertThat(guard.permitsDebugDetail(signedIn("GET", "/boom"))).isTrue();
    }

    private static MockHttpServletRequest navigate(String method, String path) {
        var request = request(method, path);
        request.addHeader("Sec-Fetch-Mode", "navigate");
        return request;
    }

    /** A request under {@link #MOVED}'s paths, its raw URI as the client spelled it and its path info as Tomcat mapped it. */
    private static MockHttpServletRequest moved(String method, String rawUri, String pathInfo) {
        var request = new MockHttpServletRequest(method, rawUri);
        request.setContextPath("/ctx");
        request.setServletPath("/app");
        request.setPathInfo(pathInfo);
        return request;
    }

    private static MockHttpServletRequest signedIn(String method, String path) {
        var request = navigate(method, path);
        request.addHeader("Authorization", basic("s3cret"));
        return request;
    }

    private static String basic(String password) {
        return "Basic "
                + Base64.getEncoder().encodeToString(("orders-admin:" + password).getBytes(StandardCharsets.UTF_8));
    }

    private static MockHttpServletResponse answerTo(CredentialsAccess access, MockHttpServletRequest request)
            throws IOException {
        var response = new MockHttpServletResponse();
        assertThat(access.admit(request, response)).isFalse();
        return response;
    }

    /** Takes the gate's one slot with a check that is inside its derivation when this returns. */
    private void hold(DerivationGate gate) {
        var entered = new CountDownLatch(1);
        Thread.ofPlatform()
                .start(() -> gate.check("held", () -> {
                    entered.countDown();
                    awaitQuietly(release);
                    return false;
                }));
        awaitQuietly(entered);
    }

    /** An API sign-in with {@code password} on its own platform thread, started once {@code start} opens. */
    private static FutureTask<SignIn> signInOnItsOwnThread(
            CredentialsAccess access, String password, CountDownLatch start) {
        var signIn = new FutureTask<>(() -> {
            var request = get("/peekaboot/api/insights");
            request.addHeader("Authorization", basic(password));
            var response = new MockHttpServletResponse();
            awaitQuietly(start);
            boolean admitted = access.admit(request, response);
            return new SignIn(admitted, response.getStatus());
        });
        Thread.ofPlatform().start(signIn);
        return signIn;
    }

    private record SignIn(boolean admitted, int status) {}

    private static int statusFor(CredentialsAccess access, String password) throws IOException {
        return statusFor(access, "orders-admin", password);
    }

    private static int statusFor(CredentialsAccess access, String username, String password) throws IOException {
        var request = get("/peekaboot/api/insights");
        request.addHeader(
                "Authorization",
                "Basic "
                        + Base64.getEncoder()
                                .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8)));
        var response = new MockHttpServletResponse();

        assertThat(access.admit(request, response)).isFalse();
        return response.getStatus();
    }

    /** The one DEBUG line the guard writes for a sign-in under a username that is not Peekaboot's. */
    private static String lineLoggedFor(String username) throws IOException {
        var access =
                new CredentialsAccess(Credentials.loaded("s3cret"), new CredentialCache(), PeekabootPaths.defaults());

        try (LogCapture logs = LogCapture.attach(DashboardAuthenticationFilter.class, Level.DEBUG)) {
            assertThat(statusFor(access, username, "s3cret")).isEqualTo(401);

            assertThat(logs.appender().list)
                    .singleElement()
                    .satisfies(event -> assertThat(event.getLevel()).isEqualTo(Level.DEBUG));
            return logs.appender().list.getFirst().getFormattedMessage();
        }
    }
}

package org.peekaboot.backend.sqlstudio.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.problem.Problem;
import org.springframework.mock.web.MockHttpServletRequest;

class OwnPageOnlyTest {

    private final OwnPageOnly ownPageOnly = new OwnPageOnly(PeekabootPaths.defaults());

    @Test
    void admitsAPostOfTheDashboardsOwnPage() {
        assertThat(admits(fromTheDashboard("POST"))).isTrue();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "0", "true"})
    void refusesARequestWithoutTheHeader(@Nullable String value) {
        for (String method : new String[] {"GET", "POST"}) {
            MockHttpServletRequest request = fromTheDashboard(method);
            request.removeHeader(OwnPageOnly.HEADER);
            if (value != null) {
                request.addHeader(OwnPageOnly.HEADER, value);
            }

            assertThat(admits(request)).as(method).isFalse();
        }
    }

    /** {@code same-site} is another port of this machine, {@code none} a typed address, and an Origin does not outweigh it. */
    @ParameterizedTest
    @ValueSource(strings = {"same-site", "cross-site", "none", "Same-Origin", ""})
    void refusesWhatTheBrowserDoesNotCallSameOrigin(String site) {
        for (String method : new String[] {"GET", "POST"}) {
            MockHttpServletRequest request = request(method, site, "http://example.com", "example.com");

            assertThat(admits(request)).as(method).isFalse();
        }
    }

    /** A proxy that ends TLS leaves the scheme of the request received at http. */
    @ParameterizedTest
    @CsvSource({
        "http://example.com,        example.com",
        "http://example.com,        example.com:80",
        "http://example.com:80,     example.com",
        "https://example.com,       example.com",
        "https://example.com,       example.com:443",
        "http://example.com:8080,   example.com:8080",
        "http://Example.com:8080,   example.COM:8080",
        "http://[2001:db8::1]:8080, [2001:db8::1]:8080",
        "http://[2001:db8::1],      [2001:db8::1]:80",
        "http://my_host:8080,       my_host:8080"
    })
    void withoutTheBrowsersWordAPostNeedsAnOriginThatMatchesTheHost(String origin, String host) {
        assertThat(admits(request("POST", null, origin, host))).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "http://example.com,       example.com:8080",
        "http://example.com:3000,  example.com:8080",
        "https://example.com,      example.com:80",
        "http://example.com,       example.com:443",
        "http://evil.com,          example.com",
        "http://example.com.evil,  example.com",
        "http://evil-example.com,  example.com",
        "ftp://example.com,        example.com",
        "null,                     example.com",
        "null,                     null",
        "example.com,              example.com",
        "http://,                  ''",
        "'',                       ''"
    })
    void refusesAnotherOrigin(String origin, String host) {
        for (String method : new String[] {"GET", "POST"}) {
            boolean emptyAuthority = host.isEmpty();
            MockHttpServletRequest request = request(method, null, origin, emptyAuthority ? null : host);

            assertThat(admits(request)).as(method).isFalse();
        }
    }

    /** Browsers send none with a GET of the same origin, and leave out Sec-Fetch-Site on plain HTTP. */
    @Test
    void onlyAGetPassesWithoutAnyOrigin() {
        assertThat(admits(request("GET", null, null, "example.com"))).isTrue();
        assertThat(admits(request("POST", null, null, "example.com"))).isFalse();
    }

    /** Whatever guards the dashboard's path, the application's own security for one, may not guard another. */
    @ParameterizedTest
    @ValueSource(strings = {"/v2", "/peekaboot-old", "/orders/peekaboot"})
    void refusesEveryPathThatIsNotBelowPeekabootsOwn(String prefix) {
        for (String method : new String[] {"GET", "POST"}) {
            MockHttpServletRequest request = fromTheDashboard(method);
            request.setServletPath(prefix + SqlStudioController.PATH + "/run");

            assertThat(admits(request)).as(method).isFalse();
        }
    }

    @Test
    void followsTheDispatcherServletsPrefix() {
        MockHttpServletRequest request = fromTheDashboard("POST");
        request.setServletPath("/app");
        request.setPathInfo(SqlStudioController.PATH + "/run");

        assertThat(new OwnPageOnly(new PeekabootPaths("/actuator", "", "/app")).refusalOf(request))
                .isNull();
        assertThat(admits(request)).isFalse();
    }

    @Test
    void theRefusalSaysWhoRefused() {
        assertThat(ownPageOnly.refusalOf(request("POST", "cross-site", null, "example.com")))
                .isEqualTo(SqlStudioProblem.NOT_FROM_THE_DASHBOARD);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(
            strings = {
                "text/plain",
                "application/x-www-form-urlencoded",
                "application/xml",
                "application/vnd.x+json",
                "json"
            })
    void refusesABodyThatIsNotJson(@Nullable String contentType) {
        MockHttpServletRequest request = fromTheDashboard("POST");
        request.setContentType(contentType);

        assertThat(ownPageOnly.refusalOf(request)).extracting(Problem::status).isEqualTo(415);
    }

    private boolean admits(MockHttpServletRequest request) {
        return ownPageOnly.refusalOf(request) == null;
    }

    private static MockHttpServletRequest fromTheDashboard(String method) {
        return request(method, "same-origin", null, "example.com");
    }

    private static MockHttpServletRequest request(
            String method, @Nullable String site, @Nullable String origin, @Nullable String host) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, SqlStudioController.PATH + "/run");
        request.setServletPath(SqlStudioController.PATH + "/run");
        request.addHeader(OwnPageOnly.HEADER, "1");
        request.setContentType("application/json;charset=UTF-8");
        addIfGiven(request, "Sec-Fetch-Site", site);
        addIfGiven(request, "Origin", origin);
        addIfGiven(request, "Host", host);
        return request;
    }

    private static void addIfGiven(MockHttpServletRequest request, String header, @Nullable String value) {
        if (value != null) {
            request.addHeader(header, value);
        }
    }
}

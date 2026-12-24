package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.testingapp.integration.SqlStudioApi.ok;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.CsrfConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

/**
 * SQL Studio behind an application's own CSRF protection, which it passes with the application's own token and never
 * loosens. One application holds a chain for each way to keep that token, and a header picks the chain.
 */
@SpringBootTest(
        classes = {TestingApp.class, SqlStudioSpringSecurityIT.Chains.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "peekaboot.sql-studio.enabled=true",
            // or Boot generates one and logs it
            "spring.security.user.password=unused"
        })
@ActiveProfiles("security")
class SqlStudioSpringSecurityIT {

    private static final String CHAIN = "X-Test-Chain";

    enum TokenKept {
        IN_THE_SESSION,
        IN_A_COOKIE,
        FOR_A_SINGLE_PAGE_APPLICATION
    }

    @LocalServerPort
    private int port;

    @ParameterizedTest
    @EnumSource
    void aPostPassesOnlyWithTheApplicationsToken(TokenKept kept) {
        SqlStudioApi studio = new SqlStudioApi(behind(kept));

        assertThat(studio.run("dataSource", "select 1", false).getStatusCode().value())
                .isEqualTo(403);

        ResponseEntity<String> csrf = studio.get("/csrf");
        JsonNode token = ok(csrf);
        List<String> cookies = cookies(csrf);
        // Spring Security's own rule for a single page application: the cookie's value, not the masked token
        String value = kept == TokenKept.FOR_A_SINGLE_PAGE_APPLICATION
                ? valueOf("XSRF-TOKEN", cookies)
                : token.path("token").asString();
        SqlStudioApi withToken = studio.withHeader(HttpHeaders.COOKIE, String.join("; ", cookies))
                .withHeader(token.path("headerName").asString(), value);

        assertThat(ok(withToken.run("dataSource", "select 1", false))
                        .path("outcome")
                        .asString())
                .isEqualTo("READ");
    }

    @ParameterizedTest
    @EnumSource
    void theApplicationsOwnPostsStayProtected(TokenKept kept) {
        assertThat(behind(kept)
                        .postJson("/api/orders", Map.of())
                        .getStatusCode()
                        .value())
                .isEqualTo(403);
        assertThat(new SqlStudioApi(behind(kept))
                        .withHeader("X-CSRF-TOKEN", "guessed")
                        .run("dataSource", "select 1", false)
                        .getStatusCode()
                        .value())
                .isEqualTo(403);
    }

    /** Reading the token creates a session, which no other route may do to a visitor of the dashboard. */
    @Test
    void onlyTheTokensRouteCreatesASession() {
        SqlStudioApi studio = new SqlStudioApi(behind(TokenKept.IN_THE_SESSION));

        ResponseEntity<String> dataSources = studio.get("/data-sources");
        ok(dataSources);

        assertThat(cookies(dataSources)).isEmpty();
        assertThat(cookies(studio.get("/csrf"))).isNotEmpty();
    }

    private PeekabootApi behind(TokenKept kept) {
        return new PeekabootApi(port).withHeader(CHAIN, kept.name());
    }

    private static List<String> cookies(ResponseEntity<String> answer) {
        return answer.getHeaders().getOrEmpty(HttpHeaders.SET_COOKIE).stream()
                .map(cookie -> cookie.split(";", 2)[0])
                .toList();
    }

    private static String valueOf(String name, List<String> cookies) {
        return cookies.stream()
                .filter(cookie -> cookie.startsWith(name + "="))
                .map(cookie -> cookie.substring(name.length() + 1))
                .findFirst()
                .orElseThrow();
    }

    @Configuration(proxyBeanMethods = false)
    static class Chains {

        @Bean
        SecurityFilterChain sessionChain(HttpSecurity http) throws Exception {
            return chain(http, TokenKept.IN_THE_SESSION, Customizer.withDefaults());
        }

        @Bean
        SecurityFilterChain cookieChain(HttpSecurity http) throws Exception {
            return chain(
                    http, TokenKept.IN_A_COOKIE, csrf -> csrf.csrfTokenRepository(new CookieCsrfTokenRepository()));
        }

        @Bean
        SecurityFilterChain singlePageChain(HttpSecurity http) throws Exception {
            return chain(http, TokenKept.FOR_A_SINGLE_PAGE_APPLICATION, CsrfConfigurer::spa);
        }

        private static SecurityFilterChain chain(
                HttpSecurity http, TokenKept kept, Customizer<CsrfConfigurer<HttpSecurity>> csrf) throws Exception {
            return http.securityMatcher(request -> kept.name().equals(request.getHeader(CHAIN)))
                    .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                    .csrf(csrf)
                    .build();
        }
    }
}

package org.peekaboot.testingapp;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.CsrfConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;

/** An application that lets everyone in and protects its POSTs, with a chain for each way to keep the CSRF token. */
@TestConfiguration(proxyBeanMethods = false)
public class CsrfChains {

    /** The request header that picks the chain, by the name of a {@link TokenKept}. */
    public static final String HEADER = "X-Test-Chain";

    public enum TokenKept {
        IN_THE_SESSION,
        IN_A_COOKIE,
        FOR_A_SINGLE_PAGE_APPLICATION
    }

    @Bean
    SecurityFilterChain sessionChain(HttpSecurity http) throws Exception {
        return chain(http, TokenKept.IN_THE_SESSION, Customizer.withDefaults());
    }

    @Bean
    SecurityFilterChain cookieChain(HttpSecurity http) throws Exception {
        return chain(http, TokenKept.IN_A_COOKIE, csrf -> csrf.csrfTokenRepository(new CookieCsrfTokenRepository()));
    }

    @Bean
    SecurityFilterChain singlePageChain(HttpSecurity http) throws Exception {
        return chain(http, TokenKept.FOR_A_SINGLE_PAGE_APPLICATION, CsrfConfigurer::spa);
    }

    private static SecurityFilterChain chain(
            HttpSecurity http, TokenKept kept, Customizer<CsrfConfigurer<HttpSecurity>> csrf) throws Exception {
        return http.securityMatcher(request -> kept.name().equals(request.getHeader(HEADER)))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .csrf(csrf)
                .build();
    }
}

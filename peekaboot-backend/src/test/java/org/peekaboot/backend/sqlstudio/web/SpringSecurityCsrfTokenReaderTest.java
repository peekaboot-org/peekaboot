package org.peekaboot.backend.sqlstudio.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class SpringSecurityCsrfTokenReaderTest {

    private final CsrfTokenReader reader = new SpringSecurityCsrfTokenReader();
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @BeforeEach
    void serveARequest() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void endTheRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void readsTheTokenSpringSecurityLeftOnTheRequest() {
        request.setAttribute(CsrfToken.class.getName(), new DefaultCsrfToken("X-MY-CSRF", "_csrf", "secret"));

        assertThat(reader.read()).isEqualTo(new CsrfResponse("X-MY-CSRF", new Unlogged<>("secret")));
    }

    @Test
    void thereIsNoneWhereTheApplicationAsksForNone() {
        assertThat(reader.read()).isEqualTo(CsrfResponse.NONE);
    }
}

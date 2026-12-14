package org.peekaboot.autoconfigure.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

/**
 * The servlet container writes the session id into a URL under the configured session cookie
 * name; the engine the toolbar masks with has to learn that name from the running server.
 */
@SpringBootTest(
        classes = TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.servlet.session.cookie.name=PKSESSION")
@ActiveProfiles("integration")
class SessionCookieNameMaskingIT {

    @LocalServerPort
    private int port;

    @Test
    void theToolbarMasksTheConfiguredSessionParameter() {
        String response = new LocalServer(port).html("/test;PKSESSION=abc123");

        assertThat(LocalServer.toolbarData(response).path("path").asString()).isEqualTo("/test;PKSESSION=******");
    }
}

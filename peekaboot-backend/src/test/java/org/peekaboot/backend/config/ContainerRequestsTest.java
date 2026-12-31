package org.peekaboot.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.lang.reflect.Field;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.testsupport.TomcatRequests;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.mock.web.MockHttpServletRequest;

class ContainerRequestsTest {

    private static final Set<String> NOTHING_HIDDEN = Set.of();

    private static final Set<String> FORWARDING_HIDDEN = Set.of("X-Forwarded-For", "Forwarded");

    @BeforeEach
    void warnAgain() {
        ContainerRequests.warnAgain();
    }

    @Test
    void aTomcatRequestTheValveRewroteNamesItsConnection() {
        HttpServletRequest rewritten = TomcatRequests.rewrittenByTheValve("10.0.0.2", "203.0.113.9");

        assertThat(ContainerRequests.peerAddress(rewritten, NOTHING_HIDDEN::contains))
                .isEqualTo("10.0.0.2");
    }

    @Test
    void aWrapperOverATomcatRequestIsLookedThrough() {
        HttpServletRequest wrapped =
                new HttpServletRequestWrapper(TomcatRequests.rewrittenByTheValve("10.0.0.2", "203.0.113.9"));

        assertThat(ContainerRequests.peerAddress(wrapped, NOTHING_HIDDEN::contains))
                .isEqualTo("10.0.0.2");
    }

    @Test
    void anyOtherRequestNamesItsRemoteAddress() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.2");

        assertThat(ContainerRequests.peerAddress(request, NOTHING_HIDDEN::contains))
                .isEqualTo("10.0.0.2");
    }

    /** A facade Tomcat recycled holds no request; reading through it must not throw into the capture. */
    @SuppressWarnings("PMD.AvoidAccessibilityAlteration") // the facade shows its request to no one
    private static HttpServletRequest recycledFacade() throws ReflectiveOperationException {
        HttpServletRequest facade = TomcatRequests.rewrittenByTheValve("10.0.0.2", "203.0.113.9");
        Field request = facade.getClass().getDeclaredField("request");
        request.setAccessible(true);
        request.set(facade, null);
        return facade;
    }

    @Test
    void aRecycledTomcatRequestNamesNoPeer() throws ReflectiveOperationException {
        try (LogCapture log = LogCapture.attach(ContainerRequests.class)) {
            assertThat(ContainerRequests.peerAddress(recycledFacade(), NOTHING_HIDDEN::contains))
                    .isNull();
            assertThat(log.events()).hasSize(1);
        }
    }

    @Test
    void aPeerThatCannotBeReadIsReportedOncePerJvm() throws ReflectiveOperationException {
        try (LogCapture log = LogCapture.attach(ContainerRequests.class)) {
            ContainerRequests.peerAddress(recycledFacade(), NOTHING_HIDDEN::contains);
            ContainerRequests.peerAddress(recycledFacade(), NOTHING_HIDDEN::contains);

            assertThat(log.events()).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .startsWith("Peekaboot: could not read the connection's address from Tomcat's request")
                        .contains("NullPointerException");
            });
        }
    }

    private static MockHttpServletRequest rewrittenByAnotherContainer(String header) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.9");
        request.addHeader(header, "203.0.113.9");
        return request;
    }

    @Test
    void aHiddenForwardingHeaderMayHaveRewrittenAnotherContainersAddressSoNoPeerIsNamed() {
        assertThat(ContainerRequests.peerAddress(
                        rewrittenByAnotherContainer("X-Forwarded-For"), FORWARDING_HIDDEN::contains))
                .isNull();
        assertThat(ContainerRequests.peerAddress(rewrittenByAnotherContainer("Forwarded"), FORWARDING_HIDDEN::contains))
                .isNull();
    }

    @Test
    void aForwardingHeaderMaskingLeavesVisibleLeavesTheAddressAlone() {
        assertThat(ContainerRequests.peerAddress(
                        rewrittenByAnotherContainer("X-Forwarded-For"), NOTHING_HIDDEN::contains))
                .isEqualTo("203.0.113.9");
    }

    @Test
    void aHiddenHeaderTheRequestDoesNotCarryLeavesTheAddressAlone() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.2");

        assertThat(ContainerRequests.peerAddress(request, FORWARDING_HIDDEN::contains))
                .isEqualTo("10.0.0.2");
    }

    @Test
    void aTomcatRequestKeepsItsConnectionWhereTheHeaderIsHidden() {
        HttpServletRequest rewritten = TomcatRequests.rewrittenByTheValve("10.0.0.2", "203.0.113.9");

        assertThat(ContainerRequests.peerAddress(rewritten, FORWARDING_HIDDEN::contains))
                .isEqualTo("10.0.0.2");
    }
}

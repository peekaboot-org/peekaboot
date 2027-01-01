package org.peekaboot.backend.tracing.capture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.Requests.get;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.config.PeekabootProperties;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.testsupport.TomcatRequests;
import org.peekaboot.backend.tracing.event.RequestCompletedEvent;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.ForwardedHeaderFilter;

class RequestDetailsTest {

    private static final String FORWARDED_FOR = "X-Forwarded-For";

    private final RequestDetails details = new RequestDetails(
            new MaskingEngine(), new PeekabootProperties().getMasking().getRequestHeaders());

    private RequestCompletedEvent captured(RequestDetails capture, HttpServletRequest request) {
        return capture.event(new ParameterReads(request), new MockHttpServletResponse(), "t1", 200);
    }

    private static RequestDetails unmaskingForwardedFor() {
        return new RequestDetails(new MaskingEngine(), List.of("X-Real-IP"));
    }

    private static MockHttpServletRequest from(String remoteAddress) {
        MockHttpServletRequest request = get("/persons");
        request.setRemoteAddr(remoteAddress);
        return request;
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "::1", "0:0:0:0:0:0:0:1"})
    void aLoopbackPeerIsRecorded(String peer) {
        assertThat(captured(details, from(peer)).peerAddress()).isIn("127.0.0.1", "0:0:0:0:0:0:0:1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.1.2.3", "172.20.0.5", "192.168.1.9", "fd00::1", "fe80::1"})
    void aPrivatePeerIsRecorded(String peer) {
        assertThat(captured(details, from(peer)).peerAddress())
                .isEqualTo(InetAddress.ofLiteral(peer).getHostAddress());
    }

    @ParameterizedTest
    @ValueSource(strings = {"203.0.113.7", "172.32.0.1", "11.0.0.1", "2001:db8::1", "fe00::1", ""})
    void aPublicPeerIsNotRecorded(String peer) {
        assertThat(captured(details, from(peer)).peerAddress()).isNull();
    }

    private static HttpServletRequest seenByTheAppAfterSpringsFilter(MockHttpServletRequest relayed) throws Exception {
        AtomicReference<HttpServletRequest> seenByTheApp = new AtomicReference<>();
        new ForwardedHeaderFilter(false)
                .doFilter(
                        relayed,
                        new MockHttpServletResponse(),
                        (request, response) -> seenByTheApp.set((HttpServletRequest) request));
        return seenByTheApp.get();
    }

    /** What Spring's filter does: the request answers with the end user's address. Only the connection's is kept. */
    @Test
    void aRemoteAddressRewrittenToAPublicClientIsNotRecorded() throws Exception {
        MockHttpServletRequest relayed = from("10.0.0.2");
        relayed.addHeader(FORWARDED_FOR, "198.51.100.4");
        HttpServletRequest seenByTheApp = seenByTheAppAfterSpringsFilter(relayed);
        assertThat(seenByTheApp.getRemoteAddr()).isEqualTo("198.51.100.4");

        RequestCompletedEvent event = captured(details, seenByTheApp);

        assertThat(event.peerAddress()).isEqualTo("10.0.0.2");
        assertThat(event.forwardedFor()).isEmpty();
    }

    @Test
    void aPrivateClientTheProxyRelaysIsNotRecordedWhileItsHeaderIsMasked() throws Exception {
        MockHttpServletRequest relayed = from("10.0.0.2");
        relayed.addHeader(FORWARDED_FOR, "10.9.9.9");
        HttpServletRequest seenByTheApp = seenByTheAppAfterSpringsFilter(relayed);
        assertThat(seenByTheApp.getRemoteAddr()).isEqualTo("10.9.9.9");

        RequestCompletedEvent event = captured(details, seenByTheApp);

        assertThat(event.peerAddress()).isEqualTo("10.0.0.2");
        assertThat(event.toString()).doesNotContain("10.9.9.9");
    }

    /** Jetty's forwarded customizer answers with the end user's address and leaves the header, so the peer is unknown. */
    @Test
    void aRemoteAddressAnotherContainerRewroteFromAMaskedHeaderIsNotRecorded() {
        MockHttpServletRequest rewritten = from("10.9.9.9");
        rewritten.addHeader(FORWARDED_FOR, "10.9.9.9");

        RequestCompletedEvent event = captured(details, rewritten);

        assertThat(event.peerAddress()).isNull();
        assertThat(event.toString()).doesNotContain("10.9.9.9");
    }

    @Test
    void aRemoteAddressAnotherContainerRewroteFromAVisibleHeaderIsRecordedWithIt() {
        MockHttpServletRequest rewritten = from("10.9.9.9");
        rewritten.addHeader(FORWARDED_FOR, "10.9.9.9");

        assertThat(captured(unmaskingForwardedFor(), rewritten).peerAddress()).isEqualTo("10.9.9.9");
    }

    /** Tomcat's RemoteIpValve rewrites the address in the container itself; the connection's own stays readable. */
    @Test
    void aRequestTomcatsRemoteIpValveRewroteRecordsTheConnectionNotTheClient() {
        HttpServletRequest rewritten = TomcatRequests.rewrittenByTheValve("10.0.0.2", "10.9.9.9");
        assertThat(rewritten.getRemoteAddr()).isEqualTo("10.9.9.9");

        RequestCompletedEvent event = captured(details, rewritten);

        assertThat(event.peerAddress()).isEqualTo("10.0.0.2");
        assertThat(event.toString()).doesNotContain("10.9.9.9");
    }

    /** A scoped IPv6 address carries the scope of this host, an interface number or name, which a trace must not. */
    @Test
    void aScopedLinkLocalAddressIsRecordedWithoutItsScope() {
        MockHttpServletRequest request = from("fe80::1%2");
        request.addHeader(FORWARDED_FOR, "fe80::2%2");

        RequestCompletedEvent event = captured(unmaskingForwardedFor(), request);

        assertThat(event.peerAddress()).isEqualTo("fe80:0:0:0:0:0:0:1");
        assertThat(event.forwardedFor()).containsExactly("fe80:0:0:0:0:0:0:2");
    }

    @Test
    void theForwardedChainStaysOutWhileItsHeaderIsMasked() {
        MockHttpServletRequest request = from("10.0.0.2");
        request.addHeader(FORWARDED_FOR, "198.51.100.4, 10.0.0.2");

        assertThat(captured(details, request).forwardedFor()).isEmpty();
    }

    @Test
    void theForwardedChainIsRecordedWhenUnmasked() {
        MockHttpServletRequest request = from("10.0.0.2");
        request.addHeader(FORWARDED_FOR, "198.51.100.4, 10.0.0.2");

        RequestCompletedEvent event = captured(unmaskingForwardedFor(), request);

        assertThat(event.forwardedFor()).containsExactly("198.51.100.4", "10.0.0.2");
        assertThat(event.peerAddress()).isEqualTo("10.0.0.2");
    }

    @Test
    void aChainEntryThatIsNoAddressIsDropped() {
        MockHttpServletRequest request = from("10.0.0.2");
        request.addHeader(FORWARDED_FOR, "unknown, 10.0.0.2, internal.example");

        assertThat(captured(unmaskingForwardedFor(), request).forwardedFor()).containsExactly("10.0.0.2");
    }

    @Test
    void theChainHeaderIsFoundWhateverItsCase() {
        MockHttpServletRequest request = from("10.0.0.2");
        request.addHeader("x-forwarded-for", "198.51.100.4");

        assertThat(captured(unmaskingForwardedFor(), request).forwardedFor()).containsExactly("198.51.100.4");
    }
}

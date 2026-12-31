package org.peekaboot.backend.dns;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import org.junit.jupiter.api.Test;

class JndiPtrLookupTest {

    @Test
    void ipv4AndIpv6ReverseNamesAreBuiltCorrectly() {
        assertThat(JndiPtrLookup.reverseName(InetAddress.ofLiteral("192.0.2.5")))
                .isEqualTo("5.2.0.192.in-addr.arpa");
        assertThat(JndiPtrLookup.reverseName(InetAddress.ofLiteral("2001:db8::1")))
                .isEqualTo("1.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.8.b.d.0.1.0.0.2.ip6.arpa");
    }

    /** Each byte in decimal, never sign-extended: 200 would read -56 otherwise. */
    @Test
    void highIpv4BytesStayUnsigned() {
        assertThat(JndiPtrLookup.reverseName(InetAddress.ofLiteral("203.0.113.250")))
                .isEqualTo("250.113.0.203.in-addr.arpa");
    }

    /** Both nibbles of every byte, low first, so a byte above 0x7f keeps its hex digits. */
    @Test
    void ipv6NibblesAreLowFirstAndLowerCase() {
        assertThat(JndiPtrLookup.reverseName(InetAddress.ofLiteral("fd00:abcd::ff")))
                .isEqualTo("f.f.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.d.c.b.a.0.0.d.f.ip6.arpa");
    }
}

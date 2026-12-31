package org.peekaboot.backend.domain.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.dns.AddressNames;
import org.peekaboot.backend.dns.AddressNames.Status;
import org.peekaboot.backend.domain.runtime.NetworkAddress.Nic;
import org.peekaboot.backend.domain.runtime.NetworkAddress.Signals;

class NetworkAddressTest {

    private static InetAddress ip(String literal) {
        try {
            return InetAddress.getByName(literal);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException(literal, e);
        }
    }

    private static Signals signals(List<Nic> nics) {
        return new Signals(() -> nics);
    }

    private static NetworkAddress unnamed(String address) {
        return new NetworkAddress(address, null, List.of(), false);
    }

    @Test
    void collectsAddressesFromEveryUpInterfaceInOrder() {
        List<Nic> nics = List.of(
                new Nic(true, List.of(ip("10.1.2.3"))), new Nic(true, List.of(ip("192.168.0.7"), ip("2001:db8::7"))));

        assertThat(NetworkAddress.discover(signals(nics)))
                .containsExactly(
                        unnamed("10.1.2.3"),
                        unnamed("192.168.0.7"),
                        unnamed(ip("2001:db8::7").getHostAddress()));
    }

    @Test
    void skipsLoopbackAndLinkLocalAddresses() {
        List<Nic> nics = List.of(
                new Nic(true, List.of(ip("127.0.0.1"), ip("::1"), ip("169.254.10.10"), ip("fe80::1"), ip("10.0.0.5"))));

        assertThat(NetworkAddress.discover(signals(nics))).containsExactly(unnamed("10.0.0.5"));
    }

    @Test
    void skipsInterfacesThatAreDown() {
        List<Nic> nics = List.of(new Nic(false, List.of(ip("10.1.2.3"))), new Nic(true, List.of(ip("192.168.0.7"))));

        assertThat(NetworkAddress.discover(signals(nics))).containsExactly(unnamed("192.168.0.7"));
    }

    @Test
    void discoveryNoLongerResolves() {
        Signals signals = new Signals(() -> List.of(new Nic(true, List.of(ip("10.1.2.3")))));

        assertThat(NetworkAddress.discover(signals))
                .containsExactly(new NetworkAddress("10.1.2.3", null, List.of(), false));
    }

    @Test
    void anAddressCarriesEveryNameAndTheFirstAsItsHostname() {
        AddressNames found = new AddressNames(Status.RESOLVED, List.of("app.example", "app.internal"));

        assertThat(unnamed("10.1.2.3").named(found))
                .isEqualTo(
                        new NetworkAddress("10.1.2.3", "app.example", List.of("app.example", "app.internal"), false));
    }

    /** Shared-address rule 1, the only one the app's own addresses get: past ten names, the address is shown raw. */
    @Test
    void anAddressWithMoreThanTenNamesIsShownRawAndShared() {
        List<String> eleven = IntStream.rangeClosed(1, 11)
                .mapToObj(i -> "tenant-" + i + ".cloud.example")
                .toList();

        assertThat(unnamed("10.1.2.3").named(new AddressNames(Status.RESOLVED, eleven)))
                .isEqualTo(new NetworkAddress("10.1.2.3", null, List.of(), true));
        assertThat(unnamed("10.1.2.3").named(new AddressNames(Status.RESOLVED, eleven.subList(0, 10))))
                .isEqualTo(new NetworkAddress("10.1.2.3", "tenant-1.cloud.example", eleven.subList(0, 10), false));
    }

    @Test
    void anAddressWithoutAnswerYetIsShownRaw() {
        for (AddressNames unanswered : List.of(AddressNames.PENDING, AddressNames.OFF, AddressNames.OVERFLOW)) {
            assertThat(unnamed("10.1.2.3").named(unanswered)).isEqualTo(unnamed("10.1.2.3"));
        }
        assertThat(unnamed("10.1.2.3").named(new AddressNames(Status.RESOLVED, List.of())))
                .isEqualTo(unnamed("10.1.2.3"));
    }

    @Test
    void aFailingInterfaceEnumerationYieldsAnEmptyList() {
        Signals signals = new Signals(() -> {
            throw new SocketException("no interfaces for you");
        });

        assertThat(NetworkAddress.discover(signals)).isEmpty();
    }
}

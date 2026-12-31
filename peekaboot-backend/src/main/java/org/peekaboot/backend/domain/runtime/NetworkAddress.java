package org.peekaboot.backend.domain.runtime;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.dns.AddressNames;

/**
 * One non-local IP address of the machine and every name DNS gives it. {@code hostname} is the
 * first of {@code names}, kept for API clients that read one name. Both are empty while the
 * lookup runs, where reverse DNS is off, where it found none, and where the address is
 * {@code shared}: one with more than ten names, a shared cloud address shown raw. Discovery
 * walks the up network interfaces and skips loopback and link-local addresses; a machine that
 * lets a JVM see none of that simply has no addresses.
 */
public record NetworkAddress(String address, @Nullable String hostname, List<String> names, boolean shared) {

    public NetworkAddress {
        names = List.copyOf(names);
    }

    @FunctionalInterface
    interface NicSource {
        List<Nic> nics() throws SocketException;
    }

    /** One network interface, reduced to the two facts discovery filters on. */
    record Nic(boolean up, List<InetAddress> addresses) {}

    /**
     * The discovery input, read from the host once ({@code MachineInfo.current()} caches the
     * result: it is static for the process's lifetime). A record so tests can state an
     * interface layout outright instead of faking a network.
     */
    record Signals(NicSource nics) {

        static Signals fromRuntime() {
            return new Signals(NetworkAddress::readNics);
        }
    }

    /** The addresses without names: they come from the resolver each time the machine is shown. */
    static List<NetworkAddress> discover(Signals signals) {
        List<NetworkAddress> addresses = new ArrayList<>();
        try {
            for (Nic nic : signals.nics().nics()) {
                if (!nic.up()) {
                    continue;
                }
                for (InetAddress address : nic.addresses()) {
                    if (!address.isLoopbackAddress() && !address.isLinkLocalAddress()) {
                        addresses.add(new NetworkAddress(address.getHostAddress(), null, List.of(), false));
                    }
                }
            }
        } catch (SocketException e) {
            // the machine hides its interfaces from us - there is simply nothing to show
            return List.of();
        }
        return List.copyOf(addresses);
    }

    /** This address with what the resolver knows of it. Only shared-address rule 1 applies to the app's own addresses. */
    NetworkAddress named(AddressNames found) {
        if (found.shared()) {
            return new NetworkAddress(address, null, List.of(), true);
        }
        List<String> known = found.names();
        return new NetworkAddress(address, known.isEmpty() ? null : known.getFirst(), known, false);
    }

    private static List<Nic> readNics() throws SocketException {
        List<Nic> nics = new ArrayList<>();
        for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            nics.add(new Nic(nic.isUp(), Collections.list(nic.getInetAddresses())));
        }
        return nics;
    }
}

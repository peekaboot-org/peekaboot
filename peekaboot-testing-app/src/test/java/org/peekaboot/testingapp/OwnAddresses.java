package org.peekaboot.testingapp;

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import org.peekaboot.backend.dns.AddressNames;
import org.peekaboot.backend.dns.ReverseDns;
import org.peekaboot.backend.domain.runtime.MachineInfo;
import org.peekaboot.backend.domain.runtime.NetworkAddress;

/** The machine's addresses with the names the app's own resolver found, once every lookup is done. */
public final class OwnAddresses {

    /** Three tries of up to 3 s each with 1 s and 2 s between them, then the JDK's own lookup. */
    private static final Duration LOOKUPS_SETTLE = Duration.ofMinutes(1);

    private OwnAddresses() {}

    /** Starts the lookups where nothing asked yet, so a page opened afterwards shows the names. */
    public static List<NetworkAddress> named(ReverseDns reverseDns) {
        MachineInfo machine = MachineInfo.current();
        // every poll asks for every address, so the first one starts all the lookups
        await().atMost(LOOKUPS_SETTLE)
                .until(
                        () -> machine.networkAddresses().stream()
                                .map(address -> reverseDns.namesOf(address.address()))
                                .toList()
                                .stream()
                                .noneMatch(names -> names.status() == AddressNames.Status.PENDING));
        return machine.withNames(reverseDns).networkAddresses();
    }
}

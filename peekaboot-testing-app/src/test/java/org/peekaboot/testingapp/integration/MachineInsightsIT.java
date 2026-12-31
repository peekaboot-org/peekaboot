package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.dns.ReverseDns;
import org.peekaboot.backend.domain.runtime.MachineInfo;
import org.peekaboot.backend.domain.runtime.NetworkAddress;
import org.peekaboot.testingapp.OwnAddresses;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * The machine facts survive the trip to JSON. The server runs in this JVM, so the endpoint has
 * to serialise exactly the cached {@link MachineInfo} this test reads directly - no hardcoded
 * network or CPU facts on either side. What the Overview tab does with them is
 * {@code OverviewMachineIT}'s question.
 */
class MachineInsightsIT extends TestingAppITBase {

    @Autowired
    private ReverseDns reverseDns;

    @Test
    void insightsApiCarriesTheCpuTopology() {
        MachineInfo current = MachineInfo.current();
        assumeTrue(current.cpuTopology() != null, "CPU topology is read from /proc/cpuinfo and is null off Linux");

        JsonNode machine = machineFacts();

        assertThat(machine.path("cpuTopology").path("physicalCores").asInt())
                .isEqualTo(current.cpuTopology().physicalCores());
        assertThat(machine.path("cpuTopology").path("threadsPerCore").asInt())
                .isEqualTo(current.cpuTopology().threadsPerCore());
    }

    @Test
    void insightsApiCarriesTheNetworkAddresses() {
        JsonNode machine = machineFacts();

        assertThat(machine.path("networkAddresses").isArray()).isTrue();
        assertThat(machine.path("networkAddresses").size())
                .isEqualTo(MachineInfo.current().networkAddresses().size());
    }

    /** The served names are the ones the app's own resolver found, every one of them, the first as hostname. */
    @Test
    void insightsApiCarriesTheNamesOfEachAddress() {
        List<NetworkAddress> named = OwnAddresses.named(reverseDns);

        JsonNode served = machineFacts().path("networkAddresses");

        assertThat(served.size()).isEqualTo(named.size());
        for (int i = 0; i < named.size(); i++) {
            NetworkAddress address = named.get(i);
            JsonNode entry = served.get(i);
            assertThat(entry.path("address").asString()).isEqualTo(address.address());
            assertThat(entry.path("names").valueStream().map(JsonNode::asString).toList())
                    .isEqualTo(address.names());
            assertThat(
                            entry.path("hostname").isNull()
                                    ? null
                                    : entry.path("hostname").asString())
                    .isEqualTo(address.hostname());
            assertThat(entry.path("shared").asBoolean()).isEqualTo(address.shared());
        }
    }

    private JsonNode machineFacts() {
        return api.getJson("/peekaboot/api/actuator/all/insights")
                .path("runtime")
                .path("machine");
    }
}

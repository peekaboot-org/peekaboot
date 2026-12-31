package org.peekaboot.backend.systems.callers;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.peekaboot.backend.testsupport.RequestCompletedEvents;

class CallerAddressTest {

    @Test
    void theRecordedPeerIsTheCallerWithoutAForwardedChain() {
        assertThat(CallerAddress.of(RequestCompletedEvents.request("t1")
                        .peerAddress("10.0.0.2")
                        .build()))
                .isEqualTo(new CallerAddress("10.0.0.2", null));
    }

    @Test
    void theFirstForwardedAddressIsTheCallerAndThePeerIsWhatItCameThrough() {
        assertThat(CallerAddress.of(RequestCompletedEvents.request("t1")
                        .peerAddress("10.0.0.2")
                        .forwardedFor("198.51.100.4", "10.0.0.3")
                        .build()))
                .isEqualTo(new CallerAddress("198.51.100.4", "10.0.0.2"));
    }

    @Test
    void aForwardedChainWithoutARecordedPeerHasNoVia() {
        assertThat(CallerAddress.of(RequestCompletedEvents.request("t1")
                        .forwardedFor("198.51.100.4")
                        .build()))
                .isEqualTo(new CallerAddress("198.51.100.4", null));
    }

    @Test
    void aRequestThatNamesNoAddressIsAnExternalClient() {
        assertThat(CallerAddress.of(RequestCompletedEvents.minimal("t1"))).isEqualTo(CallerAddress.EXTERNAL);
    }
}

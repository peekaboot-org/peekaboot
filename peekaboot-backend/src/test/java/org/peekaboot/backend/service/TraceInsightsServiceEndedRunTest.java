package org.peekaboot.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.TraceListings.listing;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.testsupport.ConnectedSystems;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;
import org.peekaboot.backend.tracing.store.TraceDataBundle;

/** What a listing of an ended run's rows costs: the run's catalogue is built from its stored traces. */
class TraceInsightsServiceEndedRunTest extends TraceInsightsServiceTestBase {

    private final AtomicInteger storedTracesReads = new AtomicInteger();

    private InMemoryTraceStore countingStore() {
        return new InMemoryTraceStore(new PeekabootTracingProperties()) {
            @Override
            public List<TraceDataBundle> storedTraces() {
                storedTracesReads.incrementAndGet();
                return super.storedTraces();
            }
        };
    }

    private int storedTracesReadsListing(int endedRunRows) {
        store = countingStore();
        service = newService(store, ConnectedSystems.declaring(store));
        store.beginRun(Instant.parse("2026-12-30T08:00:00Z"));
        for (int i = 0; i < endedRunRows; i++) {
            addRequest("ended" + i, "/orders", "/orders", 200, 0, 10);
        }
        store.beginRun(Instant.parse("2026-12-30T09:00:00Z"));
        storedTracesReads.set(0);

        assertThat(service.listTraces(listing().limit(10).view("full").build()).traces())
                .hasSize(endedRunRows);
        return storedTracesReads.get();
    }

    @Test
    void aFullListingBuildsEachEndedRunsCatalogueOnce() {
        int oneRow = storedTracesReadsListing(1);

        assertThat(storedTracesReadsListing(3)).isEqualTo(oneRow);
    }
}

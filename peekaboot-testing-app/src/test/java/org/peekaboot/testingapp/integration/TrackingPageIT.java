package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.repository.TrackingEventRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

class TrackingPageIT extends TestingAppITBase {

    @Autowired
    private TrackingEventRepository events;

    @BeforeEach
    void seedTheParcel() {
        TrackingFixtures.seedParcel(events);
    }

    @Test
    void thePageShowsTheParcelsEventsInOrder() {
        String page = api.get("/tracking/" + TrackingFixtures.PARCEL);

        assertThat(page)
                .contains(
                        "Parcel " + TrackingFixtures.PARCEL, "id=\"scenario-banner\"", "Hamburg", "Nuremberg", "Munich")
                .containsSubsequence(
                        "2026-12-14T15:12:00Z",
                        "Label created</td>",
                        "Picked up</td>",
                        "Arrived at sorting center</td>",
                        "Departed sorting center</td>",
                        "Out for delivery</td>",
                        "Delivered</td>",
                        "</table>");
    }

    @Test
    void anUnknownParcelIsNotFound() {
        assertThat(api.statusOf("/tracking/PB-0000-0000")).isEqualTo(HttpStatus.NOT_FOUND);
    }
}

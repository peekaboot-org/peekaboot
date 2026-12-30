package org.peekaboot.backend.systems.traffic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.peekaboot.backend.problem.ApiProblemException;

class TrafficWindowTest {

    @Test
    void ofReadsEachWireName() {
        assertThat(TrafficWindow.of("15m")).isEqualTo(TrafficWindow.LAST_15_MINUTES);
        assertThat(TrafficWindow.of("24h")).isEqualTo(TrafficWindow.LAST_24_HOURS);
        assertThat(TrafficWindow.of("run")).isEqualTo(TrafficWindow.RUN);
    }

    @Test
    void ofRefusesAnUnknownWindowAndNamesTheAcceptedOnes() {
        assertThatThrownBy(() -> TrafficWindow.of("1h")).isInstanceOfSatisfying(ApiProblemException.class, refused -> {
            assertThat(refused.problem().detail()).isEqualTo("Unknown window '1h'. Accepted: 15m, 24h, run.");
            assertThat(refused.problem().parameter()).isEqualTo("window");
        });
    }

    /** 90 slots of 10 s, as Insights' default level, and 288 of 5 min. */
    @Test
    void theTimedWindowsCoverTheirSpan() {
        assertThat(TrafficWindow.LAST_15_MINUTES.slotMillis() * TrafficWindow.LAST_15_MINUTES.slots())
                .isEqualTo(15 * 60 * 1000L);
        assertThat(TrafficWindow.LAST_24_HOURS.slotMillis() * TrafficWindow.LAST_24_HOURS.slots())
                .isEqualTo(24 * 60 * 60 * 1000L);
        assertThat(TrafficWindow.LAST_15_MINUTES.slots()).isEqualTo(90);
        assertThat(TrafficWindow.LAST_24_HOURS.slots()).isEqualTo(288);
    }
}

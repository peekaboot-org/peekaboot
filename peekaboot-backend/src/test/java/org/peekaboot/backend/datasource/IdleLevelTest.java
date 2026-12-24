package org.peekaboot.backend.datasource;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class IdleLevelTest {

    @ParameterizedTest(name = "idle {0}, active {1}, waiting {2}, max {3}: {4}")
    @CsvSource({"0, 10, 0, 10, EXHAUSTED", "3, 7, 1, 10, EXHAUSTED", "1, 4, 0, 10, LOW", "2, 8, 0, 10, OK"})
    void theWorstRuleWins(int idle, int active, int waiting, int max, IdleLevel expected) {
        assertThat(IdleLevel.of(idle, active, waiting, idle + active, max, max)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "minimum idle {0}, max {1}, idle {2}, active {3}: {4}")
    @CsvSource({
        "1, 10, 1, 0, OK",
        "0, 10, 0, 0, OK",
        "1, 10, 1, 9, LOW",
        "0, 10, 0, 9, LOW",
        "0, 10, 0, 8, OK",
        "0, 10, 0, 3, OK",
        "1, 10, 0, 3, LOW",
        "10, 10, 1, 9, LOW",
        "10, 10, 1, 0, LOW",
        "1, 1, 1, 0, OK",
        "0, 1, 0, 1, EXHAUSTED"
    })
    void aPoolKeptSmallIsLowOnlyWhereItRunsOut(int minimumIdle, int max, int idle, int active, IdleLevel expected) {
        assertThat(IdleLevel.of(idle, active, 0, idle + active, max, minimumIdle))
                .isEqualTo(expected);
    }

    /** Hikari keeps as many as the maximum where no minimum is set. */
    @ParameterizedTest
    @CsvSource({"-1, LOW", "11, LOW", "1, OK"})
    void aMinimumThatIsUnsetOrAboveTheMaximumCountsAsTheMaximum(int minimumIdle, IdleLevel expected) {
        assertThat(IdleLevel.of(1, 0, 0, 1, 10, minimumIdle)).isEqualTo(expected);
        assertThat(IdleLevel.of(1, 0, 0, 1, 1, minimumIdle)).isEqualTo(IdleLevel.OK);
    }
}

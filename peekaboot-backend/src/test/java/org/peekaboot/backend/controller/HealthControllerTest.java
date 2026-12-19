package org.peekaboot.backend.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.actuator.parsed.ActuatorResponseParser;
import org.peekaboot.backend.domain.health.HealthCall;
import org.peekaboot.backend.health.HealthCallHistory;
import org.peekaboot.backend.health.HealthComponents;
import org.peekaboot.backend.health.HealthReportService;
import org.peekaboot.backend.health.RecentFindings;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.problem.ApiProblemHandler;
import org.peekaboot.backend.service.HealthHistoryService;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Real Spring MVC dispatch over a real service and history: the code the service decided, and the calls it recorded. */
class HealthControllerTest {

    private static final String HEALTH = "/peekaboot/api/health";

    private final HealthCallHistory history = HealthCallHistory.onSystemClock();

    private MockMvc mvcReading(String status) {
        MaskingEngine masking = new MaskingEngine();
        HealthReportService service = new HealthReportService(
                () -> Map.of("status", status, "components", Map.of("db", Map.of("status", status))),
                new ActuatorResponseParser(),
                new HealthComponents(masking, List.of(), true),
                new RecentFindings(null, null, null, masking, Duration.ofMinutes(15), Clock.systemUTC()),
                code -> "DOWN".equals(code) ? 503 : 200,
                false,
                history);
        return MockMvcBuilders.standaloneSetup(new HealthController(service, new HealthHistoryService(history)))
                .addInterceptors(new QueryParameterGuard())
                .setControllerAdvice(new ApiProblemHandler(), new QueryParameterBinding())
                .build();
    }

    @Test
    void answersTheReportWithTheCodeTheServiceDecided() throws Exception {
        mvcReading("DOWN")
                .perform(get(HEALTH))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("DOWN"))
                .andExpect(jsonPath("$.components.db.status").value("DOWN"));
    }

    @Test
    void answersAnUpReportWith200() throws Exception {
        mvcReading("UP")
                .perform(get(HEALTH))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void servesTheHistoryNewestFirst() throws Exception {
        MockMvc mvc = mvcReading("UP");
        mvc.perform(get(HEALTH));
        mvc.perform(get(HEALTH));
        List<Long> ids = history.newestFirst().stream().map(HealthCall::id).toList();

        mvc.perform(get(HEALTH + "/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.calls.length()").value(2))
                .andExpect(jsonPath("$.calls[0].id").value(ids.getFirst()))
                .andExpect(jsonPath("$.calls[1].id").value(ids.getFirst() - 1))
                .andExpect(jsonPath("$.calls[0].checks[0].name").value("db"))
                .andExpect(jsonPath("$.next").value(Matchers.nullValue()));
    }

    @Test
    void servesOneCallById() throws Exception {
        MockMvc mvc = mvcReading("UP");
        mvc.perform(get(HEALTH));
        long id = history.newestFirst().getFirst().id();

        mvc.perform(get(HEALTH + "/history/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.components.db.timedOut").value(false));
    }

    @Test
    void anUnknownCallIsANotFoundProblem() throws Exception {
        mvcReading("UP")
                .perform(get(HEALTH + "/history/99"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail")
                        .value("No health call 99 in the history. It is unknown, older than 24 hours, beyond the 10000"
                                + " kept, or from before the application restarted."));
    }

    @Test
    void refusesAParameterTheHistoryDoesNotTake() throws Exception {
        mvcReading("UP")
                .perform(get(HEALTH + "/history").param("level", "x"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.parameter").value("level"));
    }
}

package org.peekaboot.backend.controller;

import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.domain.health.HealthCall;
import org.peekaboot.backend.domain.health.HealthHistoryParameters;
import org.peekaboot.backend.domain.health.HealthHistoryResponse;
import org.peekaboot.backend.domain.health.HealthReport;
import org.peekaboot.backend.health.HealthReportService;
import org.peekaboot.backend.problem.ApiProblem;
import org.peekaboot.backend.problem.ApiProblemException;
import org.peekaboot.backend.service.HealthHistoryService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The health report, and the history of the calls that asked for it. */
@RestController
@RequestMapping(PeekabootPaths.BASE_PATH)
public class HealthController {

    private final HealthReportService service;
    private final HealthHistoryService history;

    public HealthController(HealthReportService service, HealthHistoryService history) {
        this.service = service;
        this.history = history;
    }

    @GetMapping(value = "/api/health", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<HealthReport> health() {
        HealthReportService.HealthAnswer answer = service.report();
        return ResponseEntity.status(answer.httpStatus()).body(answer.report());
    }

    /** See {@link HealthHistoryService#list}. Every parameter arrives as written; the service reads them. */
    @GetMapping(value = "/api/health/history", produces = MediaType.APPLICATION_JSON_VALUE)
    public HealthHistoryResponse history(@ModelAttribute HealthHistoryParameters parameters) {
        return history.list(parameters);
    }

    @GetMapping(value = "/api/health/history/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public HealthCall call(@PathVariable(name = "id") String id) {
        return history.call(id)
                .orElseThrow(() -> new ApiProblemException(ApiProblem.notFound("No health call " + id
                        + " in the history. It is unknown, older than 24 hours, beyond the 10000 kept,"
                        + " or from before the application restarted.")));
    }
}

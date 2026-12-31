package org.peekaboot.backend.systems.web;

import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.domain.systems.SystemsResponse;
import org.peekaboot.backend.systems.SystemsService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The systems the app talks to, with their traffic. */
@RestController
@RequestMapping(PeekabootPaths.BASE_PATH)
public class SystemsController {

    private final SystemsService systemsService;

    public SystemsController(SystemsService systemsService) {
        this.systemsService = systemsService;
    }

    /** See {@link SystemsService#systems}. Both parameters are read before the store, so a bad one is always refused. */
    @GetMapping(value = "/api/systems", produces = MediaType.APPLICATION_JSON_VALUE)
    public SystemsResponse systems(@ModelAttribute SystemsParameters parameters) {
        return systemsService.systems(parameters.runStart(), parameters.trafficWindow());
    }
}

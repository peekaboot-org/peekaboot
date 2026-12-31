package org.peekaboot.backend.systems.web;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.controller.QueryParameterBinding;
import org.peekaboot.backend.controller.QueryParameterGuard;
import org.peekaboot.backend.dns.ReverseDns;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.problem.ApiProblemHandler;
import org.peekaboot.backend.systems.DeclaredSystems;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemCatalogues;
import org.peekaboot.backend.systems.SystemsService;
import org.peekaboot.backend.systems.traffic.LiveTraffic;
import org.peekaboot.backend.testsupport.TraceStores;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;
import org.peekaboot.backend.tracing.store.TraceStore;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Real Spring MVC dispatch over a real service, so what is tested is how a request's parameters reach it. */
class SystemsControllerTest {

    private static final Instant RUN = Instant.parse("2026-12-30T08:00:00Z");

    private final InMemoryTraceStore store = TraceStores.withDefaults();
    private final ReverseDns dns = ReverseDns.start(false);

    private final MockMvc mvc;

    SystemsControllerTest() {
        store.markRunStarted(RUN);
        mvc = servedOver(store);
    }

    private MockMvc servedOver(TraceStore traceStore) {
        DeclaredSystems declared = new DeclaredSystems(List::of, () -> null, List::of, List::of, () -> 0);
        SpanSystems spans = new SpanSystems(new MaskingEngine());
        LiveTraffic live = new LiveTraffic(Clock.systemUTC(), spans, declared);
        live.markReady();
        return MockMvcBuilders.standaloneSetup(new SystemsController(new SystemsService(
                        new SystemCatalogues(declared, spans, live::seen, () -> traceStore),
                        live,
                        () -> traceStore,
                        dns)))
                .addInterceptors(new QueryParameterGuard())
                .setControllerAdvice(new ApiProblemHandler(), new QueryParameterBinding())
                .build();
    }

    /** The real store, but {@code currentRunStart} as a store written before it existed answers it. */
    private TraceStore storeWithoutItsRunStart() {
        return (TraceStore) Proxy.newProxyInstance(
                TraceStore.class.getClassLoader(), new Class<?>[] {TraceStore.class}, (proxy, method, args) -> {
                    if ("currentRunStart".equals(method.getName())) {
                        return InvocationHandler.invokeDefault(proxy, method, args);
                    }
                    try {
                        return method.invoke(store, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    @AfterEach
    void closeResolver() {
        dns.close();
    }

    @Test
    void theRunningAppIsServedInTheLastFifteenMinutesByDefault() throws Exception {
        mvc.perform(get("/peekaboot/api/systems"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run").value(RUN.toString()))
                .andExpect(jsonPath("$.running").value(true))
                .andExpect(jsonPath("$.window").value("15m"));
    }

    @Test
    void bindsTheRunAndTheWindowByName() throws Exception {
        mvc.perform(get("/peekaboot/api/systems").param("run", RUN.toString()).param("window", "24h"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run").value(RUN.toString()))
                .andExpect(jsonPath("$.window").value("24h"));
    }

    @Test
    void aStoreThatDoesNotNameItsRunStillServesTheSystems() throws Exception {
        servedOver(storeWithoutItsRunStart())
                .perform(get("/peekaboot/api/systems"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run").value(nullValue()))
                .andExpect(jsonPath("$.running").value(true))
                .andExpect(jsonPath("$.runs").isEmpty());
    }

    @Test
    void anUnknownWindowIsRefused() throws Exception {
        mvc.perform(get("/peekaboot/api/systems").param("window", "7d"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.parameter").value("window"))
                .andExpect(jsonPath("$.detail").value("Unknown window '7d'. Accepted: 15m, 24h, run."));
    }

    @Test
    void anUnknownRunIsNotFound() throws Exception {
        mvc.perform(get("/peekaboot/api/systems").param("run", "2026-12-29T08:00:00Z"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail")
                        .value("No run started at 2026-12-29T08:00:00Z: neither the running application nor a run"
                                + " the stored traces belong to."));
    }

    @Test
    void aMalformedRunIsRefused() throws Exception {
        mvc.perform(get("/peekaboot/api/systems").param("run", "yesterday"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.parameter").value("run"));
    }

    @Test
    void anUnknownParameterIsRefused() throws Exception {
        mvc.perform(get("/peekaboot/api/systems").param("bucket", "errors"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Unknown parameter 'bucket'. Accepted: run, window."));
    }
}

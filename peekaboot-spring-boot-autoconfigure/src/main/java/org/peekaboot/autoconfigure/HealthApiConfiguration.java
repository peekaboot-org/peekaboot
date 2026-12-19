package org.peekaboot.autoconfigure;

import org.peekaboot.backend.controller.HealthController;
import org.peekaboot.backend.health.HealthCallHistory;
import org.peekaboot.backend.health.HealthReportService;
import org.peekaboot.backend.service.HealthHistoryService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The controller of {@code GET /api/health} and {@code GET /api/health/history}, and the call history behind both. */
@Configuration(proxyBeanMethods = false)
class HealthApiConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public HealthCallHistory peekabootHealthCallHistory() {
        return HealthCallHistory.onSystemClock();
    }

    @Bean
    @ConditionalOnMissingBean
    public HealthHistoryService peekabootHealthHistoryService(HealthCallHistory history) {
        return new HealthHistoryService(history);
    }

    @Bean
    @ConditionalOnMissingBean
    public HealthController peekabootHealthController(HealthReportService service, HealthHistoryService history) {
        return new HealthController(service, history);
    }
}

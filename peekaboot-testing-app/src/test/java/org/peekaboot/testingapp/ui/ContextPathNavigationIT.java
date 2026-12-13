package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Behind a context path every link and form target must carry the prefix, or it 404s. */
class ContextPathNavigationIT extends ContextPathTestBase {

    @Test
    void everyBannerLinkCarriesTheContextPath() {
        page.navigate(baseUrl + CONTEXT_PATH + "/orders");

        @SuppressWarnings("unchecked")
        List<String> targets = (List<String>) page.evaluate("""
                () => [
                    ...[...document.querySelectorAll('#scenario-banner .banner__hub')]
                        .map(link => link.getAttribute('href')),
                    document.querySelector('#scenario-banner').getAttribute('data-dashboard'),
                    document.querySelector('#scenario-banner').getAttribute('data-api'),
                    ...[...document.querySelectorAll('#place-order-form, #restock-form')]
                        .map(form => form.getAttribute('action'))
                ]
                """);

        assertThat(targets).hasSize(5).allSatisfy(target -> assertThat(target).startsWith(CONTEXT_PATH + "/"));
    }

    @Test
    void everyHubTargetCarriesTheContextPath() {
        page.navigate(baseUrl + CONTEXT_PATH + "/");

        @SuppressWarnings("unchecked")
        List<String> targets = (List<String>) page.evaluate("""
                () => [
                    ...[...document.querySelectorAll('%s')].map(card => card.getAttribute('data-path')),
                    ...[...document.querySelectorAll('#scenario-hub .scenario__page, #scenario-hub header a')]
                        .map(link => link.getAttribute('href')),
                    document.querySelector('#scenario-hub').getAttribute('data-dashboard'),
                    document.querySelector('#scenario-hub').getAttribute('data-api')
                ].filter(Boolean)
                """.formatted(ScenarioHub.CARDS));

        assertThat(targets).isNotEmpty().allSatisfy(target -> assertThat(target).startsWith(CONTEXT_PATH + "/"));
    }

    @Test
    void aRunBehindAContextPathLinksTheDashboardUnderIt() {
        page.navigate(baseUrl + CONTEXT_PATH + "/");

        ScenarioHub.run(page, "order-stats");

        assertThat(ScenarioHub.awaitLink(page, "order-stats"))
                .startsWith(CONTEXT_PATH + "/peekaboot/ui/dashboard/index.html#traces/");
    }
}

package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Behind a context path every nav target must carry the prefix, or every entry 404s. */
class ContextPathNavigationIT extends ContextPathTestBase {

    @Test
    void everyNavTargetCarriesTheContextPath() {
        openPersonsPage();

        @SuppressWarnings("unchecked")
        List<String> targets = (List<String>) page.evaluate(DemoNav.mapEntries(DemoNav.TARGET));

        assertThat(targets)
                .hasSize(NavigationIT.ENTRIES.size())
                .allSatisfy(target -> assertThat(target).startsWith(CONTEXT_PATH + "/"));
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

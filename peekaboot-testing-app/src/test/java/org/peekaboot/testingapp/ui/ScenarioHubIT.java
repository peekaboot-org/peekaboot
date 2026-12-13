package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Locator;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.showcase.Scenario;
import org.peekaboot.testingapp.showcase.ScenarioCatalogue;
import org.peekaboot.testingapp.showcase.Theme;
import org.springframework.beans.factory.annotation.Autowired;

class ScenarioHubIT extends PlaywrightTestBase {

    @Autowired
    private ScenarioCatalogue catalogue;

    @Test
    void theHubListsEveryScenarioGroupedByThemeWithPlaceOrderFirst() {
        page.navigate(baseUrl + "/");

        assertThat(page.locator(ScenarioHub.CARDS).evaluateAll("cards => cards.map(c => c.dataset.scenario)"))
                .isEqualTo(catalogue.all().stream().map(Scenario::id).toList());
        assertThat(page.locator("#scenario-hub h2").allTextContents())
                .isEqualTo(
                        catalogue.byTheme().keySet().stream().map(Theme::title).toList());
        assertThat(page.locator(ScenarioHub.CARDS).first().getAttribute("data-scenario"))
                .isEqualTo("place-order");
    }

    @Test
    void theHubLinksTheDashboardAndSwaggerUi() {
        page.navigate(baseUrl + "/");
        Locator links = page.locator("#scenario-hub header a");

        assertThat(links.allTextContents()).containsExactly("Peekaboot dashboard", "Swagger UI");
        for (Locator link : links.all()) {
            String href = link.getAttribute("href");
            assertThat(page.request().get(baseUrl + href).status())
                    .as("GET %s", href)
                    .isEqualTo(200);
        }
    }
}

package org.peekaboot.testingapp.showcase;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class ScenarioCatalogueTest {

    private static final Pattern FOCUS_RULE = Pattern.compile(
            "cause|hotspot|async|issue:[A-Z_]+|kind:(SERVER|CLIENT|PRODUCER|CONSUMER)|tag:\\S+|name:\\S+");

    private final ScenarioCatalogue catalogue = new ScenarioCatalogue();

    @Test
    void placeOrderIsListedFirst() {
        assertThat(catalogue.all().getFirst().id()).isEqualTo("place-order");
    }

    @Test
    void idsAreUniqueKebabCase() {
        List<String> ids = catalogue.all().stream().map(Scenario::id).toList();

        assertThat(ids).doesNotHaveDuplicates().allMatch(id -> id.matches("[a-z]+(-[a-z]+)*"));
    }

    @Test
    void everyScenarioRunsOpensAPageOrShowsItsLatestRun() {
        for (Scenario scenario : catalogue.all()) {
            assertThat(scenario.run() != null || scenario.page() != null || scenario.latestRun() != null)
                    .as(scenario.id())
                    .isTrue();
            assertThat(scenario.run() != null && scenario.latestRun() != null)
                    .as(scenario.id() + " has both a run and a latest run")
                    .isFalse();
        }
    }

    @Test
    void noTwoScenariosOwnTheSamePage() {
        List<List<Object>> pages = catalogue.all().stream()
                .map(Scenario::page)
                .filter(page -> page != null)
                .<List<Object>>map(page -> List.of(page.route(), page.query()))
                .toList();

        assertThat(pages).doesNotHaveDuplicates();
    }

    @Test
    void everyFocusRuleIsOneThePageScriptKnows() {
        for (Scenario scenario : catalogue.all()) {
            String rules = scenario.focus().rules();
            if (rules.isEmpty()) {
                continue;
            }
            for (String rule : rules.split("\\|", -1)) {
                Matcher matcher = FOCUS_RULE.matcher(rule);
                assertThat(matcher.matches()).as(scenario.id() + ": " + rule).isTrue();
            }
        }
    }

    @Test
    void everyTabIsAnOverlayTab() {
        assertThat(catalogue.all())
                .allSatisfy(scenario -> assertThat(scenario.focus().tab()).isIn("spans", "queries", "logs", "request"));
    }

    /** The page's SERVER span carries {@code http.url} too and its JDBC spans are CLIENT spans; only the HTTP client tags {@code client.name}. */
    @Test
    void theProfileScenariosLookForTheOutboundCallByItsClientName() {
        assertThat(rulesOf("profile-lookup")).isEqualTo("tag:client.name");
        assertThat(rulesOf("profile-slow")).isEqualTo("tag:client.name");
        assertThat(rulesOf("profile-down")).isEqualTo("cause|tag:client.name");
    }

    @Test
    void everyDescriptionIsOneOrTwoSentences() {
        Pattern sentenceEnd = Pattern.compile("[.!?](\\s|$)");
        for (Scenario scenario : catalogue.all()) {
            String description = scenario.description();
            long sentences = sentenceEnd.matcher(description).results().count();
            assertThat(sentences).as(scenario.id()).isBetween(1L, 2L);
            assertThat(description).as(scenario.id()).endsWith(".");
        }
    }

    @Test
    void byThemeKeepsEnumOrderAndLeavesEmptyThemesOut() {
        Map<Theme, List<Scenario>> byTheme = catalogue.byTheme();

        assertThat(List.copyOf(byTheme.keySet())).isSorted().doesNotContain(Theme.MESSAGING);
        assertThat(byTheme.values())
                .allSatisfy(scenarios -> assertThat(scenarios).isNotEmpty());
        assertThat(byTheme.values().stream().flatMap(List::stream).collect(Collectors.toSet()))
                .isEqualTo(Set.copyOf(catalogue.all()));
    }

    @Test
    void aPageShowsTheMostSpecificScenario() {
        assertThat(catalogue.forPage("/persons/7", Map.of("profile", new String[] {"slow"})))
                .map(Scenario::id)
                .hasValue("profile-slow");
        assertThat(catalogue.forPage("/persons/7", Map.of())).map(Scenario::id).hasValue("profile-lookup");
        assertThat(catalogue.forPage("/persons", Map.of("error", new String[] {"true"})))
                .map(Scenario::id)
                .hasValue("logged-error");
        assertThat(catalogue.forPage("/persons", Map.of())).map(Scenario::id).hasValue("json-vs-view");
        assertThat(catalogue.forPage("/persons/7/edit", Map.of()))
                .map(Scenario::id)
                .hasValue("edit-person");
        assertThat(catalogue.forPage("/nowhere", Map.of())).isEmpty();
    }

    private String rulesOf(String id) {
        return catalogue.byId(id).orElseThrow().focus().rules();
    }
}

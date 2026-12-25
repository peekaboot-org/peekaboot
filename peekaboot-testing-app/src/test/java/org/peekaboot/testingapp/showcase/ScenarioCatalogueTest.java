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

    private final ScenarioCatalogue catalogue = new ScenarioCatalogue(true, true);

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

        assertThat(List.copyOf(byTheme.keySet())).isSorted().contains(Theme.MESSAGING);
        assertThat(byTheme.values())
                .allSatisfy(scenarios -> assertThat(scenarios).isNotEmpty());
        assertThat(byTheme.values().stream().flatMap(List::stream).collect(Collectors.toSet()))
                .isEqualTo(Set.copyOf(catalogue.all()));
    }

    /** Their endpoints exist only where {@code app.messaging.enabled} is on. */
    @Test
    void withoutMessagingTheMessagingScenariosAreLeftOut() {
        ScenarioCatalogue withoutMessaging = new ScenarioCatalogue(false, true);

        assertThat(withoutMessaging.byTheme()).doesNotContainKey(Theme.MESSAGING);
        assertThat(withoutMessaging.all()).isNotEmpty().noneMatch(scenario -> scenario.theme() == Theme.MESSAGING);
        assertThat(withoutMessaging.byId("partner-message")).isEmpty();
    }

    /** With messaging off no consumer comes, so the card must not wait for one. */
    @Test
    void placeOrderLooksForItsConsumerOnlyWithMessaging() {
        assertThat(catalogue
                        .byId("place-order")
                        .map(scenario -> scenario.focus().rules()))
                .hasValue("kind:CONSUMER|name:order.placed");
        assertThat(new ScenarioCatalogue(false, true)
                        .byId("place-order")
                        .map(scenario -> scenario.focus().rules()))
                .hasValue("name:order.placed");
    }

    /** With messaging off the order goes nowhere past its listeners, so the card must not promise Kafka or mail. */
    @Test
    void placeOrderNamesKafkaAndMailOnlyWithMessaging() {
        Scenario withMessaging = catalogue.byId("place-order").orElseThrow();
        Scenario withoutMessaging =
                new ScenarioCatalogue(false, true).byId("place-order").orElseThrow();

        assertThat(withMessaging.chips()).contains("Kafka", "Mail");
        assertThat(withMessaging.description()).contains("Kafka", "mails");
        assertThat(withoutMessaging.chips()).isNotEmpty().doesNotContain("Kafka", "Mail");
        assertThat(withoutMessaging.description())
                .doesNotContainIgnoringCase("kafka")
                .doesNotContainIgnoringCase("mail")
                .doesNotContainIgnoringCase("consumer");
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
        assertThat(catalogue.forPage("/cart", Map.of())).map(Scenario::id).hasValue("cart");
        assertThat(catalogue.forPage("/tracking/PB-4711-2093", Map.of()))
                .map(Scenario::id)
                .hasValue("tracking");
        assertThat(catalogue.forPage("/returns/new", Map.of()))
                .map(Scenario::id)
                .hasValue("return");
        assertThat(catalogue.forPage("/returns/3", Map.of())).map(Scenario::id).hasValue("return");
        assertThat(catalogue.forPage("/goods-receipts", Map.of()))
                .map(Scenario::id)
                .hasValue("goods-receipt");
        assertThat(catalogue.forPage("/nowhere", Map.of())).isEmpty();
        assertThat(catalogue.forPage("/", Map.of()))
                .as("the hub is no scenario's page")
                .isEmpty();
    }
}

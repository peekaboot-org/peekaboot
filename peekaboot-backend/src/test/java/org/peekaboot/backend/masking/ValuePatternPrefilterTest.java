package org.peekaboot.backend.masking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A pre-filter skips a regex that cannot match, so it may only reject a value missing a literal the regex
 * needs. One that rejects a value its regex matches leaks the secret in it.
 */
class ValuePatternPrefilterTest {

    private static final String SESSION_COOKIE = MaskingCorpus.SESSION_COOKIE;

    private final MaskingEngine filtered = new MaskingEngine(SESSION_COOKIE);
    private final MaskingEngine unfiltered =
            MaskingEngine.withValuePatterns(MaskingCorpus.withoutPrefilters(SESSION_COOKIE));

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("everyPositive")
    void everyPositivePassesItsPatternsPrefilter(String pattern, String positive) {
        MaskingRules.ValuePattern rule = ruleNamed(pattern);
        assertThat(rule.pattern().matcher(positive).find())
                .as("the corpus positive matches")
                .isTrue();
        assertThat(rule.prefilter().admits(positive)).isTrue();
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("everyPrefilterLiteral")
    void everyLiteralOfAPrefilterOccursInAPositive(String pattern, String literal) {
        MaskingRules.Prefilter alone =
                new MaskingRules.Prefilter(ruleNamed(pattern).prefilter().ignoreCase(), List.of(List.of(literal)));
        assertThat(MaskingCorpus.positivesByPattern().get(pattern)).anyMatch(alone::admits);
    }

    @ParameterizedTest
    @MethodSource("everyCorpusValueMutated")
    void maskingWithPrefiltersEqualsMaskingWithout(String value) {
        assertThat(filtered.maskValue(value)).isEqualTo(unfiltered.maskValue(value));
        assertThat(filtered.maskPropertyValue(value)).isEqualTo(unfiltered.maskPropertyValue(value));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("everyRuleWithEveryCorpusValueMutated")
    void aPrefilterAdmitsEveryValueItsPatternMatches(String pattern, String value) {
        MaskingRules.ValuePattern rule = ruleNamed(pattern);
        assertThat(!rule.pattern().matcher(value).find() || rule.prefilter().admits(value))
                .as("the regex matches %s but the pre-filter rejects it", value)
                .isTrue();
    }

    @Test
    void aLiteralGroupWithNoLiteralIsRejected() {
        assertThatThrownBy(MaskingRules.Prefilter::anyOf)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A literal group needs a literal: an empty group admits no value");
        assertThatThrownBy(() -> MaskingRules.Prefilter.allOf("a").andAnyOf())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A literal group needs a literal: an empty group admits no value");
    }

    @Test
    void everyPatternChecksALiteralFirst() {
        assertThat(MaskingCorpus.patterns(SESSION_COOKIE).stream()
                        .filter(rule -> rule.prefilter().equals(MaskingRules.Prefilter.NONE))
                        .map(MaskingRules.ValuePattern::name))
                .isEmpty();
    }

    @Test
    void everyPatternHasPositivesInTheCorpus() {
        assertThat(MaskingCorpus.positivesByPattern().keySet())
                .containsAll(MaskingCorpus.patterns(SESSION_COOKIE).stream()
                        .map(MaskingRules.ValuePattern::name)
                        .toList());
    }

    static Stream<Arguments> everyPositive() {
        return MaskingCorpus.positivesByPattern().entrySet().stream()
                .flatMap(entry -> entry.getValue().stream().map(value -> Arguments.of(entry.getKey(), value)));
    }

    static Stream<Arguments> everyPrefilterLiteral() {
        return MaskingCorpus.patterns(SESSION_COOKIE).stream()
                .flatMap(rule ->
                        rule.prefilter().literals().stream().map(literal -> Arguments.of(rule.name(), literal)));
    }

    static Stream<Arguments> everyRuleWithEveryCorpusValueMutated() {
        List<String> values = everyCorpusValueMutated().toList();
        return MaskingCorpus.patterns(SESSION_COOKIE).stream()
                .flatMap(rule -> values.stream().map(value -> Arguments.of(rule.name(), value)));
    }

    static Stream<String> everyCorpusValueMutated() {
        return Stream.of(MaskingCorpus.positivesByPattern(), MaskingCorpus.nearMissesByPattern())
                .map(Map::values)
                .flatMap(values -> values.stream().flatMap(List::stream))
                .flatMap(value -> MaskingCorpus.mutationsOf(value).stream())
                .distinct();
    }

    private static MaskingRules.ValuePattern ruleNamed(String name) {
        return MaskingCorpus.patterns(SESSION_COOKIE).stream()
                .filter(rule -> rule.name().equals(name))
                .findFirst()
                .orElseThrow();
    }
}

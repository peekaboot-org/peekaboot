package org.peekaboot.backend.problem;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.domain.trace.RootActionType;
import org.peekaboot.backend.tracing.store.TraceBucket;

class RequestParametersTest {

    @Test
    void readsAConstantInAnyCase() {
        assertThat(RequestParameters.enumValue("bucket", TraceBucket.class, "errors"))
                .isEqualTo(TraceBucket.ERRORS);
    }

    @Test
    void refusesAnUnknownValueNamingTheParameterAndWhatItAccepts() {
        assertThatThrownBy(() -> RequestParameters.enumValue("bucket", TraceBucket.class, "eror"))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.problem().status()).isEqualTo(400);
                    assertThat(e.problem().parameter()).isEqualTo("bucket");
                    assertThat(e.problem().detail()).isEqualTo("Unknown bucket 'eror'. Accepted: ALL, ERRORS, SLOW.");
                });
    }

    @Test
    void listsTheValuesAcceptedBesideTheConstants() {
        assertThatThrownBy(() -> RequestParameters.enumValue("rootActionType", RootActionType.class, "NOPE", "*"))
                .isInstanceOfSatisfying(
                        ApiProblemException.class,
                        e -> assertThat(e.problem().detail()).endsWith(", UNKNOWN, *."));
    }

    @Test
    void refusesABlankValue() {
        assertThatThrownBy(() -> RequestParameters.enumValue("rootActionType", RootActionType.class, " "))
                .isInstanceOf(ApiProblemException.class);
    }

    @ParameterizedTest
    @CsvSource({"1, 1", "' 42 ', 42", "+7, 7", "10, 10"})
    void readsAnIntegerInItsRange(String value, int expected) {
        assertThat(RequestParameters.integer("n", value, 1, 50)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "51", "-1", "1e3", "0x10", "99999999999", "ten", "4 2"})
    void refusesAnIntegerOutsideItsRangeOrNoIntegerAtAll(String value) {
        assertThatThrownBy(() -> RequestParameters.integer("n", value, 1, 50))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.problem().parameter()).isEqualTo("n");
                    assertThat(e.problem().detail())
                            .isEqualTo("n must be an integer from 1 to 50, got '" + value + "'.");
                });
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    void readsAnAbsentOrBlankValueAsNothing(String value) {
        assertThat(RequestParameters.integer("n", value, 1, 50)).isNull();
        assertThat(RequestParameters.text(value)).isNull();
    }

    @Test
    void keepsTextAsWritten() {
        assertThat(RequestParameters.text(" /persons/{id} ")).isEqualTo(" /persons/{id} ");
    }

    @Test
    void readsARoutePatternAsWritten() {
        assertThat(RequestParameters.routePattern("route", "/persons/{id} ")).isEqualTo("/persons/{id} ");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void readsAnAbsentRouteAsNothing(String value) {
        assertThat(RequestParameters.routePattern("route", value)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"orders", " /orders"})
    void refusesARouteThatDoesNotStartWithASlash(String value) {
        assertThatThrownBy(() -> RequestParameters.routePattern("route", value))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.problem().parameter()).isEqualTo("route");
                    assertThat(e.problem().detail())
                            .isEqualTo("route must be a route pattern that starts with /, such as /persons/{id}, got '"
                                    + value + "'.");
                });
    }

    @Test
    void readsAnInstantWithAnOffset() {
        assertThat(RequestParameters.instant("since", "2026-11-01T10:00:00+01:00"))
                .isEqualTo(Instant.parse("2026-11-01T09:00:00Z"));
        assertThat(RequestParameters.instant("since", " 2026-11-01T09:00:00.123456Z "))
                .isEqualTo(Instant.parse("2026-11-01T09:00:00.123456Z"));
    }

    /** A + typed into a query string arrives as a space. */
    @Test
    void anUnencodedPlusIsRefusedWithHowToSendIt() {
        assertThatThrownBy(() -> RequestParameters.instant("since", "2026-11-01T10:00:00 01:00"))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.problem().parameter()).isEqualTo("since");
                    assertThat(e.problem().detail())
                            .isEqualTo("since must be an ISO-8601 instant such as 2026-11-01T10:15:30Z, got"
                                    + " '2026-11-01T10:00:00 01:00'. Send a + in an offset as %2B.");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"yesterday", "2026-11-01", "1730455200000", "2026-13-01T00:00:00Z", "2026-11-01T10:00Z"})
    void refusesWhatIsNoInstant(String value) {
        assertThatThrownBy(() -> RequestParameters.instant("until", value))
                .isInstanceOfSatisfying(
                        ApiProblemException.class,
                        e -> assertThat(e.problem().parameter()).isEqualTo("until"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void readsAnAbsentInstantAsNothing(String value) {
        assertThat(RequestParameters.instant("since", value)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"de-DE", "de_DE"})
    void readsALanguageTagWithAHyphenOrAnUnderscore(String value) {
        assertThat(RequestParameters.locale("locale", value)).isEqualTo(Locale.forLanguageTag("de-DE"));
    }

    @Test
    void readsAWellFormedTagForALanguageNobodySpeaks() {
        assertThat(RequestParameters.locale("locale", "xx-YY")).isEqualTo(Locale.forLanguageTag("xx-YY"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void readsAnAbsentLocaleAsNothing(String value) {
        assertThat(RequestParameters.locale("locale", value)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"not a tag", "!!"})
    void refusesAnIllFormedLanguageTag(String value) {
        assertThatThrownBy(() -> RequestParameters.locale("locale", value))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.problem().parameter()).isEqualTo("locale");
                    assertThat(e.problem().detail())
                            .isEqualTo("locale must be a language tag such as de-DE, got '" + value + "'.");
                });
    }

    @ParameterizedTest
    @CsvSource({"true, true", "FALSE, false", "' True ', true"})
    void readsTrueAndFalseInAnyCase(String value, boolean expected) {
        assertThat(RequestParameters.trueOrFalse("traced", value)).isEqualTo(expected);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void readsAnAbsentOrBlankValueAsNull(String value) {
        assertThat(RequestParameters.trueOrFalse("traced", value)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"yes", "1", "on", "t", "truee"})
    void refusesAnythingButTrueOrFalseNamingTheParameter(String value) {
        assertThatThrownBy(() -> RequestParameters.trueOrFalse("traced", value))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.problem().parameter()).isEqualTo("traced");
                    assertThat(e.problem().detail()).isEqualTo("traced must be true or false, got '" + value + "'.");
                });
    }
}

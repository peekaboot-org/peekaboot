package org.peekaboot.backend.tracing.event;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.masking.MaskingEngine;

class CapturedTextTest {

    private final MaskingEngine masking = new MaskingEngine();

    @Test
    void aTextWithinTheCapIsKeptAsItIs() {
        String text = "x".repeat(16_000);

        assertThat(CapturedText.cap(text)).isSameAs(text);
    }

    @Test
    void aTextPastTheCapIsCutAndSaysHowMuchWasLeftOut() {
        assertThat(CapturedText.cap("x".repeat(16_007))).isEqualTo("x".repeat(16_000) + "... 7 characters omitted");
    }

    @Test
    void oneCharacterLeftOutReadsInTheSingular() {
        assertThat(CapturedText.cap("x".repeat(16_001))).endsWith("x... 1 character omitted");
    }

    @ParameterizedTest
    @ValueSource(ints = {16_001, 16_007, 40_000})
    void aCutTextIsToldFromAWholeOne(int length) {
        assertThat(CapturedText.isCut(CapturedText.cap("x".repeat(length)))).isTrue();
        assertThat(CapturedText.isCut(CapturedText.cap("x ".repeat(length / 2) + "y")))
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "select 1", "select 1 -- ... 7 characters omitted"})
    void aWholeTextIsNotCut(String text) {
        assertThat(CapturedText.isCut(text)).isFalse();
        assertThat(CapturedText.isCut("x".repeat(16_000))).isFalse();
    }

    /** The emoji is two chars, the last of the cap and the first past it; both go, and both are counted. */
    @Test
    void aCutNeverSplitsASurrogatePair() {
        assertThat(CapturedText.cap("x".repeat(15_999) + "😀" + "tail"))
                .isEqualTo("x".repeat(15_999) + "... 6 characters omitted");
    }

    /** Cut at the cap itself, the token's first 19 characters would be left where no pattern recognises them. */
    @Test
    void aCredentialStraddlingTheCapNeverShowsItsHead() {
        String token = "ghp" + "_16C7e42F292c6912E7710c838347Ae178B4a";

        assertThat(CapturedText.cap("x".repeat(15_980) + " " + token + " tail"))
                .isEqualTo("x".repeat(15_980) + "... 46 characters omitted");
    }

    @Test
    void aWordThatEndsAtTheCapIsKept() {
        String endsAtTheCap = "x".repeat(15_990) + " " + "y".repeat(9);

        assertThat(CapturedText.cap(endsAtTheCap + " tail")).isEqualTo(endsAtTheCap + "... 5 characters omitted");
    }

    @Test
    void aCutBacksOffToWhitespaceAtTheFarEndOfItsReach() {
        String kept = "x".repeat(CapturedText.MAX_LENGTH - CapturedText.MAX_BACK_OFF);

        assertThat(CapturedText.cap(kept + " " + "y".repeat(CapturedText.MAX_BACK_OFF + 6)))
                .isEqualTo(kept + "... 1031 characters omitted");
    }

    /** One character further back, the whitespace is out of reach and the text keeps its full head. */
    @Test
    void whitespaceBeyondTheReachOfACutLeavesItAtTheCap() {
        String head = "x".repeat(CapturedText.MAX_LENGTH - CapturedText.MAX_BACK_OFF - 1)
                + " "
                + "y".repeat(CapturedText.MAX_BACK_OFF);

        assertThat(CapturedText.cap(head + "y".repeat(7))).isEqualTo(head + "... 7 characters omitted");
    }

    /** Compact JSON has no whitespace to back off to, so the head ends before the token's opening quote. */
    @Test
    void aCredentialInCompactJsonAcrossTheCapNeverShowsItsHead() {
        String token = "ghp" + "_16C7e42F292c6912E7710c838347Ae178B4a";
        String kept = "{\"payload\":\"" + "x".repeat(15_960) + "\",\"apiKey\":";

        assertThat(CapturedText.cap(kept + "\"" + token + "\",\"next\":1}"))
                .isEqualTo(kept + "... 52 characters omitted");
    }

    @ParameterizedTest
    @ValueSource(chars = {'"', '\'', ','})
    void withNoWhitespaceInReachTheHeadEndsBeforeTheLastQuoteOrComma(char delimiter) {
        String kept = "x".repeat(15_900) + delimiter + "x".repeat(89);

        assertThat(CapturedText.cap(kept + delimiter + "y".repeat(20))).isEqualTo(kept + "... 21 characters omitted");
    }

    /** A URL's password may hold a comma, and a cut there would leave its head with no "@" to mask it by. */
    @Test
    void whitespaceInReachWinsOverALaterComma() {
        String kept = "x".repeat(15_980);

        assertThat(CapturedText.cap(kept + " postgres://u:99," + "p".repeat(20) + "@host/db tail"))
                .isEqualTo(kept + "... 50 characters omitted");
    }

    /** One character further back, the comma is out of reach and the text keeps its full head. */
    @Test
    void aCommaBeyondTheReachOfACutLeavesItAtTheCap() {
        String head = "x".repeat(CapturedText.MAX_LENGTH - CapturedText.MAX_BACK_OFF - 1)
                + ","
                + "y".repeat(CapturedText.MAX_BACK_OFF);

        assertThat(CapturedText.cap(head + "y".repeat(7))).isEqualTo(head + "... 7 characters omitted");
    }

    /** Cut before the password's delimiter, the head would lose the "@" the password is masked by. */
    @ParameterizedTest
    @ValueSource(chars = {'"', '\'', ','})
    void aUrlWhosePasswordHoldsAQuoteOrCommaKeepsItsFullHead(char delimiter) {
        String url = "postgres://u:99" + delimiter + "SECRETPASSWORD@db.internal/app?application_name=";
        String kept = "x".repeat(15_900) + "=" + url + "a".repeat(35);

        String capped = CapturedText.cap(kept + "a".repeat(165));

        assertThat(capped).isEqualTo(kept + "... 165 characters omitted");
        assertThat(masking.maskValue(capped))
                .contains("=postgres://******@db.internal/app")
                .doesNotContain("SECRETPASSWORD");
    }

    @Test
    void anOracleThinUrlWhosePasswordHoldsACommaKeepsItsFullHead() {
        String kept = "x".repeat(15_900) + "=jdbc:oracle:thin:scott/ti,ger@//db.internal:1521/" + "a".repeat(50);

        String capped = CapturedText.cap(kept + "a".repeat(165));

        assertThat(capped).isEqualTo(kept + "... 165 characters omitted");
        assertThat(masking.maskValue(capped)).contains("=jdbc:oracle:thin:scott/******@//db.internal:1521/");
    }

    /** The "@" is the first character past the cap, so no head holds it and the shorter one shows less. */
    @Test
    void aUrlPasswordThatEndsAtTheCapIsCutBeforeItsComma() {
        String kept = "x".repeat(15_969) + "=postgres://u:99";

        assertThat(CapturedText.cap(kept + ",SECRETPASSWORD@db.internal/app"))
                .isEqualTo(kept + "... 31 characters omitted");
    }

    /** The e-mail address's "@" lies ahead of the last quote, so it keeps no token's head in. */
    @Test
    void aCredentialAfterAnEmailAddressInCompactJsonNeverShowsItsHead() {
        String token = "ghp" + "_16C7e42F292c6912E7710c838347Ae178B4a";
        String kept = "{\"payload\":\"" + "x".repeat(15_934) + "\",\"email\":\"dev@example.org\",\"apiKey\":";

        assertThat(CapturedText.cap(kept + "\"" + token + "\",\"next\":1}"))
                .isEqualTo(kept + "... 52 characters omitted");
    }
}

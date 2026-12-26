package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class ComponentPrimitiveIT extends PlaywrightTestBase {

    private void openFixture() {
        page.navigate(baseUrl + "/pk-component-fixture.html");
        page.waitForSelector("#group");
    }

    /**
     * WCAG contrast ratio between an element's computed color and the effective fill
     * behind it: its own background-color, or - where that is fully transparent, like
     * a details panel's tag key - the nearest ancestor's.
     */
    private double contrastRatio(String selector) {
        @SuppressWarnings("unchecked")
        List<String> inkAndFill = (List<String>) page.evaluate("""
                (sel) => {
                    const start = document.querySelector(sel);
                    for (let el = start; el; el = el.parentElement) {
                        const fill = getComputedStyle(el).backgroundColor;
                        const c = fill.match(/\\d+(\\.\\d+)?/g).map(Number);
                        if (c.length < 4 || c[3] > 0) return [getComputedStyle(start).color, fill];
                    }
                    throw new Error('no opaque background behind ' + sel);
                }
                """, selector);
        return ColourVision.contrastRatio(inkAndFill.get(0), inkAndFill.get(1));
    }

    private String backgroundColor(String selector) {
        return (String) page.evalOnSelector(selector, "el => getComputedStyle(el).backgroundColor");
    }

    /** A computed colour as 0-255 red, green, blue and alpha, read back through a canvas so any colour syntax parses. */
    @SuppressWarnings("unchecked")
    private List<Number> rgba(String cssColour) {
        return (List<Number>) page.evaluate("""
                colour => {
                    const context = document.createElement('canvas').getContext('2d', {willReadFrequently: true});
                    context.fillStyle = colour;
                    context.fillRect(0, 0, 1, 1);
                    return Array.from(context.getImageData(0, 0, 1, 1).data);
                }
                """, cssColour);
    }

    private String backgroundImage(String selector) {
        return (String) page.evalOnSelector(selector, "el => getComputedStyle(el).backgroundImage");
    }

    private String iconColor(String selector) {
        return (String) page.evalOnSelector(selector, "el => getComputedStyle(el).color");
    }

    /** Moves the pointer clear of every button and waits for the resting paint. */
    private void awaitResting(String selector) {
        page.mouse().move(0, 0);
        awaitSettledPaint(selector, false);
    }

    /** Hovers {@code selector} and waits for its hover cue to finish. */
    private void awaitHovered(String selector) {
        page.hover(selector);
        awaitSettledPaint(selector, true);
    }

    /**
     * Waits until the element is in the wanted hover state and every transition it started has
     * finished, so the read that follows sees the end state - .pk-btn transitions both its
     * background-color and its filter over 0.2s.
     *
     * <p>Equal consecutive reads are not proof of a settled paint: a transition that has not
     * advanced between two samples - one whose hover style has not landed yet, or one starved of
     * frames - satisfies that just as well as a finished one. The cue's own starting value is
     * brightness(1), which renders as the untouched fill, so sampling there makes the hovered
     * fill compare equal to the resting one.
     */
    private void awaitSettledPaint(String selector, boolean hovered) {
        page.evalOnSelector(selector, """
                async (el, hovered) => {
                    const deadline = Date.now() + 5000;
                    while (Date.now() < deadline) {
                        if (el.matches(':hover') === hovered) {
                            // finished rejects on a transition a later style change replaces, and
                            // never resolves while the timeline is starved, so the deadline rather
                            // than the promise bounds this wait.
                            const done = Promise.all(el.getAnimations().map(a => a.finished.catch(() => {})));
                            await Promise.race([done, new Promise(r => setTimeout(r, deadline - Date.now()))]);
                            if (el.matches(':hover') === hovered && el.getAnimations().length === 0) return;
                        }
                        await new Promise(resolve => setTimeout(resolve, 50));
                    }
                    throw new Error('paint never settled: hover=' + el.matches(':hover')
                            + ' filter=' + getComputedStyle(el).filter);
                }
                """, hovered);
    }

    /**
     * The ink/fill pair as actually rendered: a brightness() filter - the pressed-button
     * hover cue - multiplies every channel of ink and fill alike in sRGB space (the CSS
     * shorthand filters operate in sRGB, clamped at white), which the computed color/
     * backgroundColor that {@link #contrastRatio} reads never reflects.
     */
    private RenderedInkAndFill renderedInkAndFill(String selector) {
        @SuppressWarnings("unchecked")
        Map<String, Object> computed = (Map<String, Object>) page.evaluate("""
                (sel) => {
                    const style = getComputedStyle(document.querySelector(sel));
                    const brightness = style.filter.match(/brightness\\((\\d*\\.?\\d+)\\)/);
                    return {ink: style.color, fill: style.backgroundColor, brightness: brightness ? Number(brightness[1]) : 1};
                }
                """, selector);
        double brightness = ((Number) computed.get("brightness")).doubleValue();
        double[] ink = brightened(ColourVision.channels((String) computed.get("ink")), brightness);
        double[] fill = brightened(ColourVision.channels((String) computed.get("fill")), brightness);
        return new RenderedInkAndFill(Arrays.stream(fill).boxed().toList(), ColourVision.contrastRatio(ink, fill));
    }

    /** What a brightness() filter does to a colour: every sRGB channel scaled, clamped at white. */
    private static double[] brightened(double[] channels, double factor) {
        return Arrays.stream(channels)
                .map(channel -> Math.min(255, channel * factor))
                .toArray();
    }

    /** The fill's rendered channels, and its contrast ratio with the rendered ink. */
    private record RenderedInkAndFill(List<Double> fill, double contrastRatio) {}

    @Test
    void badgeVariantsUseTheirSemanticColours() {
        openFixture();

        String ok = (String) page.evalOnSelector("#badge-ok", "el => getComputedStyle(el).backgroundColor");
        String error = (String) page.evalOnSelector("#badge-error", "el => getComputedStyle(el).backgroundColor");

        assertThat(ok).isNotEqualTo(error);
        assertThat(ok).isNotEqualTo("rgba(0, 0, 0, 0)");
    }

    /**
     * .pk-btn sets every other text property but not font-family, so without one a button
     * renders in the UA's own button font instead of the page's.
     */
    @Test
    void buttonsRenderInTheUiFont() {
        openFixture();

        String buttonFont = (String) page.evalOnSelector("#btn-pressed", "el => getComputedStyle(el).fontFamily");
        String parentFont =
                (String) page.evalOnSelector("#btn-pressed", "el => getComputedStyle(el.parentElement).fontFamily");

        assertThat(buttonFont).isEqualTo(parentFont);
    }

    /**
     * Every badge variant's ink/fill pair must clear WCAG AA's 4.5:1 in BOTH themes,
     * measured from the resolved styles rather than pinned hexes so a future palette
     * tweak that regresses one variant fails here instead of in a screenshot.
     */
    @Test
    void badgeVariantInkClearsAaContrastInBothThemes() {
        openFixture();

        for (String theme : List.of("light", "dark")) {
            page.evaluate("t => document.documentElement.setAttribute('data-theme', t)", theme);
            for (String badge : List.of(
                    "badge-ok",
                    "badge-warn",
                    "badge-error",
                    "badge-error-soft",
                    "badge-info",
                    "badge-strong",
                    "badge-muted")) {
                assertThat(contrastRatio("#" + badge))
                        .as("%s ink/fill contrast (%s theme)", badge, theme)
                        .isGreaterThanOrEqualTo(4.5);
            }
        }
    }

    /**
     * The trace-detail overlay renders ink of its own - the row-count chips, the error chip
     * (fixed to an open row's own ground, .pk-gantt-name, the way spans.js actually places
     * it) and the details panel's error, tag keys and values - and tabStrip() its count
     * pill; each owes the same 4.5:1 as a badge in both themes. The tag key doubles as the
     * guard for muted ink on the panel's --pk-bg-alt ground. The SQL view's token colours are
     * measured on the code block's own {@code --pk-bg} ground.
     */
    @Test
    void traceDetailInkClearsAaContrastInBothThemes() {
        openFixture();

        for (String theme : List.of("light", "dark")) {
            page.evaluate("t => document.documentElement.setAttribute('data-theme', t)", theme);
            for (String pill : List.of(
                    "span-row-count",
                    "query-rows",
                    "span-error",
                    "span-error-chip",
                    "span-tag-key",
                    "span-tag-value",
                    "tab-count",
                    "sql-keyword",
                    "sql-string",
                    "sql-punctuation",
                    "sql-number",
                    "sql-operator",
                    "sql-placeholder",
                    "sql-comment")) {
                assertThat(contrastRatio("#" + pill))
                        .as("%s ink/fill contrast (%s theme)", pill, theme)
                        .isGreaterThanOrEqualTo(4.5);
            }
        }
    }

    /**
     * A span's call type sets its icon's ink and its bar's fill. Background takes app code's grey
     * and is told apart by its striped bar and its icon's shape. The two differ where a small
     * stroke needs more contrast than a wide bar: INCOMING's icon takes the text-tuned
     * --pk-primary-text while its bar keeps the plain --pk-primary, and the legend and every row
     * share the one icon rule (components.css). Reading only elements with their own colour
     * (never a transitioning ancestor) keeps the sweep free of a transition race.
     */
    @Test
    void callTypeIconsUseDistinctTokens() {
        openFixture();
        Map<String, String> iconTokens = Map.of(
                "incoming", "--pk-primary-text",
                "outgoing", "--pk-purple",
                "sql", "--pk-info-text",
                "data-store", "--pk-pink",
                "messaging", "--pk-success-text",
                "background", "--pk-text-muted",
                "app-code", "--pk-text-muted");

        for (String theme : List.of("light", "dark")) {
            page.evaluate("t => document.documentElement.setAttribute('data-theme', t)", theme);
            iconTokens.forEach((type, token) -> {
                assertThat(resolvedVar(null, token))
                        .as("%s resolves (%s theme)", token, theme)
                        .isNotEqualTo("rgba(0, 0, 0, 0)");
                assertThat(iconColor("#type-icon-" + type))
                        .as("%s icon reads %s (%s theme)", type, token, theme)
                        .isEqualTo(resolvedVar(null, token));
            });
            assertThat(backgroundColor("#type-bar-incoming"))
                    .as("incoming bar keeps the plain fill the icon deliberately does not use (%s theme)", theme)
                    .isEqualTo(resolvedVar(null, "--pk-primary"));
            assertThat(iconTokens.keySet().stream()
                            .map(type -> iconColor("#type-icon-" + type))
                            .distinct())
                    .as("six icon inks, background sharing app code's (%s theme)", theme)
                    .hasSize(6);
        }
    }

    /**
     * The call types sit side by side in one tree and differ by their fill (and icon shape), so
     * the six solid fills must stay apart for a reader with any of the three dichromacies, in
     * both themes: every pair by CIEDE2000 6.0 or more (measured floor 6.68, the lowest pair of
     * the old tokens), the SQL/data store pair, both calls to a database, by 12.
     * BACKGROUND is the deliberate exception: diagonal stripes of APP_CODE's grey, so it differs
     * by pattern and not by colour. Its stripes keep 3:1 against every surface (WCAG 1.4.11)
     * and the gaps between them leave the track bare.
     */
    @Test
    void callTypeFillsStayApartForColourBlindReaders() {
        openFixture();
        List<String> types = List.of("incoming", "outgoing", "sql", "data-store", "messaging", "app-code");

        for (String theme : List.of("light", "dark")) {
            page.evaluate("t => document.documentElement.setAttribute('data-theme', t)", theme);
            for (ColourVision.Deficiency deficiency : ColourVision.Deficiency.values()) {
                for (int first = 0; first < types.size(); first++) {
                    for (int second = first + 1; second < types.size(); second++) {
                        String firstFill = backgroundColor("#type-bar-" + types.get(first));
                        String secondFill = backgroundColor("#type-bar-" + types.get(second));
                        assertThat(ColourVision.difference(firstFill, secondFill, deficiency))
                                .as(
                                        "%s %s vs %s %s under %s (%s theme)",
                                        types.get(first), firstFill, types.get(second), secondFill, deficiency, theme)
                                .isGreaterThanOrEqualTo(6.0);
                    }
                }
                assertThat(ColourVision.difference(
                                backgroundColor("#type-bar-sql"), backgroundColor("#type-bar-data-store"), deficiency))
                        .as("sql vs data store under %s (%s theme)", deficiency, theme)
                        .isGreaterThanOrEqualTo(12.0);
            }

            String appCode = backgroundColor("#type-bar-app-code");
            String stripes = backgroundImage("#type-bar-background");
            assertThat(backgroundImage("#type-bar-app-code"))
                    .as("app code is solid (%s theme)", theme)
                    .isEqualTo("none");
            assertThat(backgroundColor("#type-bar-background"))
                    .as("background paints no solid fill (%s theme)", theme)
                    .isEqualTo("rgba(0, 0, 0, 0)");
            assertThat(stripes)
                    .as("background is diagonal stripes (%s theme)", theme)
                    .startsWith("repeating-linear-gradient(135deg, " + appCode);
            assertThat(stripes)
                    .as("the stripes leave gaps, so the track shows between them (%s theme)", theme)
                    .contains("rgba(0, 0, 0, 0)");
            for (String surface : List.of("--pk-bg", "--pk-bg-alt", "--pk-bg-hover")) {
                assertThat(ColourVision.contrastRatio(appCode, resolvedVar(null, surface)))
                        .as("background stripes %s on %s (%s theme)", appCode, surface, theme)
                        .isGreaterThanOrEqualTo(3.0);
            }
        }
    }

    /**
     * A bar the call-type filter keeps only as the way to a match is still the span's duration and
     * its details switch, so it keeps 3:1 on its track (WCAG 1.4.11), resting and hovered. It is a
     * faded fill of the span's own colour; the fill alone falls well short of that, so a 1px edge in the
     * type's icon ink (the thin-stroke token) carries the boundary. Its label is dimmed.
     */
    @Test
    void aContextBarIsAFadedOwnColourFillWhoseEdgeKeepsThreeToOneOnItsTrack() {
        openFixture();
        // type -> {edge token, fill token}: the edge is the icon ink where a type has one
        Map<String, List<String>> tokens = new LinkedHashMap<>();
        tokens.put("background", List.of("--pk-text-muted", "--pk-text-muted"));
        tokens.put("incoming", List.of("--pk-primary-text", "--pk-primary"));
        tokens.put("outgoing", List.of("--pk-purple", "--pk-purple"));
        tokens.put("sql", List.of("--pk-info-text", "--pk-info"));
        tokens.put("data-store", List.of("--pk-pink", "--pk-pink"));
        tokens.put("messaging", List.of("--pk-success-text", "--pk-success"));
        tokens.put("app-code", List.of("--pk-text-muted", "--pk-text-muted"));

        for (String theme : List.of("light", "dark")) {
            page.evaluate("t => document.documentElement.setAttribute('data-theme', t)", theme);
            tokens.forEach((type, pair) -> {
                String bar = "#context-bar-" + type;
                String edge = (String) page.evalOnSelector(bar, "el => getComputedStyle(el).boxShadow");
                assertThat(edge)
                        .as("%s edge is its type's icon ink (%s theme)", type, theme)
                        .startsWith(resolvedVar(null, pair.get(0)));
                // the fade is the fill itself, or the ink of a background bar's stripes
                String image = backgroundImage(bar);
                String fadedColour;
                if ("background".equals(type)) {
                    Matcher stripes = Pattern.compile(
                                    "^repeating-linear-gradient\\(135deg, (color\\([^)]*\\)|rgba?\\([^)]*\\))")
                            .matcher(image);
                    assertThat(stripes.find())
                            .as("background context bar is faded stripes, not %s (%s theme)", image, theme)
                            .isTrue();
                    fadedColour = stripes.group(1);
                    assertThat(backgroundColor(bar)).isEqualTo("rgba(0, 0, 0, 0)");
                } else {
                    assertThat(image)
                            .as("%s context bar is a flat fill (%s theme)", type, theme)
                            .isEqualTo("none");
                    fadedColour = backgroundColor(bar);
                }
                List<Number> fill = rgba(fadedColour);
                List<Number> own = rgba(resolvedVar(null, pair.get(1)));
                assertThat(fill.get(3).doubleValue())
                        .as("%s fill is faded (%s theme)", type, theme)
                        .isStrictlyBetween(0.0, 128.0);
                for (int channel = 0; channel < 3; channel++) {
                    assertThat(fill.get(channel).doubleValue())
                            .as("%s fill channel %d is its own colour (%s theme)", type, channel, theme)
                            .isCloseTo(own.get(channel).doubleValue(), within(4.0));
                }
                assertThat(page.evalOnSelector(bar, "el => getComputedStyle(el).opacity"))
                        .isEqualTo("1");
                for (String track : List.of("--pk-bg-alt", "--pk-bg-hover")) {
                    assertThat(ColourVision.contrastRatio(edge, resolvedVar(null, track)))
                            .as("%s edge %s on %s (%s theme)", type, edge, track, theme)
                            .isGreaterThanOrEqualTo(3.0);
                }
            });
            assertThat(iconColor("#context-label"))
                    .as("a context label is dimmed (%s theme)", theme)
                    .isEqualTo(resolvedVar(null, "--pk-text-muted"))
                    .isNotEqualTo(iconColor("#match-label"));
        }
    }

    /**
     * A row count is a fact about the query, not a verdict, so the Queries tab's count
     * takes the span tree's neutral chip instead of its own success-green text.
     */
    @Test
    void queryRowCountsRenderAsTheSpanTreesNeutralChip() {
        openFixture();

        assertThat(backgroundColor("#query-rows")).isEqualTo(backgroundColor("#span-row-count"));
        String queryColor = (String) page.evalOnSelector("#query-rows", "el => getComputedStyle(el).color");
        String spanColor = (String) page.evalOnSelector("#span-row-count", "el => getComputedStyle(el).color");
        assertThat(queryColor).isEqualTo(spanColor);
    }

    @Test
    void collapsedGroupListIsNotVisible() {
        openFixture();

        assertThat(page.isVisible("#group-list")).isFalse();
    }

    @Test
    void groupHeaderShowsAFocusVisibleOutline() {
        openFixture();

        page.focus("#group-header");
        String outlineStyle = (String) page.evalOnSelector("#group-header", "el => getComputedStyle(el).outlineStyle");
        String outlineWidth = (String) page.evalOnSelector("#group-header", "el => getComputedStyle(el).outlineWidth");

        // Chromium already draws its own default focus ring (1px "auto" outline) on a
        // plain <button> with no CSS at all, so "not none" alone can't fail on this
        // deliverable. .pk-group__header:focus-visible authors a specific 2px solid
        // outline, which is what actually needs pinning.
        assertThat(outlineStyle).isEqualTo("solid");
        assertThat(outlineWidth).isEqualTo("2px");

        // page.focus() alone happens to satisfy Chromium's :focus-visible heuristic on
        // this build, same as a real Tab keypress, but that's a heuristic, not a spec
        // guarantee. Pin the other side too: a real mouse click on a fresh page must
        // NOT produce the outline above, or this test could stop discriminating without
        // ever failing.
        openFixture();
        page.click("#group-header");
        String clickedOutlineStyle =
                (String) page.evalOnSelector("#group-header", "el => getComputedStyle(el).outlineStyle");
        assertThat(clickedOutlineStyle).isEqualTo("none");
    }

    /** The width comes from the fixture's own inline style; the clip and the colour are the sheet's. */
    @Test
    void meterFillIsClippedByItsTrackAndColouredByItsVariant() {
        openFixture();

        String baseColor =
                (String) page.evalOnSelector("#meter-fill-base", "el => getComputedStyle(el).backgroundColor");
        String dangerColor =
                (String) page.evalOnSelector("#meter-fill-danger", "el => getComputedStyle(el).backgroundColor");
        assertThat(dangerColor).isNotEqualTo(baseColor);

        String overflow = (String) page.evalOnSelector("#meter-danger", "el => getComputedStyle(el).overflow");
        assertThat(overflow).isEqualTo("hidden");
    }

    /**
     * DISTRIBUTION_SUMMARY, the longest meter type and one no testing-app meter carries, fits its
     * badge column whole.
     */
    @Test
    void theLongestMeterTypeBadgeFitsItsColumn() {
        openFixture();

        assertThat(meterTypeBadgesOutsideTheirColumn("#meter-group")).isEmpty();
    }

    /**
     * Pressed buttons are excluded from the generic hover fill swap (their fill IS their
     * state - see components.css), so they carry a hover cue of their own: a per-theme
     * brightness() filter that shifts ink and fill together instead of swapping the fill
     * out from under its ink. The cue must actually show (the rendered fill changes) and
     * the rendered pairing must still clear AA's 4.5:1 in every combination - the green
     * selection fill and the unmask toggle's danger fill, resting and hovered, both themes.
     */
    @Test
    void pressedButtonsShowAHoverCueAndKeepAaContrastInBothThemes() {
        openFixture();

        for (String theme : List.of("light", "dark")) {
            page.evaluate("t => document.documentElement.setAttribute('data-theme', t)", theme);
            for (String button : List.of("#btn-pressed", "#unmask-pressed")) {
                awaitResting(button);
                RenderedInkAndFill resting = renderedInkAndFill(button);
                assertThat(resting.contrastRatio())
                        .as("%s resting ink/fill contrast (%s theme)", button, theme)
                        .isGreaterThanOrEqualTo(4.5);

                awaitHovered(button);
                RenderedInkAndFill hovered = renderedInkAndFill(button);
                assertThat(hovered.fill())
                        .as("%s hover shifts the rendered fill (%s theme)", button, theme)
                        .isNotEqualTo(resting.fill());
                assertThat(hovered.contrastRatio())
                        .as("%s hovered ink/fill contrast (%s theme)", button, theme)
                        .isGreaterThanOrEqualTo(4.5);
            }
        }
    }

    /**
     * The Environment/Config secrets toggle's pressed state pairs the --pk-danger fill
     * with the --pk-on-danger ink (dashboard.css, per the palette's fill/ink rule). That
     * pairing must hold in every state the button can be in - resting AND hovered, light
     * AND dark: components.css's generic .pk-btn hover rule outranks the pressed rule by
     * specificity, so an unguarded hover swaps the danger fill for the neutral
     * --pk-bg-hover while the ink stays --pk-on-danger - white on near-white in the
     * light theme, dark-on-dark in the dark one.
     */
    @Test
    void pressedSecretsToggleKeepsItsDangerFillAndReadableInkInEveryState() {
        openFixture();

        for (String theme : List.of("light", "dark")) {
            page.evaluate("t => document.documentElement.setAttribute('data-theme', t)", theme);
            awaitResting("#unmask-pressed");

            assertThat(backgroundColor("#unmask-pressed"))
                    .as("resting fill is --pk-danger (%s theme)", theme)
                    .isEqualTo(resolvedVar(null, "--pk-danger"));
            assertThat(contrastRatio("#unmask-pressed"))
                    .as("resting ink/fill contrast (%s theme)", theme)
                    .isGreaterThanOrEqualTo(4.5);

            awaitHovered("#unmask-pressed");

            assertThat(backgroundColor("#unmask-pressed"))
                    .as("hovered fill stays --pk-danger (%s theme)", theme)
                    .isEqualTo(resolvedVar(null, "--pk-danger"));
            assertThat(contrastRatio("#unmask-pressed"))
                    .as("hovered ink/fill contrast (%s theme)", theme)
                    .isGreaterThanOrEqualTo(4.5);
        }
    }

    @Test
    void selectedTabIsVisuallyDistinctFromUnselected() {
        openFixture();

        String selectedColor = (String) page.evalOnSelector("#tab-selected", "el => getComputedStyle(el).color");
        String unselectedColor = (String) page.evalOnSelector("#tab-unselected", "el => getComputedStyle(el).color");
        String selectedBorder =
                (String) page.evalOnSelector("#tab-selected", "el => getComputedStyle(el).borderBottomColor");
        String unselectedBorder =
                (String) page.evalOnSelector("#tab-unselected", "el => getComputedStyle(el).borderBottomColor");

        assertThat(selectedColor).isNotEqualTo(unselectedColor);
        assertThat(selectedBorder).isNotEqualTo(unselectedBorder);
    }
}

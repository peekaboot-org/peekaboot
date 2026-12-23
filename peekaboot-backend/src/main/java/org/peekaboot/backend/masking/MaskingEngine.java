package org.peekaboot.backend.masking;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * Decides whether a value is sensitive and what its masked form looks like.
 *
 * <p>Two independent rule kinds:
 * <ul>
 *     <li><b>Key-name rules</b> - if the key (a property name, a header name, ...) names
 *     something structurally sensitive (a password, a token, ...), the whole value is
 *     replaced.</li>
 *     <li><b>Value rules</b> - high-precision, provider-prefixed patterns that catch a
 *     credential embedded in a value under an innocuous key (a JDBC URL's password, a
 *     bearer token in a header, a key pasted into SQL text). Only the matched span is
 *     replaced, so the rest of the value stays useful.</li>
 * </ul>
 *
 * <p>Deliberately shaped so a caller with no key at all (SQL text, a log line) can still
 * run the value rules via {@link #maskValue(String)}; a caller with a key/value pair -
 * a property or an HTTP header - uses {@link #mask(String, String)}, which checks the key
 * first and falls back to the value rules only when the key itself isn't sensitive.
 *
 * <p>Pure logic: no Spring wiring, no I/O, no state beyond the compiled rules in
 * {@link MaskingRules} and, when the application renames its session cookie, one more value
 * rule for that name as a path parameter.
 */
public final class MaskingEngine {

    /**
     * The literal every masked value is replaced with - Spring's own mask
     * ({@code org.springframework.boot.actuate.endpoint.Sanitizer}). Published to the frontend
     * as {@code Features.maskLiteral} and in the dev toolbar's data blob.
     */
    public static final String MASK_LITERAL = "******";

    // Compiled once: tokenize runs once per matchable form of every key on every refresh (twice
    // when the key has a camelCase boundary), and neither expression takes String's
    // single-character fast path.
    // Declared ahead of the token rules below, whose static initialisation already tokenizes.
    private static final Pattern CAMEL_CASE_BOUNDARY = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])");
    private static final Pattern KEY_SEPARATORS = Pattern.compile("[^a-z0-9]+");
    private static final Pattern MARK_AND_FORMAT_CHARACTERS = Pattern.compile("[\\p{M}\\p{Cf}]");
    private static final Pattern CONTROL_CHARACTERS = Pattern.compile("\\p{Cc}");

    // Indexed by first token so one walk over a key's tokens finds every rule that can start there.
    private static final Map<String, List<List<String>>> KEY_NAME_TOKEN_RULES_BY_FIRST_TOKEN =
            Map.copyOf(MaskingRules.KEY_NAME_RULES.stream()
                    .map(rule -> tokenize(rule, true))
                    .filter(ruleTokens -> !ruleTokens.isEmpty())
                    .collect(Collectors.groupingBy(List::getFirst, Collectors.toUnmodifiableList())));

    private static final Set<List<String>> WHOLE_KEY_NAME_TOKEN_RULES = MaskingRules.WHOLE_KEY_NAME_RULES.stream()
            .map(rule -> tokenize(rule, true))
            .collect(Collectors.toUnmodifiableSet());

    private final List<MaskingRules.ValuePattern> valuePatterns;

    public MaskingEngine() {
        this(MaskingRules.valuePatterns(null));
    }

    /**
     * @param sessionCookieName the name the servlet container gives the session id in a URL path
     *     parameter ({@code ;name=id}) besides {@code jsessionid}, or null for the default
     */
    public MaskingEngine(@Nullable String sessionCookieName) {
        this(MaskingRules.valuePatterns(sessionCookieName));
    }

    private MaskingEngine(List<MaskingRules.ValuePattern> valuePatterns) {
        this.valuePatterns = List.copyOf(valuePatterns);
    }

    /** An engine checking {@code valuePatterns} in place of the ones {@link MaskingRules} assembles. */
    static MaskingEngine withValuePatterns(List<MaskingRules.ValuePattern> valuePatterns) {
        return new MaskingEngine(valuePatterns);
    }

    /**
     * True if {@code key} names something structurally sensitive. Matched
     * case-insensitively on whole tokens of its {@linkplain MatchableKey matchable forms},
     * never substrings, so "passwordless" stays distinct from "password". The key is
     * tokenized camelCase-aware for "clientSecret" and, when it has a camelCase boundary,
     * also separator-only (see {@link #tokenize}) for an inconsistently cased "CredenTials".
     * Order: exact-spelling exceptions ({@link MaskingRules#KEY_NAME_EXCEPTIONS}, "PWD"),
     * then {@link MaskingRules#KEY_NAME_RULES} tokens anywhere in the key, then
     * {@link MaskingRules#WHOLE_KEY_NAME_RULES} as the entire key ("cookie"), then
     * {@link MaskingRules#SPRING_SANITIZER_KEY_PATTERNS}. A key ending in
     * {@link MaskingRules#ENDPOINT_KEY_SUFFIXES} skips the two vocabularies.
     */
    public boolean isSensitiveKey(String key) {
        return key != null
                && !key.isBlank()
                && !MaskingRules.KEY_NAME_EXCEPTIONS.contains(key)
                && MatchableKey.of(key).anyFormMatches(MaskingEngine::matchesKeyNameRules);
    }

    /**
     * True if {@code key}, a JDBC connection param's name, names a secret: by the key-name
     * rules, or by holding one of {@link MaskingRules#CONNECTION_PARAM_SECRET_WORDS} anywhere.
     * The PWD exemption is for the shell's variable, never a param.
     */
    public boolean isSensitiveConnectionParam(String key) {
        return key != null && namesAConnectionParamSecret(MatchableKey.of(key));
    }

    /**
     * The secret words are looked for in the joined form only: it holds every word the
     * separated form does, since removing a separator cannot break a word apart.
     */
    private static boolean namesAConnectionParamSecret(MatchableKey key) {
        String lowerCaseKey = key.joined().toLowerCase(Locale.ROOT);
        return MaskingRules.CONNECTION_PARAM_SECRET_WORDS.stream().anyMatch(lowerCaseKey::contains)
                || key.anyFormMatches(MaskingEngine::matchesKeyNameRules);
    }

    /**
     * A key in the two forms the rules read. Both are NFKD-decomposed with every mark and
     * format character removed, so an accent, a variation selector, a joiner, a long s
     * (U+017F) or a fullwidth letter cannot hide a rule word. They differ in control
     * characters: {@code separated} reads each as a separator, as "app.my&lt;TAB&gt;password"
     * always was, and {@code joined} removes it, so "passw&lt;NUL&gt;ord" reads as "password".
     * Only matching uses them; a shown key keeps its original text.
     */
    record MatchableKey(String separated, String joined) {

        static MatchableKey of(String key) {
            if (isPrintableAscii(key)) {
                return new MatchableKey(key, key);
            }
            String folded = MARK_AND_FORMAT_CHARACTERS
                    .matcher(Normalizer.normalize(key, Normalizer.Form.NFKD))
                    .replaceAll("");
            return new MatchableKey(
                    CONTROL_CHARACTERS.matcher(folded).replaceAll(" "),
                    CONTROL_CHARACTERS.matcher(folded).replaceAll(""));
        }

        /** True if {@code rule} matches either form; a key with no control character is tested once. */
        boolean anyFormMatches(Predicate<String> rule) {
            return rule.test(separated) || (!joined.equals(separated) && rule.test(joined));
        }

        private static boolean isPrintableAscii(String key) {
            for (int i = 0; i < key.length(); i++) {
                char c = key.charAt(i);
                if (c < ' ' || c > '~') {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * The key-name rules without the exact-spelling exceptions: those exempt a whole key
     * such as the shell's PWD variable, not a parameter name found inside a value.
     */
    private static boolean matchesKeyNameRules(String key) {
        List<String> camelAwareTokens = tokenize(key, true);
        if (namesAnEndpoint(camelAwareTokens)) {
            return matchesAnySanitizerPattern(key);
        }
        // Without a camelCase boundary both tokenizations are equal, so the second walk would repeat the first.
        return matchesTokenRules(camelAwareTokens)
                || (hasCamelCaseBoundary(key) && matchesTokenRules(tokenize(key, false)))
                || matchesAnySanitizerPattern(key);
    }

    private static boolean matchesTokenRules(List<String> tokens) {
        return containsAnyRule(tokens) || WHOLE_KEY_NAME_TOKEN_RULES.contains(tokens);
    }

    /**
     * True when the key's last token is one of {@link MaskingRules#ENDPOINT_KEY_SUFFIXES}.
     * The Spring Sanitizer patterns still decide such a key, because they match a whole
     * key rather than a vocabulary: a vcap.services binding's URI carries that binding's
     * own password.
     */
    private static boolean namesAnEndpoint(List<String> tokens) {
        return !tokens.isEmpty() && MaskingRules.ENDPOINT_KEY_SUFFIXES.contains(tokens.getLast());
    }

    private static boolean containsAnyRule(List<String> tokens) {
        for (int start = 0; start < tokens.size(); start++) {
            List<List<String>> candidates = KEY_NAME_TOKEN_RULES_BY_FIRST_TOKEN.get(tokens.get(start));
            if (candidates == null) {
                continue;
            }
            for (List<String> ruleTokens : candidates) {
                if (ruleMatchesAt(tokens, start, ruleTokens)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The first token is already known to match: the index looked the rule up by it. */
    private static boolean ruleMatchesAt(List<String> tokens, int start, List<String> ruleTokens) {
        if (ruleTokens.size() > tokens.size() - start) {
            return false;
        }
        for (int offset = 1; offset < ruleTokens.size(); offset++) {
            if (!tokens.get(start + offset).equals(ruleTokens.get(offset))) {
                return false;
            }
        }
        return true;
    }

    /** True where {@link #CAMEL_CASE_BOUNDARY} would split: a lower-case letter or digit, then an upper-case letter. */
    private static boolean hasCamelCaseBoundary(String key) {
        for (int i = 1; i < key.length(); i++) {
            if (isAsciiUpperCase(key.charAt(i))
                    && (isAsciiLowerCase(key.charAt(i - 1)) || isAsciiDigit(key.charAt(i - 1)))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAsciiUpperCase(char c) {
        return c >= 'A' && c <= 'Z';
    }

    private static boolean isAsciiLowerCase(char c) {
        return c >= 'a' && c <= 'z';
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean matchesAnySanitizerPattern(String key) {
        for (Pattern pattern : MaskingRules.SPRING_SANITIZER_KEY_PATTERNS) {
            if (pattern.matcher(key).find()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Masks {@code value} for the given {@code key}. A sensitive key masks the value
     * outright; an innocuous (or absent, {@code null}) key falls back to
     * {@link #maskValue(String)}, so a credential embedded under a harmless key name -
     * a JDBC URL under {@code spring.datasource.url} - is still caught.
     */
    public String mask(String key, String value) {
        return masked(key, value, false);
    }

    /**
     * Masks a Spring property's {@code value} for its {@code key}, as {@link #mask(String, String)}
     * does, except that the value rules run as {@link #maskPropertyValue(String)}. Returns
     * {@code value} verbatim when {@code unmask} is true. The decision is made once upstream
     * ({@code peekaboot.unmasking.enabled} and the request's {@code unmask} parameter, see
     * {@code ActuatorInsightsService.insightsFor}) and threaded down; every other caller uses
     * {@link #mask(String, String)} and always masks.
     */
    public String maskProperty(String key, String value, boolean unmask) {
        return unmask ? value : masked(key, value, true);
    }

    private String masked(String key, String value, boolean propertyValue) {
        if (value == null) {
            return null;
        }
        if (isSensitiveKey(key)) {
            return MASK_LITERAL;
        }
        return maskValue(value, propertyValue);
    }

    /**
     * {@link #maskValue(String)} for a Spring property's value, where a URL parameter's name
     * is judged as a JDBC connection param ({@link #isSensitiveConnectionParam(String)}): a
     * {@code spring.datasource.url} carries the same params the connection does, so
     * "?sslpassword=" masks there as it does on the connection. Every other value, a request
     * path or a log line, keeps the whole-token key rules, so "?keyword=" stays readable.
     */
    public String maskPropertyValue(String value) {
        return maskValue(value, true);
    }

    /**
     * Masks a raw, still-encoded query string per parameter rather than treating it as
     * one opaque string - a whole-string regex could not tell a sensitive value from the
     * rest of the string without false positives/negatives. Each pair is decoded, masked
     * via the same {@link #mask(String, String)} rule as everywhere else, and re-encoded;
     * a bare flag with no "=" (e.g. "?debug") is passed through unchanged since it
     * carries no value to mask. A pair whose percent-encoding cannot be decoded cannot be
     * judged either, so its value is masked and the pair kept.
     */
    public @Nullable String maskQueryString(@Nullable String queryString) {
        return maskQueryString(queryString, (rawKey, decoded) -> {});
    }

    /** Receives each pair of a query string as {@link #maskQueryString(String, QueryPairs)} masks it. */
    @FunctionalInterface
    public interface QueryPairs {

        /**
         * A bare flag arrives with an empty value; {@code decoded} is null for a pair or flag whose
         * percent-encoding cannot be decoded.
         */
        void pair(String rawKey, @Nullable DecodedPair decoded);
    }

    /** A query pair decoded, with its value as {@link #mask(String, String)} masks it. */
    public record DecodedPair(String key, String value, String maskedValue) {}

    /**
     * {@link #maskQueryString(String)}, handing each pair to {@code pairs} in order so a
     * caller that needs the decoded pairs too does not mask the string a second time.
     */
    public @Nullable String maskQueryString(@Nullable String queryString, QueryPairs pairs) {
        if (queryString == null || queryString.isBlank()) {
            return queryString;
        }
        String[] parts = queryString.split("&", -1);
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                result.append('&');
            }
            String pair = parts[i];
            int equalsIndex = pair.indexOf('=');
            if (equalsIndex < 0) {
                result.append(pair);
                pairs.pair(pair, decodeAndMask(pair, ""));
                continue;
            }
            String rawKey = pair.substring(0, equalsIndex);
            String rawValue = pair.substring(equalsIndex + 1);
            DecodedPair decoded = decodeAndMask(rawKey, rawValue);
            if (decoded == null) {
                result.append(rawKey).append('=').append(MASK_LITERAL);
            } else {
                result.append(URLEncoder.encode(decoded.key(), StandardCharsets.UTF_8))
                        .append('=')
                        .append(URLEncoder.encode(decoded.maskedValue(), StandardCharsets.UTF_8));
            }
            pairs.pair(rawKey, decoded);
        }
        return result.toString();
    }

    private @Nullable DecodedPair decodeAndMask(String rawKey, String rawValue) {
        try {
            String key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
            String value = URLDecoder.decode(rawValue, StandardCharsets.UTF_8);
            return new DecodedPair(key, value, mask(key, value));
        } catch (IllegalArgumentException malformedEncoding) {
            return null;
        }
    }

    /**
     * Runs the value rules against {@code value} with no key in play at all - a bare
     * value such as SQL text or a log line. Masks only the matched span(s); the rest of
     * the value is returned untouched.
     */
    public String maskValue(String value) {
        return maskValue(value, false);
    }

    private String maskValue(String value, boolean propertyValue) {
        if (value == null || value.isEmpty()) {
            return value;
        }

        List<int[]> spans = sensitiveSpans(value, propertyValue);
        if (spans.isEmpty()) {
            return value;
        }

        spans.sort(Comparator.comparingInt(span -> span[0]));
        StringBuilder result = new StringBuilder();
        int cursor = 0;
        for (int[] span : merged(spans)) {
            result.append(value, cursor, span[0]).append(MASK_LITERAL);
            cursor = span[1];
        }
        result.append(value, cursor, value.length());
        return result.toString();
    }

    /**
     * {@code sortedSpans} with every span that starts before the previous one ends folded
     * into it, so a partial overlap masks through to the later end. Spans that only touch
     * stay apart.
     */
    private static List<int[]> merged(List<int[]> sortedSpans) {
        List<int[]> merged = new ArrayList<>();
        for (int[] span : sortedSpans) {
            if (!merged.isEmpty() && span[0] < merged.getLast()[1]) {
                int[] previous = merged.removeLast();
                merged.add(new int[] {previous[0], Math.max(previous[1], span[1])});
            } else {
                merged.add(span);
            }
        }
        return merged;
    }

    /**
     * Every [start, end) span of {@code value} some value rule wants masked. Spans of
     * different rules may overlap; {@link #merged(List)} folds them.
     */
    private List<int[]> sensitiveSpans(String value, boolean propertyValue) {
        List<int[]> spans = new ArrayList<>();
        for (MaskingRules.ValuePattern rule : valuePatterns) {
            if (!rule.prefilter().admits(value)) {
                continue;
            }
            Matcher matcher = rule.pattern().matcher(value);
            while (matcher.find()) {
                if (rule.keyGroup() > 0
                        && !namesASecret(
                                MatchableKey.of(matcher.group(rule.keyGroup())),
                                propertyValue && rule.keyIsUrlParameter())) {
                    continue;
                }
                int group = rule.maskGroup();
                if (group > 0 && matcher.start(group) >= 0) {
                    spans.add(new int[] {matcher.start(group), matcher.end(group)});
                } else {
                    spans.add(new int[] {matcher.start(), matcher.end()});
                }
            }
        }
        return spans;
    }

    private static boolean namesASecret(MatchableKey key, boolean asConnectionParam) {
        return asConnectionParam
                ? namesAConnectionParamSecret(key)
                : key.anyFormMatches(MaskingEngine::matchesKeyNameRules);
    }

    /**
     * Splits {@code text} into lowercase tokens on dots, hyphens, underscores and any
     * other non-alphanumeric character. When {@code splitCamelCaseBoundaries} is true, a
     * boundary is also inserted at a camelCase transition (a lowercase letter or digit
     * followed by an uppercase letter) before lowercasing, so a genuine no-separator
     * compound like "clientSecret" splits into ["client", "secret"]. When false, no such
     * boundary is inserted, so a single word spelled with inconsistent casing -
     * "CredenTials" - stays one token, "credentials", instead of being mis-split into
     * ["creden", "tials"].
     */
    private static List<String> tokenize(String text, boolean splitCamelCaseBoundaries) {
        String normalized =
                splitCamelCaseBoundaries ? CAMEL_CASE_BOUNDARY.matcher(text).replaceAll("-") : text;
        String[] parts = KEY_SEPARATORS.split(normalized.toLowerCase(Locale.ROOT), -1);
        List<String> tokens = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (!part.isEmpty()) {
                tokens.add(part);
            }
        }
        return tokens;
    }
}

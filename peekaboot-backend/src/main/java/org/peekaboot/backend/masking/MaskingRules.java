package org.peekaboot.backend.masking;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * The masking rules themselves - pure data, no matching logic. {@link MaskingEngine} is
 * what applies these to a key and/or a value.
 */
final class MaskingRules {

    /**
     * Compound, separator-delimited key names. {@link MaskingEngine} normalises both these
     * and the key under test into token lists before comparing, so "api-key", "apiKey" and
     * "API_KEY" all match the same rule whatever separator the key uses. Bare "key" is
     * deliberately absent: it would mask spring.jpa.key-generator, server.ssl.key-store (a
     * filesystem path, not a secret) and key-alias. Bare "certificate" is absent for the
     * same reason - server.ssl.certificate is a path too; actual key material is caught by
     * the PEM value pattern, so only the two compound names that name a secret outright
     * are listed. Plurals are listed as rules of their own: a {@code @ConfigurationProperties}
     * group or an env-var prefix is often named "secrets" or "passwords", and whole-token
     * matching (which keeps "passwordless" readable) never sees the singular inside it.
     * Nothing strips a trailing "s" generically, so no unlisted word becomes a candidate.
     */
    static final List<String> KEY_NAME_RULES = List.of(
            "password",
            "passwords",
            "passwd",
            "passwds",
            "pwd",
            "passphrase",
            "passphrases",
            "pass",
            "pw",
            "passcode",
            "passcodes",
            "secret",
            "secrets",
            "client-secret",
            "client-secrets",
            "token",
            "tokens",
            "access-token",
            "refresh-token",
            "id-token",
            "auth-token",
            "bearer",
            "credential",
            "credentials",
            "api-key",
            "api-keys",
            "apikey",
            "apikeys",
            "access-key",
            "access-keys",
            "private-key",
            "private-keys",
            "secret-key",
            "secret-keys",
            "signing-key",
            "signing-keys",
            "encryption-key",
            "encryption-keys",
            "account-key",
            "account-keys",
            "master-key",
            "master-keys",
            // A Sentry DSN carries the project's key as its userinfo.
            "dsn",
            "authorization",
            "auth",
            "session-id",
            "jsessionid",
            "sessionid",
            "salt",
            "signature",
            // Azure SAS's abbreviated signature parameter (?sig=). Matched as an exact
            // token like every rule here, so "design"/"signal" stay untouched.
            "sig",
            "certificate-password",
            "certificate-private-key");

    /**
     * Words that mask a JDBC connection param wherever they occur in its name, on top of
     * {@link #KEY_NAME_RULES}: drivers run words together ("sslpassword",
     * "keyVaultProviderClientKey"), which whole-token matching cannot see. Harmless params
     * such as "keyStoreLocation" mask too, a cost accepted for a rule no spelling slips past.
     */
    static final List<String> CONNECTION_PARAM_SECRET_WORDS =
            List.of("pass", "pwd", "secret", "token", "key", "credential");

    /**
     * Final key-name tokens that make the key an address rather than a secret:
     * {@code spring.security.oauth2.client.provider.<x>.token-uri} and
     * {@code .authorization-uri} are public endpoints, and among the first properties read
     * when an OAuth2 login misbehaves. Only the last token counts, so "app.token-uri.password"
     * still names a password, and only {@link MaskingEngine}'s key vocabulary is waived - a
     * credential carried inside such a URL is still caught by {@link #VALUE_PATTERNS}.
     */
    static final List<String> ENDPOINT_KEY_SUFFIXES = List.of("uri", "url");

    /**
     * Key names sensitive only as the entire key, not as one token inside a longer compound
     * name: "cookie" and "set-cookie" name an HTTP header outright, but the token also
     * appears inside ordinary session-cookie configuration
     * (server.servlet.session.cookie.same-site and siblings), which is not a secret and is
     * exactly what someone opens the Environment tab to check. The two attribute names are
     * the OpenTelemetry header-capture spellings of the same headers on a span.
     * "encrypt.key" is Spring Cloud's symmetric key; as tokens anywhere it would mask
     * encrypt.key-store.location, a path. "jwt" as a token anywhere would mask all of
     * spring.security.oauth2.resourceserver.jwt.* (issuer, audiences, algorithms); a JWT
     * under any other key is still caught by its shape. "session" and "sid" name a session
     * cookie or URL parameter outright; as tokens they would mask server.servlet.session.timeout,
     * spring.session.store-type and ORACLE_SID.
     */
    static final List<String> WHOLE_KEY_NAME_RULES = List.of(
            "cookie",
            "set-cookie",
            "http.request.header.cookie",
            "http.response.header.set-cookie",
            "encrypt.key",
            "jwt",
            "session",
            "sid");

    /**
     * Whole keys that would otherwise match a {@link #KEY_NAME_RULES} entry but are
     * well-known non-secrets under that exact, case-sensitive spelling: "PWD", the POSIX
     * shell's current-working-directory variable, is the "pwd" password abbreviation in
     * upper case, and every shell sets it, so it hits every developer on the most-viewed
     * property source (systemEnvironment). The exception is that one spelling and nothing
     * wider: a lower-case "pwd" is how a SQL Server JDBC URL (";pwd=") or a login form
     * ("?pwd=") names a password and still masks, as does a compound like "db.pwd".
     *
     * <p>Three environment variables mask through the ordinary rules and are deliberately
     * not exempted here: XDG_SESSION_ID, SSH_AUTH_SOCK and CREDENTIALS_DIRECTORY, caught
     * by "session-id", "auth" and "credentials". None is a secret; all three are
     * sensitive-adjacent, and the rules that catch them earn their keep elsewhere.
     */
    static final List<String> KEY_NAME_EXCEPTIONS = List.of("PWD");

    /**
     * Spring Boot's {@code Sanitizer} key patterns that do not fit the compound-name shape,
     * matched as plain case-insensitive regexes against the whole key.
     */
    static final List<Pattern> SPRING_SANITIZER_KEY_PATTERNS = List.of(
            Pattern.compile("vcap_services", Pattern.CASE_INSENSITIVE),
            Pattern.compile("^vcap\\.services.*$", Pattern.CASE_INSENSITIVE),
            Pattern.compile("sun.java.command", Pattern.CASE_INSENSITIVE),
            Pattern.compile("^spring[._]application[._]json$", Pattern.CASE_INSENSITIVE));

    /**
     * High-precision, provider-prefixed patterns that catch a credential sitting inside a
     * value under an innocuous key (a JDBC URL's password, a bearer token in a header, a
     * key pasted into SQL text). Deliberately no entropy-based detection: a git SHA, a UUID
     * or a base64-encoded asset would trip it, and those must stay readable. Three of the
     * patterns are key/value pairs embedded in a value - a URL's query parameters, a
     * command line's {@code -Dname=value} options, a quoted {@code name="value"} option -
     * and carry no vocabulary of their own: {@link MaskingEngine} judges the captured key
     * with the key-name rules above, so a name that masks as a property masks as a query
     * parameter too. Each pattern's {@link Prefilter} names literals its regex cannot match
     * without, so a value lacking one skips the regex.
     */
    static final List<ValuePattern> VALUE_PATTERNS = List.of(
            new ValuePattern(
                            "JWT",
                            Pattern.compile(
                                    "\\bey[A-Za-z0-9]{17,}\\.ey[A-Za-z0-9/\\\\_-]{17,}\\.(?:[A-Za-z0-9/\\\\_-]{10,}={0,2})?"))
                    .requiring(Prefilter.allOf(".ey")),
            // Header through footer, DOTALL so the base64 body's newlines are inside the match.
            // Both the ".*?" body and the "{0,100}?" header/footer quantifiers are reluctant: under
            // (?i) that charset also matches lowercase, so a greedy quantifier would let the
            // "-----END" branch of one key skip across the gap and swallow the next key's header
            // too, merging two adjacent keys into one match. A key whose footer is missing
            // (a truncated log line, a value cut short) masks to the end of the value: there is
            // nothing left that could be safe to show after a BEGIN marker.
            new ValuePattern(
                            "PEM private key",
                            Pattern.compile("(?is)-----BEGIN[ A-Z0-9_-]{0,100}?PRIVATE KEY(?: BLOCK)?-----"
                                    + ".*?(?:-----END[ A-Z0-9_-]{0,100}?PRIVATE KEY(?: BLOCK)?-----|\\z)"))
                    .requiring(Prefilter.allOf("-----begin", "private key").ignoringCase()),
            new ValuePattern("AWS access key", Pattern.compile("\\b(?:A3T[A-Z0-9]|AKIA|ASIA|ABIA|ACCA)[A-Z2-7]{16}\\b"))
                    .requiring(Prefilter.anyOf("A3T", "AKIA", "ASIA", "ABIA", "ACCA")),
            new ValuePattern("GitHub token", Pattern.compile("\\b(?:ghp|gho|ghu|ghs|ghr)_[0-9A-Za-z]{36}\\b"))
                    .requiring(Prefilter.anyOf("ghp_", "gho_", "ghu_", "ghs_", "ghr_")),
            new ValuePattern("GitHub fine-grained token", Pattern.compile("github_pat_[0-9A-Za-z_]{22,}"))
                    .requiring(Prefilter.allOf("github_pat_")),
            new ValuePattern("GCP API key", Pattern.compile("\\bAIza[\\w-]{35}\\b")).requiring(Prefilter.allOf("AIza")),
            new ValuePattern("Slack token", Pattern.compile("\\bxox[baprs]-[0-9A-Za-z-]{10,}\\b"))
                    .requiring(Prefilter.allOf("xox")),
            new ValuePattern("Stripe key", Pattern.compile("\\b[sr]k_live_[0-9A-Za-z]{20,}\\b"))
                    .requiring(Prefilter.allOf("k_live_")),
            new ValuePattern("OpenAI project key", Pattern.compile("\\bsk-proj-[A-Za-z0-9_-]{20,}\\b"))
                    .requiring(Prefilter.allOf("sk-proj-")),
            new ValuePattern("Anthropic key", Pattern.compile("\\bsk-ant-[A-Za-z0-9_-]{20,}\\b"))
                    .requiring(Prefilter.allOf("sk-ant-")),
            // Legacy OpenAI format: "sk-" plus an unbroken alphanumeric run (no "-"/"_"), so
            // an infra name like "sk-cluster-prod-..." breaks at its first hyphen and never
            // reaches the 20-character floor; "sk-proj-"/"sk-ant-" break at the same place
            // and are caught by their own rules above.
            new ValuePattern("Legacy OpenAI key", Pattern.compile("\\bsk-[A-Za-z0-9]{20,}\\b"))
                    .requiring(Prefilter.allOf("sk-")),
            // Group 1 is the userinfo, so MaskingEngine masks it alone and leaves
            // scheme://host:port/path intact. The scheme is a one-character lookbehind, since
            // consuming it makes a long alphanumeric run quadratic. It is case-insensitive
            // (RFC 3986), so an upper-cased JDBC:POSTGRESQL:// still counts. The user may be
            // empty (redis://:secret@host) or hold "@" (an e-mail user), and stops at ":", "/",
            // "[" (an IPv6 host) and a double quote (compact JSON). Up to five digits after the
            // colon are a port, so there is no userinfo, when "/", whitespace or the end follows
            // them. Before any other URL delimiter they are a port only when no "@" follows
            // ahead of the next "/", ":" or whitespace, since a password may start with digits
            // (u:99,x@host). The first alternative is the authority up to its last "@", where a
            // browser ends userinfo. The second covers a raw "/", "?" or "#" in the password,
            // up to the first "@" and at most 512 characters, the bound that keeps a run of
            // "x://a:" linear. A password of digits followed by "/" reads as a port, and a
            // password holding "@" before "/" is masked only up to that "@".
            new ValuePattern(
                            "Credentials in a URL",
                            1,
                            Pattern.compile("(?i)(?<=[a-z0-9+.-])://([^/?#\\s:\\[\"]*+"
                                    + ":(?!\\d{1,5}+(?:[/\\s]|$|[?#,;\"'<>)\\]}][^/\\s:@]*+(?!@)))"
                                    + "(?:[^/?#\\s]*|[^\\s@]{0,512}+))@"))
                    .requiring(Prefilter.allOf("://", "@")),
            // Oracle's thin URL (jdbc:oracle:thin:user/password@host) has no "://" ahead of
            // the credentials, so the rule above never sees it. Group 2 is the password. The
            // user cannot hold ":" and the password is bounded at 1,024 characters, which
            // keeps a run of the prefix linear.
            new ValuePattern(
                            "Credentials in an Oracle thin URL",
                            2,
                            Pattern.compile("(?i)jdbc:oracle:thin:([^/@\\s:]++/)([^@\\s]{1,1024}+)@"))
                    .requiring(Prefilter.allOf("jdbc:oracle:thin:", "@").ignoringCase()),
            // Distinct from "Credentials in a URL" above and not subsumed by it: this is the
            // query-parameter shape (scheme://host/db?password=...), the more common of the
            // two for JDBC. Every pair is a candidate - group 1 is judged by the key-name
            // rules, and only group 2 (the value) is masked, leaving the parameter name and the
            // rest of the URL intact. The key cannot hold "?", so a run of JDBC placeholders is
            // not rescanned from every "?". Whitespace after the separator is not part of the
            // key (";\tpassword="). A value runs to the next separator of its own kind, so a
            // query value may hold ";". The ";" property below is a rule of its own, never an
            // alternation here: each rule scans the text by itself, so the "password" in
            // "?user=a;password=" is still found inside the user's value.
            ValuePattern.urlParameter(
                            "Credentials in a URL query", 1, 2, Pattern.compile("[?&]\\s*+([^=&;?\\s]++)=([^&\\s]+)"))
                    .requiring(Prefilter.allOf("=").andAnyOf("?", "&")),
            // SQL Server's and H2's ";name=value" property, whose value may hold "&". A value
            // opening with "{" runs to its closing "}", with "}}" an escaped brace inside it, as
            // SQL Server reads it; one whose closing brace is missing masks to the end.
            ValuePattern.urlParameter(
                            "Credentials in a connection-string property",
                            1,
                            2,
                            Pattern.compile(";\\s*+([^=&;?\\s]++)=(\\{(?:[^}]++|}})*+(?:}|\\z)|[^;\\s]+)"))
                    .requiring(Prefilter.allOf(";", "=")),
            // DB2 writes its first property after a ":" that follows the database name
            // (jdbc:db2://host:50000/db:name=value;), later ones after ";", which the rule above
            // reads. The prefix is the server form's authority or nothing (the local form), then
            // the database name. Anchored on the scheme, so ":name=value" elsewhere is left alone.
            ValuePattern.urlParameter(
                            "Credentials in a DB2 first property",
                            1,
                            2,
                            Pattern.compile("(?i)jdbc:db2:(?://[^/\\s]*+/)?+[^:;=/\\s]++:([^=;:\\s]++)=([^;\\s]+)"))
                    .requiring(Prefilter.allOf("jdbc:db2:", "=").ignoringCase()),
            // A path parameter whose ";" and "=" arrive percent-encoded (/x%3Bjsessionid%3Did), as a
            // nested or redirect URL carries it; the key rules judge the name, as for the plain form.
            ValuePattern.keyed(
                            "Credentials in a percent-encoded path parameter",
                            1,
                            2,
                            Pattern.compile("(?i)%3B([^=&;?\\s%]++)%3D((?:(?!%3B)[^&;\\s])+)"))
                    .requiring(Prefilter.allOf("%3b", "%3d").ignoringCase()),
            // The value of a -Dname=value / --name=value option, as JAVA_TOOL_OPTIONS,
            // JDK_JAVA_OPTIONS and their kin carry it: the property spring.datasource.password
            // is masked by its own key, but not the option string it was set from unless
            // the option's name is judged the same way. Starts on a word boundary so a
            // "-D" glued onto a preceding token is not mistaken for a flag.
            ValuePattern.keyed(
                            "Credentials in a command-line option",
                            1,
                            2,
                            Pattern.compile("(?<=\\s|^)(?:-D|--)([\\w.-]+)=(\\S+)"))
                    .requiring(Prefilter.allOf("=").andAnyOf("-D", "--")),
            // A quoted name="value" option, as sasl.jaas.config carries password="...". The
            // value ends before the first quote no backslash escapes: one after an even run of
            // backslashes, each pair being an escaped backslash. A value whose closing quote is
            // missing (a value cut short) masks to the end of the text, as a PEM block does.
            ValuePattern.keyed(
                            "Credentials in a quoted option",
                            1,
                            2,
                            Pattern.compile("(?<=\\s|^)([\\w.-]+)=\"(.*?(?:(?<!\\\\)(?:\\\\\\\\)*(?=\")|\\z))"))
                    .requiring(Prefilter.allOf("=\"")));

    private MaskingRules() {}

    /** {@link #VALUE_PATTERNS}, plus the session id path parameter when the application renames its session cookie. */
    static List<ValuePattern> valuePatterns(@Nullable String sessionCookieName) {
        if (sessionCookieName == null) {
            return VALUE_PATTERNS;
        }
        List<ValuePattern> patterns = new ArrayList<>(VALUE_PATTERNS);
        patterns.add(sessionIdPathParameter(sessionCookieName));
        return List.copyOf(patterns);
    }

    /** The servlet container writes the session id into a URL as {@code ;name=id}, whatever the cookie is called. */
    static ValuePattern sessionIdPathParameter(String sessionCookieName) {
        return new ValuePattern(
                        "Session id in a path parameter",
                        1,
                        Pattern.compile("(?i);\\s*+" + Pattern.quote(sessionCookieName) + "=([^;\\s]+)"))
                .requiring(Prefilter.allOf(";", sessionCookieName + "=").ignoringCase());
    }

    /**
     * One value-shape rule. When {@code maskGroup} is 0 the whole match is masked;
     * otherwise only that capturing group is masked, keeping the rest of the match
     * (a URL's scheme and trailing "@", for instance) intact. When {@code keyGroup} is
     * above 0 the match counts only if that group, read as a key, is sensitive by the
     * key-name rules - the pattern then finds candidate pairs and the key rules decide.
     * When {@code keyIsUrlParameter} is true, a property's value judges that key as a JDBC
     * connection param instead (see {@link MaskingEngine#maskPropertyValue(String)}).
     * {@link MaskingEngine} runs {@code pattern} only on a value its {@code prefilter} admits.
     */
    record ValuePattern(
            String name, int maskGroup, int keyGroup, boolean keyIsUrlParameter, Pattern pattern, Prefilter prefilter) {
        ValuePattern(String name, Pattern pattern) {
            this(name, 0, 0, false, pattern, Prefilter.NONE);
        }

        ValuePattern(String name, int maskGroup, Pattern pattern) {
            this(name, maskGroup, 0, false, pattern, Prefilter.NONE);
        }

        static ValuePattern keyed(String name, int keyGroup, int maskGroup, Pattern pattern) {
            return new ValuePattern(name, maskGroup, keyGroup, false, pattern, Prefilter.NONE);
        }

        static ValuePattern urlParameter(String name, int keyGroup, int maskGroup, Pattern pattern) {
            return new ValuePattern(name, maskGroup, keyGroup, true, pattern, Prefilter.NONE);
        }

        ValuePattern requiring(Prefilter prefilter) {
            return new ValuePattern(name, maskGroup, keyGroup, keyIsUrlParameter, pattern, prefilter);
        }
    }

    /**
     * Literals a value must hold before a {@link ValuePattern}'s regex can match it: every group must
     * occur, each by any one of its literals. Only a literal the regex cannot match without belongs
     * here; one it can do without hides a secret from masking. {@code ignoreCase} compares by
     * {@link String#regionMatches(boolean, int, String, int, int)}, which admits every string an
     * ASCII {@code (?i)} regex matches.
     */
    record Prefilter(boolean ignoreCase, List<List<String>> requiredLiterals) {

        /** Admits every value: the regex always runs. */
        static final Prefilter NONE = new Prefilter(false, List.of());

        Prefilter {
            if (requiredLiterals.stream().anyMatch(List::isEmpty)) {
                throw new IllegalArgumentException("A literal group needs a literal: an empty group admits no value");
            }
            requiredLiterals = requiredLiterals.stream().map(List::copyOf).toList();
        }

        static Prefilter allOf(String... literals) {
            return new Prefilter(false, Stream.of(literals).map(List::of).toList());
        }

        static Prefilter anyOf(String... literals) {
            return new Prefilter(false, List.of(List.of(literals)));
        }

        /** This pre-filter, also requiring any one of {@code literals}. */
        Prefilter andAnyOf(String... literals) {
            List<List<String>> groups = new ArrayList<>(requiredLiterals);
            groups.add(List.of(literals));
            return new Prefilter(ignoreCase, groups);
        }

        Prefilter ignoringCase() {
            return new Prefilter(true, requiredLiterals);
        }

        boolean admits(String value) {
            for (List<String> group : requiredLiterals) {
                if (!containsAny(value, group)) {
                    return false;
                }
            }
            return true;
        }

        List<String> literals() {
            return requiredLiterals.stream().flatMap(List::stream).toList();
        }

        private boolean containsAny(String value, List<String> literals) {
            for (String literal : literals) {
                if (contains(value, literal)) {
                    return true;
                }
            }
            return false;
        }

        private boolean contains(String value, String literal) {
            if (!ignoreCase) {
                return value.contains(literal);
            }
            for (int start = 0; start <= value.length() - literal.length(); start++) {
                if (value.regionMatches(true, start, literal, 0, literal.length())) {
                    return true;
                }
            }
            return false;
        }
    }
}

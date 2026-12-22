package org.peekaboot.backend.masking;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.provider.Arguments;

/**
 * Values each value pattern matches and values it must leave alone, keyed by the pattern's name.
 * Token-shaped literals are split, as in {@link MaskingEngineTest}, so GitHub's push protection
 * never sees one whole.
 */
final class MaskingCorpus {

    /** The renamed session cookie the session pattern's positives and near misses are written for. */
    static final String SESSION_COOKIE = "MY.SESSION";

    private static final String JWT_HEADER = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9";
    private static final String JWT_SIGNATURE = "SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c";
    private static final String AWS_TAIL = "IOSFODNN7EXAMPLE";
    private static final String GITHUB_TAIL = "16C7e42F292c6912E7710c838347Ae178B4a";
    private static final String SLACK_TAIL = "-123456789012-1234567890123-abcdefghijklmnopqrstuvwx";
    private static final String STRIPE_TAIL = "_4eC39HqLyjWDarjtT1zdp7dcEXAMPLE";
    private static final String OPENAI_TAIL = "EXAMPLEabcdefghijklmnopqrstuvwxyz1234567890";
    private static final String NINETEEN_CHARACTERS = "EXAMPLEabcdefghijkl";

    private MaskingCorpus() {}

    static Map<String, List<String>> positivesByPattern() {
        return Map.ofEntries(
                Map.entry(
                        "JWT",
                        List.of(
                                JWT_HEADER + ".eyJzdWIiOiIxMjM0NTY3ODkwIiwibmFtZSI6IkpvaG4gRG9lIn0." + JWT_SIGNATURE,
                                JWT_HEADER + ".eyJzdWIiOiIxMjM0NTY3ODkw.")),
                Map.entry(
                        "PEM private key",
                        List.of(
                                "-----BEGIN RSA PRIVATE KEY-----",
                                "-----begin rsa private key-----",
                                "-----BEGIN RSA PRIVATE KEY-----\nMIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQDb\n"
                                        + "-----END RSA PRIVATE KEY-----",
                                "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----"
                                        + " between -----BEGIN PRIVATE KEY-----\nBBBB\n-----END PRIVATE KEY-----",
                                "-----BEGIN EC PRIVATE KEY-----\nMHcCAQEEIBt3\n")),
                Map.entry(
                        "AWS access key",
                        List.of(
                                "aws_access_key_id=AKIA" + AWS_TAIL,
                                "ASIA" + AWS_TAIL,
                                "ABIA" + AWS_TAIL,
                                "ACCA" + AWS_TAIL,
                                "A3TX" + AWS_TAIL)),
                Map.entry(
                        "GitHub token",
                        List.of(
                                "ghp" + "_" + GITHUB_TAIL,
                                "gho" + "_" + GITHUB_TAIL,
                                "ghu" + "_" + GITHUB_TAIL,
                                "ghs" + "_" + GITHUB_TAIL,
                                "ghr" + "_" + GITHUB_TAIL)),
                Map.entry(
                        "GitHub fine-grained token",
                        List.of("github_pat"
                                + "_11AAAAAAA0abcdefghijkl_MNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz1234567890AB")),
                Map.entry("GCP API key", List.of("key=AIza" + "EXAMPLE0000000000000000000000000000")),
                Map.entry(
                        "Slack token",
                        List.of(
                                "xoxb" + SLACK_TAIL,
                                "xoxa" + SLACK_TAIL,
                                "xoxp" + SLACK_TAIL,
                                "xoxr" + SLACK_TAIL,
                                "xoxs" + SLACK_TAIL)),
                Map.entry("Stripe key", List.of("sk_live" + STRIPE_TAIL, "rk_live" + STRIPE_TAIL)),
                Map.entry(
                        "OpenAI project key",
                        List.of("sk-proj-" + OPENAI_TAIL, "key=sk-proj-" + "A".repeat(40) + "&ok=1")),
                Map.entry("Anthropic key", List.of("sk-ant-" + OPENAI_TAIL)),
                Map.entry("Legacy OpenAI key", List.of("sk-" + OPENAI_TAIL)),
                Map.entry(
                        "Credentials in a URL",
                        List.of(
                                "jdbc:postgresql://dbuser:S3cr3tPassw0rd@localhost:5432/mydb",
                                "JDBC:POSTGRESQL://dbuser:S3cr3tPassw0rd@localhost:5432/mydb",
                                "redis://:S3cr3tPassw0rd@cache.example.com:6379/0",
                                "redis://user:pa:ss@cache.example.com:6379/0",
                                "amqp://user:pa/ss@mq.example.com:5672/vhost",
                                "https://user:p@ss@host.example.com/path",
                                "smtp://bob@example.com:S3cr3t@smtp.example.com:587",
                                "http://user:pass@[::1]:8080/x",
                                "https://user:pa?ss@host.example.com/path",
                                "postgres://app:pa#ss@db.example.com:5432/app",
                                "amqp://user:5672;S3cr3t@mq.example.com:5672/vhost",
                                "https://ci:ghp" + "_" + GITHUB_TAIL + "@github.example.com/org/repo.git")),
                Map.entry(
                        "Credentials in an Oracle thin URL",
                        List.of(
                                "jdbc:oracle:thin:scott/S3cr3tPassw0rd@//db.example.com:1521/ORCL",
                                "jdbc:oracle:thin:scott/S3cr3tPassw0rd@db.example.com:1521:ORCL",
                                "JDBC:ORACLE:THIN:scott/S3cr3tPassw0rd@db.example.com:1521:ORCL",
                                "Jdbc:Oracle:Thin:scott/S3cr3tPassw0rd@db.example.com:1521:ORCL")),
                Map.entry(
                        "Credentials in a URL query",
                        List.of(
                                "jdbc:mysql://localhost:3306/mydb?user=root&password=hunter2",
                                "https://api.example.com/v1/data?api_key=abc123&format=json",
                                "https://example.com/login?PWD=hunter2",
                                "user=root&password=hunter2",
                                "/x?sessionid=PK1&sid=PK2",
                                "jdbc:postgresql://db/shop?sslpassword=S3Cx&sslmode=require")),
                Map.entry(
                        "Credentials in a connection-string property",
                        List.of(
                                "jdbc:sqlserver://db.example.com:1433;databaseName=orders;user=app;password=hunter2",
                                "Server=db;UID=sa;PWD=hunter2",
                                "DefaultEndpointsProtocol=https;AccountName=acme;AccountKey=abc123==",
                                "/owners/11;jsessionid=9CFD71EF",
                                "/owners/11;JSESSIONID=9CFD71EF",
                                "jdbc:sqlserver://db;password={ab;cd};databaseName=x",
                                "jdbc:sqlserver://db:1433; password=S3Cx",
                                "GET /x?q=1; token=S3Cx",
                                "jdbc:sqlserver://db:1433;databaseName=shop;keyVaultProviderClientKey=S3Cx")),
                Map.entry(
                        "Credentials in a DB2 first property",
                        List.of(
                                "jdbc:db2://db:50000/shop:password=S3Cx;user=x;",
                                "jdbc:db2:shop:password=S3Cx;user=x;",
                                "JDBC:DB2://db/shop:Password=S3Cx;",
                                "Jdbc:Db2://db/shop:password=S3Cx;")),
                Map.entry(
                        "Credentials in a percent-encoded path parameter",
                        List.of("/x%3Bjsessionid%3DPK3", "/x%3bjsessionid%3dPK3", "/x%3bjsessionid%3DPK3")),
                Map.entry(
                        "Credentials in a command-line option",
                        List.of(
                                "-Xmx1g -Dspring.datasource.password=hunter2 -Dserver.port=8080",
                                "--spring.datasource.password=hunter2 --server.port=8080",
                                "-Dapp.api-key=abc123 -Dspring.profiles.active=prod")),
                Map.entry(
                        "Credentials in a quoted option",
                        List.of(
                                "org.apache.kafka.common.security.plain.PlainLoginModule required"
                                        + " username=\"alice\" password=\"alice-secret\";",
                                "x required password=\"ab\\\"cd\" mechanism=\"PLAIN\";",
                                "x required password=\"abc\\\\\" user=\"u\";",
                                "x required username=\"alice\" password=\"correct horse")),
                Map.entry("Session id in a path parameter", List.of(";my.session=abc123", "; MY.SESSION=abc123")));
    }

    static Map<String, List<String>> nearMissesByPattern() {
        return Map.ofEntries(
                Map.entry("JWT", List.of(JWT_HEADER, JWT_HEADER + ".eyJzdWIiOiIxMjM0NT." + JWT_SIGNATURE)),
                Map.entry("AWS access key", List.of("AKIA" + "IOSFODNN7EXAMPL", "akia" + "iosfodnn7example")),
                Map.entry("GitHub token", List.of("ghp" + "_" + GITHUB_TAIL.substring(1), "ghx" + "_" + GITHUB_TAIL)),
                Map.entry("GitHub fine-grained token", List.of("github_pat" + "_11AAAAAAA0abcdefghijk")),
                Map.entry("GCP API key", List.of("AIza" + "EXAMPLE000000000000000000000000000")),
                Map.entry("Slack token", List.of("xoxz" + SLACK_TAIL, "xoxb" + "-123456789")),
                Map.entry("Stripe key", List.of("pk_live" + STRIPE_TAIL, "sk_test" + STRIPE_TAIL)),
                Map.entry("OpenAI project key", List.of("sk-proj-" + NINETEEN_CHARACTERS)),
                Map.entry("Anthropic key", List.of("sk-ant-" + NINETEEN_CHARACTERS)),
                Map.entry("Legacy OpenAI key", List.of("sk-" + NINETEEN_CHARACTERS)),
                Map.entry("Session id in a path parameter", List.of(";my-session=abc")));
    }

    /** The value patterns an engine for {@code sessionCookieName} checks, in its order. */
    static List<MaskingRules.ValuePattern> patterns(String sessionCookieName) {
        return MaskingRules.valuePatterns(sessionCookieName);
    }

    /** {@link #patterns(String)} with every regex run on every value. */
    static List<MaskingRules.ValuePattern> withoutPrefilters(String sessionCookieName) {
        return patterns(sessionCookieName).stream()
                .map(rule -> rule.requiring(MaskingRules.Prefilter.NONE))
                .toList();
    }

    /** (pattern, value) for every near miss. */
    static Stream<Arguments> nearMisses() {
        return nearMissesByPattern().entrySet().stream()
                .flatMap(entry -> entry.getValue().stream().map(value -> Arguments.of(entry.getKey(), value)));
    }

    /** {@code value} where a secret sits in real text: padded, glued on, across lines, re-cased, cut short. */
    static List<String> mutationsOf(String value) {
        return List.of(
                value,
                " " + value + " ",
                "x" + value,
                "line one\n" + value + "\nline two",
                value.toUpperCase(Locale.ROOT),
                value.toLowerCase(Locale.ROOT),
                value.substring(1),
                value.substring(0, value.length() - 1));
    }
}

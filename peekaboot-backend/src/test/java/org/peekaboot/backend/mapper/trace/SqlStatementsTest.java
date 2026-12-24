package org.peekaboot.backend.mapper.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.Spans.jdbcQuery;
import static org.peekaboot.backend.testsupport.Spans.query;
import static org.peekaboot.backend.testsupport.Spans.span;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.domain.trace.SqlStatement;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.tracing.event.CapturedText;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.tags.MaskedQueryTextTag;
import org.peekaboot.backend.tracing.tags.QueryParameterTags;

class SqlStatementsTest {

    private static final String GITHUB_TOKEN = "ghp_" + "a".repeat(36);

    private final SqlStatements withHibernate = new SqlStatements(new MaskingEngine(), new HibernateSqlFormatter());

    @Test
    void servesTheRawStatementAloneWithoutAFormatter() {
        SqlStatement statement = new SqlStatements(new MaskingEngine(), SqlFormatter.NONE)
                .of(jdbcQuery("q1", "select 1").build());

        assertThat(statement).isEqualTo(new SqlStatement("select 1", null, List.of(), 0, false));
    }

    /** Formatting runs on the raw text, so masking sees the same credential in both. */
    @Test
    void formatsTheRawSqlThenMasksBothForms() {
        SqlStatement statement =
                withHibernate.of(jdbcQuery("q1", "select 'https://admin:hunter2@example.com/x' from dual")
                        .build());

        assertThat(statement.text()).isEqualTo("select 'https://******@example.com/x' from dual");
        assertThat(statement.formatted())
                .isEqualTo("    select\n        'https://******@example.com/x' \n    from\n        dual");
    }

    /**
     * The engine's value patterns only, not column-aware SQL literal masking: no attempt
     * is made to identify which literal belongs to a "password" column, only high-precision
     * provider-shaped credentials (a JWT, an AWS key, a PEM block, a credential-bearing
     * URL) embedded in the SQL text.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            INSERT INTO webhooks (callback_url) VALUES ('https://admin:hunter2@example.com/hook') | INSERT INTO webhooks (callback_url) VALUES ('https://******@example.com/hook')
            SELECT * FROM users WHERE email = ?                                                    | SELECT * FROM users WHERE email = ?
            """)
    void masksOnlyProviderShapedCredentialsEmbeddedInSql(String sql, String expected) {
        SqlStatement statement = new SqlStatements(new MaskingEngine(), SqlFormatter.NONE)
                .of(query("q1")
                        .tags(Map.of("db.statement", sql, "db.system", "postgresql"))
                        .build());

        assertThat(statement.text()).isEqualTo(expected);
    }

    /** BASIC keeps a literal whole, so the output above cannot tell the order apart; what the formatter receives can. */
    @Test
    void handsTheFormatterTheRawSql() {
        List<String> received = new ArrayList<>();
        SqlFormatter recording = sql -> {
            received.add(sql);
            return sql;
        };

        new SqlStatements(new MaskingEngine(), recording)
                .of(jdbcQuery("q1", "select 'https://admin:hunter2@example.com/x' from dual")
                        .build());

        assertThat(received).containsExactly("select 'https://admin:hunter2@example.com/x' from dual");
    }

    @Test
    void masksEachParameterTheWayItMasksTheSql() {
        SqlStatement statement = withHibernate.of(jdbcQuery("q1", "insert into tokens (id, value) values (?, ?)")
                .tag(QueryParameterTags.PARAMETERS_TAG, "[[\"42\",\"'" + GITHUB_TOKEN + "'\"],[\"43\",\"'plain'\"]]")
                .build());

        assertThat(statement.parameters()).containsExactly(List.of("42", "'******'"), List.of("43", "'plain'"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"not json", "{\"a\":1}", "null", "[null]", "[[null]]", "[\"x\"]", "[[\"x\"],1]"})
    void aMalformedParametersTagYieldsNoParameters(String tag) {
        SqlStatement statement = withHibernate.of(jdbcQuery("q1", "select ?")
                .tag(QueryParameterTags.PARAMETERS_TAG, tag)
                .build());

        assertThat(statement.text()).isEqualTo("select ?");
        assertThat(statement.parameters()).isEmpty();
    }

    @Test
    void carriesTheCountOfParameterSetsACappedBatchLeftOut() {
        SqlStatement statement = withHibernate.of(jdbcQuery("q1", "insert into t values (?)")
                .tag(QueryParameterTags.PARAMETERS_TAG, "[[\"1\"],[\"2\"]]")
                .tag(QueryParameterTags.OMITTED_PARAMETER_SETS_TAG, "37")
                .build());

        assertThat(statement.parameters()).containsExactly(List.of("1"), List.of("2"));
        assertThat(statement.omittedParameterSets()).isEqualTo(37);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "x", "-3", "1.5", "99999999999"})
    void aMalformedOmittedCountReadsAsNoneOmitted(String tag) {
        SqlStatement statement = withHibernate.of(jdbcQuery("q1", "select ?")
                .tag(QueryParameterTags.PARAMETERS_TAG, "[[\"1\"]]")
                .tag(QueryParameterTags.OMITTED_PARAMETER_SETS_TAG, tag)
                .build());

        assertThat(statement.parameters()).containsExactly(List.of("1"));
        assertThat(statement.omittedParameterSets()).isZero();
    }

    /** Both readings of a span say so: SQL Studio fills a statement only where all of it is there. */
    @ParameterizedTest
    @CsvSource({"true, true", "false, false", ", false"})
    void aStatementMaskedToTheEndIsIncomplete(String tag, boolean incomplete) {
        SpanData span = tag == null
                ? jdbcQuery("q1", "select ?").build()
                : jdbcQuery("q1", "select ?")
                        .tag(MaskedQueryTextTag.MASKED_TO_THE_END_KEY, tag)
                        .build();

        assertThat(withHibernate.of(span).incomplete()).isEqualTo(incomplete);
        assertThat(withHibernate.textOnly(span).incomplete()).isEqualTo(incomplete);
    }

    /** A prepared statement's text reaches the store as the application wrote it, where a long one is cut without a tag. */
    @Test
    void aStatementCutForItsLengthIsIncomplete() {
        String sql = "select id from t where id in (" + "?, ".repeat(6_000) + "?)";

        assertThat(withHibernate
                        .of(jdbcQuery("q1", CapturedText.cap(sql)).build())
                        .incomplete())
                .isTrue();
    }

    /** Each statement of a batch has a tag of its own and is cut on its own. */
    @Test
    void aBatchWithACutStatementBeforeItsLastIsIncomplete() {
        String cut = CapturedText.cap("insert into t values ('" + "x ".repeat(9_000) + "')");

        SqlStatement statement = withHibernate.of(jdbcQuery("q1", cut)
                .tag("jdbc.query[1]", "insert into t values (2)")
                .build());

        assertThat(statement.text()).endsWith("values (2)");
        assertThat(statement.incomplete()).isTrue();
    }

    /** Hibernate's BasicFormatterImpl throws NoSuchElementException on unbalanced closing parentheses. */
    @Test
    void aStatementTheFormatterCannotLayOutStillShowsRaw() {
        SqlStatement statement = withHibernate.of(jdbcQuery("q1", ")))").build());

        assertThat(statement).isEqualTo(new SqlStatement(")))", null, List.of(), 0, false));
    }

    @Test
    void aQueryThatRecordedNoSqlHasNoStatement() {
        assertThat(withHibernate.of(query("q1").tags(Map.of("db.system", "h2")).build()))
                .isNull();
    }

    @Test
    void aSpanThatIsNoQueryHasNoStatement() {
        assertThat(withHibernate.of(
                        span("s1").tags(Map.of("db.statement", "select 1")).build()))
                .isNull();
    }
}

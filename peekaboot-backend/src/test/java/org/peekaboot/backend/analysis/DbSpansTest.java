package org.peekaboot.backend.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.SpanNodes.node;
import static org.peekaboot.backend.testsupport.Spans.jdbcConnection;
import static org.peekaboot.backend.testsupport.Spans.span;
import static org.peekaboot.backend.testsupport.Spans.withoutTagMap;

import io.micrometer.tracing.Span;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.domain.trace.SqlStatement;
import org.peekaboot.backend.tracing.tags.QueryParameterTags;

class DbSpansTest {

    @Test
    void aClientSpanWithAnOpenTelemetryDbTagIsAQuery() {
        assertThat(DbSpans.isQuery(clientSpan(Map.of("db.system", "postgresql"))))
                .isTrue();
        assertThat(DbSpans.isQuery(clientSpan(Map.of("db.query.text", "SELECT 1"))))
                .isTrue();
    }

    @Test
    void aClientSpanWithADatasourceProxyQueryTagIsAQuery() {
        assertThat(DbSpans.isQuery(clientSpan(Map.of("jdbc.query[0]", "SELECT 1"))))
                .isTrue();
    }

    @Test
    void datasourceProxyConnectionAndResultSetSpansAreNotQueries() {
        assertThat(DbSpans.isQuery(clientSpan(Map.of("jdbc.datasource.name", "primary"))))
                .isFalse();
        assertThat(DbSpans.isQuery(clientSpan(Map.of("jdbc.row-count", "10")))).isFalse();
    }

    @Test
    void onlyTheClientSideOfAQueryCounts() {
        assertThat(DbSpans.isQuery(span("s1")
                        .kind(Span.Kind.SERVER)
                        .tags(Map.of("db.statement", "SELECT 1"))
                        .build()))
                .isFalse();
        assertThat(DbSpans.isQuery(
                        span("s1").tags(Map.of("db.statement", "SELECT 1")).build()))
                .isFalse();
    }

    @Test
    void aSpanWithoutTagsIsNotAQuery() {
        assertThat(DbSpans.isQuery(clientSpan(Map.of()))).isFalse();
    }

    @Test
    void theMappedTwinAppliesTheSameRule() {
        assertThat(DbSpans.isQuery(node("s1")
                        .kind(Span.Kind.CLIENT)
                        .tags(Map.of("db.system", "postgresql"))
                        .build()))
                .isTrue();
        assertThat(DbSpans.isQuery(node("s1")
                        .kind(Span.Kind.CLIENT)
                        .tags(Map.of("jdbc.row-count", "10"))
                        .build()))
                .isFalse();
        assertThat(DbSpans.isQuery(node("s1")
                        .kind(Span.Kind.SERVER)
                        .tags(Map.of("db.system", "postgresql"))
                        .build()))
                .isFalse();
    }

    @Test
    void sqlPrefersTheCurrentOpenTelemetryTagOverTheSupersededOneAndTheName() {
        assertThat(DbSpans.sql(span("s1")
                        .named("SELECT legacy")
                        .tags(Map.of("db.query.text", "SELECT current", "db.statement", "SELECT superseded"))
                        .build()))
                .isEqualTo("SELECT current");
        assertThat(DbSpans.sql(span("s1")
                        .named("SELECT name")
                        .tags(Map.of("db.statement", "SELECT superseded"))
                        .build()))
                .isEqualTo("SELECT superseded");
    }

    @Test
    void sqlReadsTheDatasourceProxyQueryTag() {
        assertThat(DbSpans.sql(
                        span("s1").tags(Map.of("jdbc.query[0]", "INSERT 1")).build()))
                .isEqualTo("INSERT 1");
    }

    @Test
    void sqlJoinsTheStatementsOfABatchInIndexOrder() {
        assertThat(DbSpans.sql(span("s1")
                        .tags(Map.of(
                                "jdbc.query[10]", "INSERT INTO t VALUES (10)",
                                "jdbc.query[0]", "INSERT INTO t VALUES (0)",
                                "jdbc.query[2]", "INSERT INTO t VALUES (2)"))
                        .build()))
                .isEqualTo("INSERT INTO t VALUES (0);\nINSERT INTO t VALUES (2);\nINSERT INTO t VALUES (10)");
    }

    @Test
    void sqlFallsBackToASqlShapedSpanNameAndIsNullOtherwise() {
        assertThat(DbSpans.sql(span("s1")
                        .named("UPDATE users SET active = true")
                        .tags(Map.of("db.system", "postgresql"))
                        .build()))
                .isEqualTo("UPDATE users SET active = true");
        assertThat(DbSpans.sql(span("s1")
                        .named("SELECT users")
                        .tags(Map.of("db.system", "postgresql"))
                        .build()))
                .isEqualTo("SELECT users");
        assertThat(DbSpans.sql(span("s1")
                        .named("query")
                        .tags(Map.of("db.system", "postgresql"))
                        .build()))
                .isNull();
    }

    /** What an instrumentation recorded comes first: its text was parsed, Peekaboot's only masked. */
    @Test
    void sqlFallsBackToTheMaskedQueryText() {
        assertThat(DbSpans.sql(span("s1")
                        .named("MERGE")
                        .tags(Map.of(
                                "db.system.name", "other_sql", "peekaboot.db.query.text", "MERGE INTO t VALUES (?)"))
                        .build()))
                .isEqualTo("MERGE INTO t VALUES (?)");
        assertThat(DbSpans.sql(span("s1")
                        .tags(Map.of(
                                "db.statement", "MERGE INTO t", "peekaboot.db.query.text", "MERGE INTO t VALUES (?)"))
                        .build()))
                .isEqualTo("MERGE INTO t");
        assertThat(DbSpans.sql(span("s1")
                        .tags(Map.of(
                                "jdbc.query[0]", "MERGE INTO t", "peekaboot.db.query.text", "MERGE INTO t VALUES (?)"))
                        .build()))
                .isEqualTo("MERGE INTO t VALUES (?)");
        assertThat(DbSpans.isStatementTag("peekaboot.db.query.text")).isTrue();
    }

    @Test
    void onlyAnInstrumentationsOwnTagsRecordAStatement() {
        assertThat(DbSpans.isInstrumentationStatementTag("db.query.text")).isTrue();
        assertThat(DbSpans.isInstrumentationStatementTag("db.statement")).isTrue();
        assertThat(DbSpans.isInstrumentationStatementTag("jdbc.query[3]")).isTrue();
        assertThat(DbSpans.isInstrumentationStatementTag("peekaboot.db.query.text"))
                .isFalse();
        assertThat(DbSpans.isInstrumentationStatementTag("peekaboot.query.parameters"))
                .isFalse();
        assertThat(DbSpans.isInstrumentationStatementTag("jdbc.params[0]")).isFalse();
    }

    /** The same priority as {@link DbSpans#sql}: the current OpenTelemetry name, its superseded spelling, then datasource-proxy's. */
    @Test
    void systemPrefersTheCurrentOpenTelemetryTagThenTheSupersededOneThenDatasourceProxyNames() {
        assertThat(DbSpans.system(Map.of("db.system.name", "postgresql", "db.system", "other")))
                .isEqualTo("postgresql");
        assertThat(DbSpans.system(Map.of("db.system", "mysql", "jdbc.datasource.name", "primary")))
                .isEqualTo("mysql");
        assertThat(DbSpans.system(Map.of("jdbc.datasource.name", "primary", "peer.service", "orders_db")))
                .isEqualTo("primary");
        assertThat(DbSpans.system(Map.of("peer.service", "orders_db"))).isEqualTo("orders_db");
        assertThat(DbSpans.system(Map.of("db.query.text", "SELECT 1"))).isNull();
    }

    /** Peekaboot's own product names the engines the OpenTelemetry convention calls {@code other_sql}. */
    @Test
    void systemPrefersPeekabootsOwnProductOverEveryInstrumentationTag() {
        assertThat(DbSpans.system(Map.of(
                        "peekaboot.db.product", "H2",
                        "db.system.name", "other_sql",
                        "db.system", "other_sql",
                        "jdbc.datasource.name", "ordersdb",
                        "peer.service", "orders_db")))
                .isEqualTo("H2");
        assertThat(DbSpans.system(Map.of("peekaboot.db.product", "H2", "jdbc.datasource.name", "ordersdb")))
                .isEqualTo("H2");
    }

    @Test
    void systemIsNullWithoutATagMap() {
        assertThat(DbSpans.system(null)).isNull();
    }

    @Test
    void dataSourceNameIsNullWithoutATagMap() {
        assertThat(DbSpans.dataSourceName(null)).isNull();
    }

    @Test
    void dataSourceNamePrefersTheHikariPool() {
        assertThat(DbSpans.dataSourceName(Map.of("jdbc.datasource.pool", "orders-db", "jdbc.datasource.name", "H2")))
                .isEqualTo("orders-db");
    }

    @Test
    void dataSourceNameFallsBackToDatasourceProxysName() {
        assertThat(DbSpans.dataSourceName(Map.of("jdbc.datasource.name", "orders-db")))
                .isEqualTo("orders-db");
    }

    /** The tags that name a database or a peer are not a DataSource's name. */
    @Test
    void dataSourceNameIsNullWhenNeitherTagIsPresent() {
        assertThat(DbSpans.dataSourceName(
                        Map.of("db.system", "postgresql", "db.namespace", "orders", "peer.service", "orders_db")))
                .isNull();
    }

    /** Hikari names an unnamed pool HikariPool-N; that says nothing about which DataSource it is. */
    @Test
    void dataSourceNameSkipsHikarisGeneratedPoolName() {
        assertThat(DbSpans.dataSourceName(
                        Map.of("jdbc.datasource.pool", "HikariPool-1", "jdbc.datasource.name", "orders-db")))
                .isEqualTo("orders-db");
        assertThat(DbSpans.dataSourceName(Map.of("jdbc.datasource.pool", "HikariPool-12")))
                .isNull();
    }

    @Test
    void dataSourceNameKeepsAPoolNameThatOnlyLooksLikeHikarisDefault() {
        assertThat(DbSpans.dataSourceName(Map.of("jdbc.datasource.pool", "HikariPool-orders")))
                .isEqualTo("HikariPool-orders");
        assertThat(DbSpans.dataSourceName(Map.of("jdbc.datasource.pool", "HikariPool-")))
                .isEqualTo("HikariPool-");
        assertThat(DbSpans.dataSourceName(Map.of("jdbc.datasource.pool", "my-HikariPool-1")))
                .isEqualTo("my-HikariPool-1");
    }

    /** After mapping, the statement tags are gone: the statement field is what says "query" then. */
    @Test
    void theMappedTwinTrustsTheStatementField() {
        assertThat(DbSpans.isQuery(node("s1")
                        .kind(Span.Kind.CLIENT)
                        .tags(Map.of("jdbc.datasource.name", "primary"))
                        .statement(new SqlStatement("SELECT 1", null, List.of(), 0, false))
                        .build()))
                .isTrue();
    }

    @Test
    void rowCountIsTheParsedTagOfAResultSetSpan() {
        assertThat(DbSpans.rowCount(span("s1")
                        .named("result-set")
                        .tags(Map.of("jdbc.row-count", "10"))
                        .build()))
                .isEqualTo(10L);
        assertThat(DbSpans.rowCount(span("s1")
                        .named("result-set")
                        .tags(Map.of("jdbc.row-count", "x"))
                        .build()))
                .isNull();
        assertThat(DbSpans.rowCount(span("s1")
                        .named("query")
                        .tags(Map.of("jdbc.row-count", "10"))
                        .build()))
                .isNull();
        assertThat(DbSpans.rowCount(span("s1").named("result-set").build())).isNull();
    }

    @Test
    void aSpanNamedLikeAResultSetWithoutATagMapIsNone() {
        assertThat(DbSpans.isResultSet(
                        withoutTagMap(span("s1").named("result-set").build())))
                .isFalse();
    }

    @Test
    void aSpanWithoutATagMapHasNoRowCount() {
        assertThat(DbSpans.rowCount(withoutTagMap(span("s1").named("result-set").build())))
                .isNull();
    }

    @Test
    void statementTagsAreTheOnesSqlReads() {
        assertThat(DbSpans.isStatementTag("db.query.text")).isTrue();
        assertThat(DbSpans.isStatementTag("db.statement")).isTrue();
        assertThat(DbSpans.isStatementTag("jdbc.query[3]")).isTrue();
        assertThat(DbSpans.isStatementTag("db.system")).isFalse();
        assertThat(DbSpans.isStatementTag("jdbc.row-count")).isFalse();
        assertThat(DbSpans.isStatementTag(QueryParameterTags.PARAMETERS_TAG)).isTrue();
        assertThat(DbSpans.isStatementTag(QueryParameterTags.OMITTED_PARAMETER_SETS_TAG))
                .isTrue();
    }

    /** datasource-micrometer's other spans carry jdbc.datasource.* too, so the name is what singles a connection out. */
    @Test
    void aConnectionIsTheNamedSpanWithDatasourceTags() {
        assertThat(DbSpans.isConnection("connection", Map.of("jdbc.datasource.name", "ds")))
                .isTrue();
        assertThat(DbSpans.isConnection("query", Map.of("jdbc.datasource.name", "ds")))
                .isFalse();
        assertThat(DbSpans.isConnection("connection", Map.of())).isFalse();
    }

    @Test
    void anExportedConnectionSpanIsAConnection() {
        assertThat(DbSpans.isConnection(jdbcConnection("c").build())).isTrue();
        assertThat(DbSpans.isConnection(withoutTagMap(jdbcConnection("c").build())))
                .isFalse();
    }

    private static org.peekaboot.backend.tracing.event.SpanData clientSpan(Map<String, String> tags) {
        return span("s1").kind(Span.Kind.CLIENT).tags(tags).build();
    }
}

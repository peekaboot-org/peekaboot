package org.peekaboot.backend.sqlstudio.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.StreamSupport;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.h2.tools.Server;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.config.PeekabootJson;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.config.PeekabootWebConfig;
import org.peekaboot.backend.datasource.DataSourceMatcher;
import org.peekaboot.backend.datasource.HikariPoolInfo;
import org.peekaboot.backend.mapper.trace.HibernateSqlFormatter;
import org.peekaboot.backend.mapper.trace.SqlFormatter;
import org.peekaboot.backend.problem.ApiProblemHandler;
import org.peekaboot.backend.sqlstudio.Gate;
import org.peekaboot.backend.sqlstudio.RecordingDataSource;
import org.peekaboot.backend.sqlstudio.RunningStatements;
import org.peekaboot.backend.sqlstudio.StatementRunner;
import org.peekaboot.backend.sqlstudio.StudioConnections;
import org.peekaboot.backend.sqlstudio.plan.PlanReaders;
import org.peekaboot.backend.sqlstudio.plan.RawPlanReader;
import org.peekaboot.backend.sqlstudio.plan.StatementExplainer;
import org.peekaboot.backend.testsupport.Spans;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;
import org.peekaboot.testsupport.LogCapture;
import org.peekaboot.testsupport.SettledHikariDataSource;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverters;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.mvc.support.DefaultHandlerExceptionResolver;
import tools.jackson.databind.JsonNode;

/** Real dispatch, converter, engine and database. */
class SqlStudioControllerTest {

    private static final String SPRING_WEB = "org.springframework.web";
    private static final AtomicInteger IDS = new AtomicInteger();

    private final JdbcDataSource database = new JdbcDataSource();
    private final HikariDataSource pool = new SettledHikariDataSource();
    private final Map<String, DataSource> dataSources = new LinkedHashMap<>();
    private final HikariPoolInfo hikari = new HikariPoolInfo();
    private final InMemoryTraceStore traces = new InMemoryTraceStore(new PeekabootTracingProperties());

    @BeforeEach
    void createDatabase() throws SQLException {
        database.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        pool.setJdbcUrl(database.getURL());
        pool.setPoolName("orders-db");
        pool.setMaximumPoolSize(2);
        pool.setMinimumIdle(0);
        dataSources.put("orders", pool);
        execute("create table t (id int primary key, name varchar(20))");
        execute("insert into t values (1, 'ada'), (2, null)");
        execute("create alias pause for \"" + Gate.class.getName() + ".pause\"");
        Gate.reset();
    }

    @AfterEach
    void closePool() {
        Gate.open();
        pool.close();
    }

    @Test
    void listsTheDataSourcesWithoutConnecting() throws Exception {
        MockHttpServletResponse response = get(mvc(), "/data-sources");

        assertThat(json(response)).isEqualTo(PeekabootJson.MAPPER.readTree("""
                        {"dataSources": [{"name": "orders", "poolName": "orders-db", "product": "H2",
                          "explain": "RAW", "timings": false, "explainsChanges": true, "keepsJvmClock": true,
                          "pool": {"idle": 0, "active": 0, "waiting": 0, "total": 0, "max": 2,
                                   "autoCommit": true, "level": "OK"}}],
                         "formatter": false}"""));
        assertThat(pool.isRunning()).isFalse();
    }

    /** As a restart leaves it: the trace's own call target names no data source, since its run has ended. */
    @Test
    void matchesAQueryOfAnEarlierRunToThisRunsDataSource() throws Exception {
        traces.beginRun(Instant.parse("2026-12-26T08:00:00Z"));
        traces.addSpan(Spans.jdbcQuery("q1", "select 1")
                .in("t1")
                .tag("jdbc.datasource.pool", "orders-db")
                .build());
        traces.beginRun(null);

        assertThat(json(get(mvc(), "/data-sources/match?trace=t1&span=q1")))
                .isEqualTo(PeekabootJson.MAPPER.readTree("{\"dataSource\": \"orders\", \"earlierRun\": true}"));
        assertThat(problem(get(mvc(), "/data-sources/match?trace=t1&span=gone"), 404)
                        .path("detail")
                        .asString())
                .isEqualTo("No SQL query gone in trace t1 in the store."
                        + " The id is unknown, evicted or not a SQL query, or tracing is off.");
        assertThat(problem(get(mvc(), "/data-sources/match?trace=t1"), 400)
                        .path("detail")
                        .asString())
                .isEqualTo("span is required.");
        assertThat(pool.isRunning()).isFalse();
    }

    @Test
    void theTokenIsNullWithoutSpringSecurity() throws Exception {
        MockHttpServletResponse response = get(mvc(), "/csrf");

        assertThat(response.getContentAsString()).isEqualTo("{\"headerName\":null,\"token\":null}");
    }

    @Test
    void refusesWhatIsNotFromTheDashboardsPageBeforeReadingIt() throws Exception {
        for (String body : List.of("{", run("insert into t values (3, 'eve')", true))) {
            MockHttpServletResponse refused = mvc().perform(
                            MockMvcRequestBuilders.post(SqlStudioController.PATH + "/run")
                                    .header("Sec-Fetch-Site", "cross-site")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(body))
                    .andReturn()
                    .getResponse();

            assertThat(problem(refused, 403).path("reason").asString()).isEqualTo("own-page-only");
            assertThat(refused.getHeader("Cache-Control")).isEqualTo("no-store");
        }
        assertThat(count("t")).isEqualTo(2);
    }

    /** Spring then skips the check, as with an advice that puts the request's parameters into every model. */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "x")
    void anAttributeUnderTheChecksNameOpensNoRoute(@Nullable String value) throws Exception {
        RequestBuilder insert = MockMvcRequestBuilders.post(SqlStudioController.PATH + "/run")
                .requestAttr(
                        DispatcherServlet.INPUT_FLASH_MAP_ATTRIBUTE,
                        Collections.singletonMap("peekabootSqlStudio", value))
                .header("Sec-Fetch-Site", "cross-site")
                .contentType(MediaType.APPLICATION_JSON)
                .content(run("insert into t values (3, 'eve')", true));

        try (LogCapture log = LogCapture.attach(DefaultHandlerExceptionResolver.class)) {
            assertThat(mvc().perform(insert).andReturn().getResponse().getStatus())
                    .isEqualTo(500);
            assertThat(log.events())
                    .noneMatch(event -> event.getFormattedMessage().contains("eve"));
        }
        assertThat(count("t")).isEqualTo(2);
    }

    @Test
    void runsAStatement() throws Exception {
        JsonNode result = json(post200("/run", run("select id, name from t order by id", false)));

        assertThat(result.path("durationMs").isNumber()).isTrue();
        assertThat(result.path("columns").toString())
                .isEqualTo(
                        "[{\"name\":\"ID\",\"type\":\"INTEGER\"},{\"name\":\"NAME\",\"type\":\"CHARACTER VARYING\"}]");
        assertThat(result.path("rows").toString())
                .isEqualTo("[[{\"text\":\"1\",\"cut\":false,\"binaryBytes\":null},"
                        + "{\"text\":\"ada\",\"cut\":false,\"binaryBytes\":null}],"
                        + "[{\"text\":\"2\",\"cut\":false,\"binaryBytes\":null},null]]");
        assertThat(result.path("outcome").asString()).isEqualTo("READ");
    }

    @Test
    void keepsAChangeOnlyWhenToldToCommit() throws Exception {
        assertThat(json(post200("/run", run("delete from t", false)))
                        .path("outcome")
                        .asString())
                .isEqualTo("ROLLED_BACK");
        assertThat(count("t")).isEqualTo(2);

        JsonNode committed = json(post200("/run", run("delete from t", true)));

        assertThat(committed.path("outcome").asString()).isEqualTo("COMMITTED");
        assertThat(committed.path("updateCount").asLong()).isEqualTo(2);
        assertThat(count("t")).isZero();
    }

    @Test
    void countsRows() throws Exception {
        assertThat(count("t")).isEqualTo(2);
    }

    @Test
    void explainsAStatement() throws Exception {
        JsonNode plan = json(post200("/explain", """
                {"id": "a", "dataSource": "orders", "sql": "select * from t", "timings": false}"""));

        assertThat(plan.path("root").isNull()).isTrue();
        assertThat(plan.path("raw").asString()).contains("tableScan");
        assertThat(plan.path("timings").asBoolean()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "/run,     '\"sql\": \"select 1\", \"commit\": false'",
        "/count,   '\"sql\": \"select 1\"'",
        "/explain, '\"sql\": \"select 1\", \"timings\": false'"
    })
    void aStatementNeedsAnIdASourceAndSql(String route, String rest) throws Exception {
        assertMissing(route, "{\"dataSource\": \"orders\", " + rest + "}", "id");
        assertMissing(route, "{\"id\": \" \", \"dataSource\": \"orders\", " + rest + "}", "id");
        assertMissing(route, "{\"id\": \"a\", " + rest + "}", "dataSource");
        String withoutSql = rest.replace("\"select 1\"", "null");
        assertMissing(route, "{\"id\": \"a\", \"dataSource\": \"orders\", " + withoutSql + "}", "sql");

        MockHttpServletResponse unknown =
                post(mvc(), route, "{\"id\": \"a\", \"dataSource\": \"payments\", " + rest + "}");
        assertThat(problem(unknown, 404).path("detail").asString()).isEqualTo("Unknown data source 'payments'.");
    }

    /** Each id is kept in memory for as long as a repeat of it may come. */
    @Test
    void anIdHasALimitedLength() throws Exception {
        json(post(mvc(), "/run", run("a".repeat(100), "select 1", false)));

        JsonNode problem = problem(post(mvc(), "/run", run("a".repeat(101), "select 1", false)), 400);

        assertThat(problem.path("parameter").asString()).isEqualTo("id");
        assertThat(problem.path("detail").asString()).isEqualTo("id must not be longer than 100 characters.");
    }

    @Test
    void formatAndCancelNeedTheirOneField() throws Exception {
        assertMissing("/format", "{}", "sql");
        assertMissing("/format", "{\"sql\": \" \"}", "sql");
        assertMissing("/cancel", "{\"id\": \"\"}", "id");
    }

    @Test
    void formatsWithTheApplicationsFormatter() throws Exception {
        MockMvc formatting = mvc(Duration.ofSeconds(30), new HibernateSqlFormatter());

        assertThat(json(get(formatting, "/data-sources")).path("formatter").asBoolean())
                .isTrue();
        assertThat(post(formatting, "/format", "{\"sql\": \"select 'a -- b' from t\"}")
                        .getContentAsString())
                .isEqualTo("{\"sql\":\"    select\\n        'a -- b' \\n    from\\n        t\"}");
    }

    /** A backtick quotes a name on MySQL and nothing elsewhere. */
    @Test
    void theDataSourcesProductDecidesHowTheSqlIsRead() throws Exception {
        MockMvc formatting = mvc(Duration.ofSeconds(30), new HibernateSqlFormatter());
        String sql = "\"sql\": \"select `a` from t\"";

        assertThat(json(post(formatting, "/format", "{" + sql + "}"))
                        .path("sql")
                        .isNull())
                .isTrue();
        pool.setJdbcUrl("jdbc:mysql://localhost/orders");
        assertThat(json(post(formatting, "/format", "{\"dataSource\": \"orders\", " + sql + "}"))
                        .path("sql")
                        .asString())
                .contains("\n");
        assertThat(json(post(formatting, "/format", "{\"dataSource\": \"gone\", " + sql + "}"))
                        .path("sql")
                        .isNull())
                .isTrue();
    }

    @Test
    void sqlThatCannotBeLaidOutFormatsToNull() throws Exception {
        String nothing = "{\"sql\":null}";
        String body = "{\"sql\": \"select 1\"}";

        assertThat(post200("/format", body).getContentAsString()).isEqualTo(nothing);
        assertThat(post(mvc(Duration.ofSeconds(30), sql -> null), "/format", body)
                        .getContentAsString())
                .isEqualTo(nothing);
        MockMvc choking = mvc(Duration.ofSeconds(30), sql -> {
            throw new IllegalStateException("odd SQL");
        });
        assertThat(post(choking, "/format", body).getContentAsString()).isEqualTo(nothing);
    }

    @Test
    void sqlTheFormatterChangedFormatsToNull() throws Exception {
        MockMvc formatting = mvc(Duration.ofSeconds(30), new HibernateSqlFormatter());

        assertThat(post(formatting, "/format", "{\"sql\": \"delete from t -- where id = 1 and x = 2\"}")
                        .getContentAsString())
                .isEqualTo("{\"sql\":null}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"id\": ", "[]", "{\"commit\": \"maybe\"}", "{\"id\": \"a\"}", ""})
    void anUnreadableBodyIsABadRequest(String body) throws Exception {
        assertThat(problem(post(mvc(), "/run", body), 400).path("detail").asString())
                .isEqualTo("The request body is not the JSON this endpoint takes.");
    }

    @Test
    void aRefusedStatementSaysWhy() throws Exception {
        JsonNode problem = problem(post(mvc(), "/run", run("commit", false)), 422);

        assertThat(problem.path("detail").asString()).isNotBlank();
        assertThat(problem.path("sqlState").isNull()).isTrue();
        assertThat(problem.path("vendorCode").isNull()).isTrue();
    }

    @Test
    void aFailedStatementShowsTheDriversErrorAndCodes() throws Exception {
        JsonNode problem = problem(post(mvc(), "/run", run("select * from missing", false)), 422);

        assertThat(problem.path("detail").asString()).contains("Table \"MISSING\" not found");
        assertThat(problem.path("sqlState").asString()).isEqualTo("42S02");
        assertThat(problem.path("vendorCode").asInt()).isEqualTo(42102);
        assertThat(problem.path("cancelled").asBoolean()).isFalse();
        assertThat(problem.path("outcomeUnknown").asBoolean()).isFalse();
    }

    @Test
    void aSecondStatementIsBusyAndACancelledOneSaysSo() throws Exception {
        MockMvc mvc = mvc();
        CompletableFuture<MockHttpServletResponse> first =
                postInBackground(mvc, "/run", run("a", "insert into t select pause() + 10, 'x'", true));
        Gate.awaitEntered();

        JsonNode busy =
                problem(post(mvc, "/count", "{\"id\": \"b\", \"dataSource\": \"orders\", \"sql\": \"select 1\"}"), 409);
        assertThat(busy.path("cancelled").asBoolean()).isFalse();

        assertThat(json(post(mvc, "/cancel", "{\"id\": \"b\"}"))
                        .path("cancelled")
                        .asBoolean())
                .isFalse();
        assertThat(json(post(mvc, "/cancel", "{\"id\": \"a\"}"))
                        .path("cancelled")
                        .asBoolean())
                .isTrue();
        Gate.open();

        JsonNode cancelled = problem(first.get(10, TimeUnit.SECONDS), 409);
        assertThat(cancelled.path("cancelled").asBoolean()).isTrue();
        assertThat(count("t")).isEqualTo(2);
    }

    /** Chromium sends a POST again by itself when a reused connection drops before the answer. */
    @Test
    void aRepeatedRunIsRefusedAndSaysWhatIsKnown() throws Exception {
        MockMvc mvc = mvc();
        String committed = run("a", "insert into t values (3, 'eve')", true);
        String rolledBack = run("b", "insert into t values (4, 'bob')", false);
        json(post(mvc, "/run", committed));
        json(post(mvc, "/run", rolledBack));

        JsonNode unknown = problem(post(mvc, "/run", committed), 409);
        assertThat(unknown.path("outcomeUnknown").asBoolean()).isTrue();
        assertThat(unknown.path("detail").asString())
                .isEqualTo(
                        "This statement was already received. It runs only once. It may still be running. Its outcome"
                                + " is not known here: its changes may or may not have been committed. Check the data before"
                                + " you run it again.");
        JsonNode known = problem(post(mvc, "/run", rolledBack), 409);
        assertThat(known.path("outcomeUnknown").asBoolean()).isFalse();
        assertThat(known.path("cancelled").asBoolean()).isFalse();
        assertThat(known.path("detail").asString())
                .isEqualTo("This statement was already received. It runs only once. It may still be running. SQL Studio"
                        + " does not commit its changes. Try again for its answer.");
        assertThat(count("t")).isEqualTo(3);
    }

    @ParameterizedTest
    @CsvSource({"/count, ''", "/explain, ', \"timings\": false'"})
    void aRepeatedCountOrExplainIsRefused(String route, String rest) throws Exception {
        MockMvc mvc = mvc();
        String body = "{\"id\": \"a\", \"dataSource\": \"orders\", \"sql\": \"select * from t\"" + rest + "}";
        json(post(mvc, route, body));

        JsonNode repeated = problem(post(mvc, route, body), 409);

        assertThat(repeated.path("detail").asString()).startsWith("This statement was already received.");
        assertThat(repeated.path("outcomeUnknown").asBoolean()).isFalse();
    }

    @Test
    void aRepeatOfARunningStatementIsNotTakenForAnotherOne() throws Exception {
        MockMvc mvc = mvc();
        String insert = run("a", "insert into t select pause() + 10, 'x'", true);
        CompletableFuture<MockHttpServletResponse> first = postInBackground(mvc, "/run", insert);
        Gate.awaitEntered();

        JsonNode repeated = problem(post(mvc, "/run", insert), 409);
        Gate.open();

        assertThat(repeated.path("detail").asString()).startsWith("This statement was already received.");
        assertThat(repeated.path("outcomeUnknown").asBoolean()).isTrue();
        json(first.get(10, TimeUnit.SECONDS));
        assertThat(count("t")).isEqualTo(3);
    }

    @Test
    void aRequestRefusedBeforeItRanKeepsItsId() throws Exception {
        MockMvc mvc = mvc();
        CompletableFuture<MockHttpServletResponse> first =
                postInBackground(mvc, "/run", run("a", "insert into t select pause() + 10, 'x'", false));
        Gate.awaitEntered();
        String second = run("b", "delete from t", true);
        assertThat(problem(post(mvc, "/run", second), 409).path("detail").asString())
                .startsWith("Another statement is running");
        Gate.open();
        json(first.get(10, TimeUnit.SECONDS));

        problem(post(mvc, "/run", run("b", " ", true)), 400);
        problem(post(mvc, "/run", run("b", "rollback", true)), 422);
        json(post(mvc, "/run", second));

        assertThat(count("t")).isZero();
    }

    @Test
    void aStatementPastTheTimeoutIsAGatewayTimeout() throws Exception {
        MockHttpServletResponse response = post(
                mvc(Duration.ofSeconds(1), SqlFormatter.NONE),
                "/run",
                run("select sum(x) from system_range(1, 1000000000000)", false));

        assertThat(problem(response, 504).path("detail").asString())
                .isEqualTo("The statement was stopped after 1 second.");
    }

    @Test
    void aCommitWithoutAClearAnswerSaysTheOutcomeIsUnknown() throws Exception {
        dataSources.put("orders", new RecordingDataSource(database, true, false).failing("commit"));

        JsonNode problem = problem(post(mvc(), "/run", run("delete from t where id = 1", true)), 500);

        assertThat(problem.path("outcomeUnknown").asBoolean()).isTrue();
        assertThat(problem.path("detail").asString())
                .contains("may or may not have been committed")
                .contains("commit failed");
    }

    /** H2 stands in for a MySQL that cannot say what a rollback left. */
    @Test
    void aFailureThatMayHaveLeftAChangeSaysSoBesideTheDriversError() throws Exception {
        dataSources.put(
                "orders",
                new RecordingDataSource(database, true, false).reporting("jdbc:mysql://localhost/x", "MySQL"));

        JsonNode problem = problem(post(mvc(), "/run", run("insert into t values (1, 'eve')", false)), 422);

        assertThat(problem.path("detail").asString())
                .contains("primary key violation")
                .endsWith("\nSQL Studio could not check the rollback. If the table does not take part in transactions,"
                        + " such as a MyISAM table, what the statement had changed stayed.");
        assertThat(problem.path("sqlState").asString()).isEqualTo("23505");
        assertThat(problem.path("vendorCode").asInt()).isEqualTo(23505);
    }

    /** Hikari alone would say only that no connection was available. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aStoppedDatabaseIsNamedAndTheNextRunWorksOnceItIsBack(boolean connectedBefore) throws Exception {
        Server server = h2Server("0").start();
        String port = String.valueOf(server.getPort());
        // both failures are the pool's own to report, at WARN and ERROR
        try (LogCapture log = LogCapture.attach("com.zaxxer.hikari", null);
                HikariDataSource remote = new SettledHikariDataSource()) {
            remote.setJdbcUrl("jdbc:h2:tcp://localhost:" + port + "/mem:remote");
            remote.setUsername("sa");
            remote.setMaximumPoolSize(2);
            remote.setMinimumIdle(0);
            // H2's driver tries a refused connection for about 1.5 seconds before it says so
            remote.setConnectionTimeout(5_000);
            dataSources.put("orders", remote);
            MockMvc mvc = mvc();
            if (connectedBefore) {
                json(post(mvc, "/run", run("select 1", false)));
            }
            server.stop();

            long start = System.nanoTime();
            JsonNode problem = problem(post(mvc, "/run", run("select 1", false)), 422);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
            assertThat(problem.path("detail").asString()).contains("Connection refused");
            assertThat(problem.path("sqlState").asString()).isEqualTo("90067");
            assertThat(log.events())
                    .allSatisfy(event -> assertThat(event.getFormattedMessage()).doesNotContain("select 1"));

            server = h2Server(port).start();
            assertThat(json(post(mvc, "/run", run("select 1", false)))
                            .path("outcome")
                            .asString())
                    .isEqualTo("READ");
        } finally {
            server.stop();
        }
    }

    /** A driver can put the statement or its data in any exception, and Spring logs what it reads, writes and resolves. */
    @Test
    void nothingOfTheStatementOrItsAnswerIsLogged() throws Exception {
        try (LogCapture web = LogCapture.attach(SPRING_WEB, Level.TRACE);
                LogCapture peekaboot = LogCapture.attach("org.peekaboot", Level.TRACE)) {
            MockMvc mvc = mvc(Duration.ofSeconds(30), sql -> sql);
            post(mvc, "/run", run("select 'hush' as hush", false));
            post(mvc, "/run", run("select * from hush", false));
            post(mvc, "/run", run("hush", false));
            post(mvc, "/run", "{\"sql\": hush}");
            post(mvc, "/count", "{\"id\": \"b\", \"dataSource\": \"orders\", \"sql\": \"select 'hush'\"}");
            post(mvc, "/explain", """
                    {"id": "a", "dataSource": "orders", "sql": "select 'hush'", "timings": false}""");
            post(mvc, "/format", "{\"sql\": \"select 'hush'\"}");

            assertThat(web.events())
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .anyMatch(m -> m.contains("Read \""));
            assertThat(web.events())
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .anyMatch(m -> m.contains("Writing"));
            for (LogCapture log : List.of(web, peekaboot)) {
                assertThat(log.events()).noneMatch(SqlStudioControllerTest::tellsTheSecret);
            }
        }
    }

    @Test
    void aDriversUncheckedFailureIsAnsweredAndNotThrown() throws Exception {
        dataSources.put(
                "orders",
                new RecordingDataSource(database, true, false)
                        .failing("createStatement", new IllegalStateException("driver broke")));

        assertThat(problem(post(mvc(), "/run", run("select 1", false)), 500)
                        .path("detail")
                        .asString())
                .isEqualTo("java.lang.IllegalStateException: driver broke");
    }

    private static boolean tellsTheSecret(ILoggingEvent event) {
        boolean inMessage = event.getFormattedMessage().toLowerCase(Locale.ROOT).contains("hush");
        return inMessage
                || (event.getThrowableProxy() != null
                        && String.valueOf(event.getThrowableProxy().getMessage())
                                .contains("hush"));
    }

    private static Server h2Server(String port) throws SQLException {
        return Server.createTcpServer("-tcpPort", port, "-ifNotExists");
    }

    private MockMvc mvc() {
        return mvc(Duration.ofSeconds(30), SqlFormatter.NONE);
    }

    private MockMvc mvc(Duration timeout, SqlFormatter formatter) {
        RunningStatements running = new RunningStatements();
        StudioDataSources studioDataSources = new StudioDataSources(dataSources, hikari);
        StudioConnections connections = new StudioConnections(hikari::evict, studioDataSources::productOf);
        StudioStatements statements = new StudioStatements(
                studioDataSources,
                new StatementRunner(connections, running, timeout),
                new StatementExplainer(connections, running, new PlanReaders(List.of(new RawPlanReader())), timeout),
                running);
        Studio studio = new Studio(
                studioDataSources,
                new TracedDataSources(() -> traces, () -> new DataSourceMatcher(dataSources, hikari::poolNameOf)),
                statements,
                new StudioFormatter(formatter, studioDataSources),
                CsrfTokenReader.NONE);
        OwnPageOnly ownPageOnly = new OwnPageOnly(PeekabootPaths.defaults());
        HttpMessageConverters.ServerBuilder converters =
                HttpMessageConverters.forServer().registerDefaults();
        new PeekabootWebConfig().configureMessageConverters(converters);
        return MockMvcBuilders.standaloneSetup(
                        new SqlStudioController(ownPageOnly, studio),
                        new DataSourceMatchController(ownPageOnly, studio))
                .setControllerAdvice(new ApiProblemHandler(), new ApplicationsAdvice())
                .defaultRequest(MockMvcRequestBuilders.get("/")
                        .header(OwnPageOnly.HEADER, "1")
                        .header("Sec-Fetch-Site", "same-origin"))
                .setMessageConverters(StreamSupport.stream(converters.build().spliterator(), false)
                        .toArray(HttpMessageConverter[]::new))
                .build();
    }

    /** Under an id of its own, as the page sends it: the server runs an id once. */
    private static String run(String sql, boolean commit) {
        return run("r" + IDS.incrementAndGet(), sql, commit);
    }

    private static String run(String id, String sql, boolean commit) {
        return PeekabootJson.MAPPER.writeValueAsString(
                Map.of("id", id, "dataSource", "orders", "sql", sql, "commit", commit));
    }

    private MockHttpServletResponse post200(String route, String body) throws Exception {
        MockHttpServletResponse response = post(mvc(), route, body);
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return response;
    }

    private static MockHttpServletResponse post(MockMvc mvc, String route, String body) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.post(SqlStudioController.PATH + route)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn()
                .getResponse();
    }

    private static CompletableFuture<MockHttpServletResponse> postInBackground(MockMvc mvc, String route, String body) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return post(mvc, route, body);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static MockHttpServletResponse get(MockMvc mvc, String route) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.get(SqlStudioController.PATH + route))
                .andReturn()
                .getResponse();
    }

    private void assertMissing(String route, String body, String field) throws Exception {
        JsonNode problem = problem(post(mvc(), route, body), 400);
        assertThat(problem.path("parameter").asString()).isEqualTo(field);
        assertThat(problem.path("detail").asString()).isEqualTo(field + " is required.");
    }

    private static JsonNode problem(MockHttpServletResponse response, int status) throws Exception {
        JsonNode problem = PeekabootJson.MAPPER.readTree(response.getContentAsString());
        assertThat(response.getStatus()).as(problem.toString()).isEqualTo(status);
        assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(problem.path("status").asInt()).isEqualTo(status);
        return problem;
    }

    private static JsonNode json(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return PeekabootJson.MAPPER.readTree(response.getContentAsString());
    }

    private long count(String table) throws Exception {
        return json(post200(
                        "/count",
                        "{\"id\": \"c\", \"dataSource\": \"orders\", \"sql\": \"select * from " + table + "\"}"))
                .path("count")
                .asLong();
    }

    private void execute(String sql) throws SQLException {
        try (Connection connection = database.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    /** An application's catch-all, which must not answer in the controller's place. */
    @ControllerAdvice
    @Order(Ordered.HIGHEST_PRECEDENCE)
    static class ApplicationsAdvice {

        @ExceptionHandler(TurnedAwayException.class)
        ResponseEntity<String> anything() {
            return ResponseEntity.ok("the application's answer");
        }
    }
}

package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.peekaboot.testingapp.integration.SqlStudioApi.newId;
import static org.peekaboot.testingapp.integration.SqlStudioApi.ok;
import static org.peekaboot.testingapp.ui.SqlStudioPage.EXPLAIN;
import static org.peekaboot.testingapp.ui.SqlStudioPage.FINDINGS;
import static org.peekaboot.testingapp.ui.SqlStudioPage.STEPS;
import static org.peekaboot.testingapp.ui.SqlStudioPage.SUMMARY;
import static org.peekaboot.testingapp.ui.SqlStudioPage.TIMINGS;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testingapp.integration.SqlStudioApi;
import org.peekaboot.testingapp.integration.StartsContainers;
import org.peekaboot.testingapp.integration.TestImages;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

/** The two databases whose plans are read as a tree, behind an application that uses both: its endpoints and its tab. */
@StartsContainers
@Import(SqlStudioPlansIT.ReportingDataSource.class)
@SpringBootTest(classes = TestingApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SqlStudioPlansIT extends PlaywrightTestBase {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(TestImages.POSTGRES);

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer(TestImages.MYSQL);

    @DynamicPropertySource
    static void databases(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("app.datasource.inventory.url", MYSQL::getJdbcUrl);
        registry.add("app.datasource.inventory.username", MYSQL::getUsername);
        registry.add("app.datasource.inventory.password", MYSQL::getPassword);
    }

    /** Not HikariCP, so nobody knows its database before the first connection. */
    @TestConfiguration
    static class ReportingDataSource {

        @Bean(defaultCandidate = false)
        DataSource reportingDataSource() {
            return new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        }

        /** In a request the first query would start datasource-proxy's slow query thread, which Tomcat takes for a leak. */
        @Bean
        ApplicationRunner firstQuery(@Qualifier("reportingDataSource") DataSource reporting) {
            return arguments -> new JdbcTemplate(reporting).execute("select 1");
        }
    }

    /** One of the 20,000 rows has the value 5. */
    @BeforeAll
    static void createNumbers() throws SQLException {
        execute(
                POSTGRES,
                "create table numbers as select n as id, n as value from generate_series(1, 20000) n",
                "analyze numbers");
        execute(
                MYSQL,
                // the default 20 random pages estimate the rows anywhere between 6,000 and 41,000
                "create table numbers (id int primary key, value int) stats_sample_pages = 1000",
                "insert into numbers with recursive n (x) as (select 1 union all select x + 1 from n where x < 1000)"
                        + " select a.x + 1000 * (b.x - 1), a.x + 1000 * (b.x - 1) from n a join n b on b.x <= 20",
                "analyze table numbers");
    }

    @Test
    void theDataSourcesSayWhatTheirDatabasesExplain() {
        JsonNode sources = ok(SqlStudioApi.on(port).get("/data-sources")).path("dataSources");

        assertThat(sources.valueStream())
                .extracting(
                        source -> source.path("product").stringValue(null),
                        source -> source.path("explain").asString(),
                        source -> source.path("timings").asBoolean(),
                        source -> source.path("explainsChanges").asBoolean())
                .containsExactlyInAnyOrder(
                        tuple("POSTGRESQL", "TREE", true, true),
                        tuple("MYSQL", "TREE", true, false),
                        tuple(null, "RAW", true, true));
    }

    @ParameterizedTest
    @CsvSource({"dataSource, public.person", "inventoryDataSource, test.product"})
    void bothAnswerWithATree(String dataSource, String table) {
        JsonNode plan = ok(SqlStudioApi.on(port)
                .post(
                        "/explain",
                        Map.of(
                                "id",
                                newId(),
                                "dataSource",
                                dataSource,
                                "sql",
                                "select * from " + table,
                                "timings",
                                true)));

        assertThat(plan.path("timings").asBoolean()).isTrue();
        assertThat(plan.path("root").path("target").asString()).isEqualTo(table);
        assertThat(plan.path("root").path("timeMs").isNumber()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "dataSource, public.numbers, 1, 1, 'Expected to read 20,000 rows of public.numbers and keep'",
        "reportingDataSource, public.numbers, 1, 1, 'Expected to read 20,000 rows of public.numbers and keep'",
        "inventoryDataSource, test.numbers, '20,000', '20,000',"
                + " 'Expected to read 20,000 rows of test.numbers without an index.'"
    })
    void theTabShowsThePlanOfEach(String dataSource, String table, String estimated, String read, String expected) {
        openDashboard("#sql-studio", Dashboard.tabReadySelector("sql-studio"));
        SqlStudioPage studio = new SqlStudioPage(page);
        studio.selectSource(dataSource);
        String sql = "select id from numbers where value = 5";

        studio.explain(EXPLAIN, sql);
        assertThat(page.textContent(SUMMARY)).contains("Estimates only on " + dataSource);
        assertThat(figuresOf(table)).isEqualTo(estimated + " #");
        assertThat(page.locator(FINDINGS).allTextContents()).anyMatch(finding -> finding.contains(expected));

        studio.awaitRunnable();
        studio.explain(TIMINGS, sql);
        assertThat(page.textContent(SUMMARY)).contains("With real timings on " + dataSource);
        assertThat(figuresOf(table)).isEqualTo(estimated + " " + read + " 1 # # #");
        assertThat(page.locator(FINDINGS).allTextContents())
                .anyMatch(finding -> finding.contains("Read 20,000 rows of " + table + " and kept 1."));
    }

    /** The figures of the step that reads {@code table}, with a # for each time and cost. */
    private String figuresOf(String table) {
        return page
                .locator(STEPS + ":has([role=rowheader]:has-text('" + table + "')) [role=cell]")
                .allTextContents()
                .stream()
                .map(figure -> figure.replaceFirst("^<?[\\d,]+\\.\\d\\d$", "#"))
                .collect(Collectors.joining(" "));
    }

    private static void execute(JdbcDatabaseContainer<?> database, String... statements) throws SQLException {
        try (Connection connection = DriverManager.getConnection(
                        database.getJdbcUrl(), database.getUsername(), database.getPassword());
                Statement statement = connection.createStatement()) {
            for (String sql : List.of(statements)) {
                statement.execute(sql);
            }
        }
    }
}

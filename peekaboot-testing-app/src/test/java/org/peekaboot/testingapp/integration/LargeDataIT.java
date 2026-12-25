package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

/**
 * Profile {@code large-data} on PostgreSQL: the migrations, the large seed and the plan of the tracking query. It seeds
 * far fewer parcels than the profile does, still enough for the plan's finding, which needs 10,000 rows read.
 */
@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "spring.flyway.placeholders.parcels=" + LargeDataIT.PARCELS,
            "spring.jpa.hibernate.ddl-auto=none"
        })
@ActiveProfiles({"test", "large-data"})
class LargeDataIT extends TestingAppITBase {

    static final int PARCELS = 20_000;

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(TestImages.POSTGRES);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private DataSource dataSource;

    @Autowired
    private Flyway flyway;

    @Test
    void theSeedFillsTheTableAroundTheOneParcel() {
        assertThat(count("SELECT count(*) FROM tracking_event"))
                .as("six events for each parcel, and for the one V7 seeds")
                .isEqualTo(6 * PARCELS + 6);
        assertThat(count("SELECT count(*) FROM tracking_event WHERE parcel_number = 'PB-4711-2093'"))
                .isEqualTo(6);
        assertThat(count("SELECT count(*) FROM tracking_event WHERE parcel_number !~ '^PB-\\d{4}-\\d{4}$'"))
                .isZero();
        assertThat(count("SELECT count(DISTINCT parcel_number) FROM (SELECT parcel_number FROM tracking_event"
                        + " WHERE parcel_number <> 'PB-4711-2093' ORDER BY ctid LIMIT 1000) first_rows"))
                .as("parcels in 1,000 neighbouring rows, mixed as in a table written as the events happen")
                .isGreaterThan(100);
        assertThat(count("SELECT count(*) FROM (SELECT status, lag(status) OVER (PARTITION BY parcel_number"
                        + " ORDER BY happened_at) AS before FROM tracking_event) events"
                        + " WHERE status = 'Delivered' AND before IS DISTINCT FROM 'Out for delivery'"))
                .as("parcels delivered without having been out for delivery just before")
                .isZero();
    }

    @Test
    void theSeedRunsAgainWithoutDoublingRows() throws IOException {
        long rows = count("SELECT count(*) FROM tracking_event");
        // Flyway skips a script it already ran, so its statements run here with the placeholder filled in
        String seed = new ClassPathResource("db/large-data/R__tracking-events.sql")
                .getContentAsString(StandardCharsets.UTF_8)
                .replace("${parcels}", String.valueOf(PARCELS));

        new ResourceDatabasePopulator(new ByteArrayResource(seed.getBytes(StandardCharsets.UTF_8))).execute(dataSource);

        assertThat(count("SELECT count(*) FROM tracking_event")).isEqualTo(rows);
    }

    /** The database of a normal run keeps the large seed's entry in Flyway's history. */
    @Test
    void aRunWithoutTheProfileStillStartsOnTheSameDatabase() {
        Flyway withoutProfile = Flyway.configure()
                .configuration(flyway.getConfiguration())
                .locations("classpath:db/migration")
                .load();

        assertThat(withoutProfile.validateWithResult().validationSuccessful).isTrue();
    }

    /** What SQL Studio shows for the statement the page ran, with the parcel number filled in. */
    @Test
    void thePagesQueryScansTheWholeTableUntilTheParcelNumberIsIndexed() {
        String sql = theStatementOfThePage();

        JsonNode unindexed = explain(sql);
        assertThat(steps(unindexed.path("root"))).anySatisfy(step -> {
            assertThat(step.path("operation").asString()).contains("Seq Scan");
            assertThat(step.path("target").asString()).startsWith("public.tracking_event");
        });
        assertThat(findings(unindexed)).contains("DISCARDING_SCAN");

        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("CREATE INDEX tracking_event_parcel ON tracking_event (parcel_number)")
                .update();
        try {
            JsonNode indexed = explain(sql);
            assertThat(steps(indexed.path("root")))
                    .noneSatisfy(step ->
                            assertThat(step.path("operation").asString()).contains("Seq Scan"));
            assertThat(findings(indexed)).doesNotContain("DISCARDING_SCAN", "LARGE_SCAN");
        } finally {
            jdbc.sql("DROP INDEX tracking_event_parcel").update();
        }
    }

    private String theStatementOfThePage() {
        String traceId = traces.get("/tracking/PB-4711-2093");
        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);
        JsonNode statement =
                TraceQueries.queryContaining(trace, "tracking_event").path("statement");
        // served as the SQL literal SQL Studio fills in
        String parcelNumber = statement.path("parameters").path(0).path(0).asString();
        assertThat(parcelNumber).isEqualTo("'PB-4711-2093'");
        return statement.path("text").asString().replace("?", parcelNumber);
    }

    private JsonNode explain(String sql) {
        return SqlStudioApi.ok(SqlStudioApi.on(port)
                .post(
                        "/explain",
                        Map.of("id", SqlStudioApi.newId(), "dataSource", "dataSource", "sql", sql, "timings", true)));
    }

    private static Stream<JsonNode> stepsOf(JsonNode step) {
        return Stream.concat(
                Stream.of(step), step.path("children").valueStream().flatMap(LargeDataIT::stepsOf));
    }

    private static List<JsonNode> steps(JsonNode root) {
        return stepsOf(root).toList();
    }

    private static List<String> findings(JsonNode plan) {
        return plan.path("findings")
                .valueStream()
                .map(finding -> finding.path("type").asString())
                .toList();
    }

    private long count(String sql) {
        return JdbcClient.create(dataSource).sql(sql).query(Long.class).single();
    }
}

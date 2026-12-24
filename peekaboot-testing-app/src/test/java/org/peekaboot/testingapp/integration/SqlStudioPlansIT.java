package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.peekaboot.testingapp.integration.SqlStudioApi.newId;
import static org.peekaboot.testingapp.integration.SqlStudioApi.ok;

import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

/** The two databases whose plans are read as a tree, behind the endpoints of an application that uses both. */
@StartsContainers
@SpringBootTest(classes = TestingApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class SqlStudioPlansIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(TestImages.POSTGRES);

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer(TestImages.MYSQL);

    @LocalServerPort
    private int port;

    private SqlStudioApi studio;

    @DynamicPropertySource
    static void databases(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("app.datasource.inventory.url", MYSQL::getJdbcUrl);
        registry.add("app.datasource.inventory.username", MYSQL::getUsername);
        registry.add("app.datasource.inventory.password", MYSQL::getPassword);
    }

    @BeforeEach
    void openStudio() {
        studio = new SqlStudioApi(new PeekabootApi(port));
    }

    @Test
    void theDataSourcesSayWhatTheirDatabasesExplain() {
        JsonNode sources = ok(studio.get("/data-sources")).path("dataSources");

        assertThat(sources.valueStream())
                .extracting(
                        source -> source.path("product").asString(),
                        source -> source.path("explain").asString(),
                        source -> source.path("timings").asBoolean(),
                        source -> source.path("explainsChanges").asBoolean())
                .containsExactlyInAnyOrder(
                        tuple("POSTGRESQL", "TREE", true, true), tuple("MYSQL", "TREE", true, false));
    }

    @ParameterizedTest
    @CsvSource({"dataSource, public.person", "inventoryDataSource, test.product"})
    void bothAnswerWithATree(String dataSource, String table) {
        JsonNode plan = ok(studio.post(
                "/explain",
                Map.of("id", newId(), "dataSource", dataSource, "sql", "select * from " + table, "timings", true)));

        assertThat(plan.path("timings").asBoolean()).isTrue();
        assertThat(plan.path("root").path("target").asString()).isEqualTo(table);
        assertThat(plan.path("root").path("timeMs").isNumber()).isTrue();
    }
}

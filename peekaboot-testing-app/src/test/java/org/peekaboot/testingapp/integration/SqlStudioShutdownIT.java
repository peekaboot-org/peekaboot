package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.peekaboot.testingapp.TestingApp;
import org.peekaboot.testsupport.ResultSets;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

/** The graceful shutdown of the web server waits for a running statement, which would then still commit. */
// Boots its own application outside spring-test's context-load lock, like AutoSecuredDashboardIT.
@Isolated
class SqlStudioShutdownIT {

    private static final String URL = "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";

    private static final String USER = "sa";
    private static final String PASSWORD = "shutdown";

    /** Runs until it is cancelled. */
    private static final String ENDLESS_UPDATE =
            "update kept set id = 2 where (select sum(x) from system_range(1, 1000000000000)) > 0";

    @Test
    void aRunningStatementIsCancelledBeforeTheWebServerWaitsForIt() throws SQLException {
        try (Connection database = DriverManager.getConnection(URL, USER, PASSWORD);
                Statement look = database.createStatement()) {
            look.execute("create table kept (id int)");
            look.execute("insert into kept values (1)");
            CompletableFuture<ResponseEntity<String>> answer;
            try (ConfigurableApplicationContext app = new SpringApplicationBuilder(TestingApp.class)
                    .profiles("test")
                    .run(
                            "--server.port=0",
                            "--spring.datasource.url=" + URL,
                            "--spring.datasource.username=" + USER,
                            "--spring.datasource.password=" + PASSWORD,
                            "--peekaboot.sql-studio.timeout=20s")) {
                SqlStudioApi studio = SqlStudioApi.on(
                        ((WebServerApplicationContext) app).getWebServer().getPort());
                answer = CompletableFuture.supplyAsync(() -> studio.run("dataSource", ENDLESS_UPDATE, true));
                await().until(() -> isRunning(look));
            }

            assertThat(answer).succeedsWithin(Duration.ofSeconds(1));
            JsonNode problem = SqlStudioApi.problem(answer.join(), 409);
            assertThat(problem.path("detail").asString())
                    .isEqualTo("The statement was cancelled because the application is shutting down.");
            assertThat(problem.path("cancelled").asBoolean()).isTrue();
            try (ResultSet kept = look.executeQuery("select id from kept")) {
                ResultSets.assertHasRow(kept);
                assertThat(kept.getInt(1)).isEqualTo(1);
            }
        }
    }

    private static boolean isRunning(Statement look) throws SQLException {
        try (ResultSet sessions = look.executeQuery("select count(*) from information_schema.sessions"
                + " where executing_statement like 'update kept%'")) {
            return sessions.next() && sessions.getInt(1) == 1;
        }
    }
}

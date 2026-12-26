package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.peekaboot.backend.sqlstudio.web.SqlStudioController;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

/** SQL Studio's endpoints on the running app, asked the way the dashboard's own page asks them. */
public final class SqlStudioApi {

    static final String PATH = SqlStudioController.PATH;

    private final PeekabootApi api;

    SqlStudioApi(PeekabootApi api) {
        this.api = fromThePage(api);
    }

    /** For the application at {@code port} of this host. */
    public static SqlStudioApi on(int port) {
        return new SqlStudioApi(new PeekabootApi(port));
    }

    /** Adds to {@code api} the header and the browser's word that every request from the page carries. */
    static PeekabootApi fromThePage(PeekabootApi api) {
        return api.withHeader("X-Peekaboot-Sql-Studio", "1").withHeader("Sec-Fetch-Site", "same-origin");
    }

    SqlStudioApi withHeader(String name, String value) {
        return new SqlStudioApi(api.withHeader(name, value));
    }

    public ResponseEntity<String> get(String route) {
        return api.restClient()
                .get()
                .uri(PATH + route)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, response) -> {})
                .toEntity(String.class);
    }

    public ResponseEntity<String> post(String route, Object body) {
        return api.postJson(PATH + route, body);
    }

    /** The server takes an id once, so a test class sharing its application with others needs new ones. */
    public static String newId() {
        return UUID.randomUUID().toString();
    }

    ResponseEntity<String> run(String dataSource, String sql, boolean commit) {
        return run(newId(), dataSource, sql, commit);
    }

    ResponseEntity<String> run(String id, String dataSource, String sql, boolean commit) {
        return post("/run", Map.of("id", id, "dataSource", dataSource, "sql", sql, "commit", commit));
    }

    public static JsonNode ok(ResponseEntity<String> answer) {
        assertThat(answer.getStatusCode().value()).as(answer.getBody()).isEqualTo(200);
        return PeekabootApi.readJson(answer.getBody());
    }

    static JsonNode problem(ResponseEntity<String> answer, int status) {
        assertThat(answer.getStatusCode().value()).as(answer.getBody()).isEqualTo(status);
        assertThat(answer.getHeaders().getContentType()).hasToString("application/problem+json");
        return PeekabootApi.readJson(answer.getBody());
    }
}

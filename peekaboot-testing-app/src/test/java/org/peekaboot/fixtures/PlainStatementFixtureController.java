package org.peekaboot.fixtures;

import javax.sql.DataSource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Runs, as plain statements, an H2 {@code MERGE ... KEY} that JSqlParser rejects, so datasource-micrometer's
 * OpenTelemetry convention records no text for it; its literals stand for data no trace may show.
 */
@RestController
public class PlainStatementFixtureController {

    public static final String PATH = "/fixtures/plain-statement";

    public static final String SECRET = "pk-secret-42";

    private static final String MERGE = "MERGE INTO walk_gap_scratch KEY (id) VALUES (1, '" + SECRET + "')";

    private final JdbcTemplate jdbcTemplate;

    public PlainStatementFixtureController(DataSource dataSource) {
        this.jdbcTemplate = new JdbcTemplate(dataSource);
    }

    @GetMapping(value = PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String plainStatement() {
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS walk_gap_scratch (id INT PRIMARY KEY, note VARCHAR(64))");
        jdbcTemplate.execute(MERGE);
        return "merged";
    }
}

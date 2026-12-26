package org.peekaboot.fixtures;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Runs, on the H2 {@code DataSource}, a call and a batch whose literals stand for data no trace may show, and a
 * prepared statement that keeps its placeholder.
 */
@RestController
public class LiteralStatementsFixtureController {

    public static final String PATH = "/fixtures/literal-statements";

    public static final String SECRET_CALL = "pk-secret-call-29";

    public static final String SECRET_BATCH = "pk-secret-batch-31";

    private final DataSource dataSource;

    public LiteralStatementsFixtureController(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @GetMapping(value = PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String literalStatements() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE IF NOT EXISTS literal_scratch (id INT, note VARCHAR(64))");
                statement.addBatch("INSERT INTO literal_scratch VALUES (1, '" + SECRET_BATCH + "')");
                statement.addBatch("INSERT INTO literal_scratch VALUES (2, '" + SECRET_BATCH + "')");
                statement.executeBatch();
            }
            try (CallableStatement call = connection.prepareCall("{call CONCAT('" + SECRET_CALL + "', 42)}")) {
                call.execute();
            }
            try (PreparedStatement prepared =
                    connection.prepareStatement("SELECT note FROM literal_scratch WHERE id = ?")) {
                prepared.setInt(1, 1);
                prepared.executeQuery().close();
            }
        }
        return "done";
    }
}

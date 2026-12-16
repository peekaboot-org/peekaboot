package org.peekaboot.fixtures;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Calls a stored procedure on the inventory MySQL twice: once with a bind parameter, once in JDBC escape syntax
 * with a literal that stands for data no trace may show. datasource-micrometer's OpenTelemetry convention records
 * no query text for a {@code CallableStatement}.
 */
@RestController
public class StoredProcedureFixtureController {

    public static final String PATH = "/fixtures/stored-procedure";

    public static final String SECRET = "pk-secret-call-17";

    private final DataSource inventory;

    public StoredProcedureFixtureController(DataSource inventory) {
        this.inventory = inventory;
    }

    @GetMapping(value = PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String call() throws SQLException {
        try (Connection connection = inventory.getConnection()) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE PROCEDURE IF NOT EXISTS pk_note(IN note VARCHAR(64)) SELECT note");
            }
            try (CallableStatement call = connection.prepareCall("call pk_note(?)")) {
                call.setString(1, "visitor");
                call.execute();
            }
            try (CallableStatement call = connection.prepareCall("{call pk_note('" + SECRET + "')}")) {
                call.execute();
            }
        }
        return "called";
    }
}

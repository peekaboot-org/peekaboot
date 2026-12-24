package org.peekaboot.backend.sqlstudio.plan;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.sqlstudio.CheckedStatement;
import org.peekaboot.backend.sqlstudio.DriverFailure;
import org.peekaboot.backend.sqlstudio.StatementKind;
import org.peekaboot.backend.sqlstudio.StatementRefusedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/** Reads MySQL's JSON plan in the version that has timings, and shows a plain EXPLAIN where the server has none. */
public final class MySqlPlanReader implements PlanReader {

    private static final Logger log = LoggerFactory.getLogger(MySqlPlanReader.class);

    private static final String FORMAT_VERSION = "explain_json_format_version";
    private static final String SET_FORMAT_VERSION = "SET SESSION " + FORMAT_VERSION + " = ";
    private static final String VERSION_WITH_TIMINGS = "2";

    @Override
    public boolean supports(DatabaseMetaData metaData) throws SQLException {
        return "MySQL".equals(metaData.getDatabaseProductName()) && !RawPlanReader.isMariaDb(metaData);
    }

    @Override
    public StatementPlan explain(Connection connection, CheckedStatement statement, boolean timings, PlanCall call)
            throws SQLException {
        if (statement.kind() == StatementKind.CHANGE) {
            throw new StatementRefusedException("MySQL does not explain a change to rows on a read-only connection."
                    + " Explain a SELECT with the same conditions instead.");
        }
        String version = formatVersion(connection, call);
        if (version == null) {
            if (timings) {
                throw new StatementRefusedException("Real timings need MySQL 8.3 or later.");
            }
            return RawPlanReader.explain(connection, statement, call);
        }
        String sql = (timings ? "EXPLAIN ANALYZE FORMAT=JSON " : "EXPLAIN FORMAT=JSON ") + statement.sql();
        try (Statement explain = connection.createStatement()) {
            if (!VERSION_WITH_TIMINGS.equals(version)) {
                call.run(explain, () -> explain.execute(SET_FORMAT_VERSION + VERSION_WITH_TIMINGS));
            }
            return read(call.run(explain, () -> PlanText.of(explain.executeQuery(sql))), statement.sql(), timings);
        } finally {
            if (!VERSION_WITH_TIMINGS.equals(version)) {
                restoreFormatVersion(connection, version);
            }
        }
    }

    /** {@code sql}: the statement {@code raw} is the plan of. */
    static StatementPlan read(String raw, String sql, boolean timings) {
        JsonNode answer = PlanJson.parse(raw);
        JsonNode plan = answer.has("query_plan") ? answer.path("query_plan") : answer;
        if (!plan.has("operation")) {
            return StatementPlan.rawOnly(raw, timings);
        }
        String query = Objects.requireNonNullElse(PlanJson.text(answer, "query"), "");
        return StatementPlan.of(MySqlPlanTree.of(plan, query, sql, timings), raw, timings);
    }

    /** Null on a server that does not know the setting. */
    private static @Nullable String formatVersion(Connection connection, PlanCall call) throws SQLException {
        try (Statement show = connection.createStatement()) {
            return call.run(show, () -> {
                try (ResultSet result = show.executeQuery("SHOW SESSION VARIABLES LIKE '" + FORMAT_VERSION + "'")) {
                    return result.next() ? result.getString(2) : null;
                }
            });
        }
    }

    /** Not every pool drops the connection. No {@link PlanCall}, which runs nothing more once it was cancelled. */
    private static void restoreFormatVersion(Connection connection, String version) {
        try (Statement restore = connection.createStatement()) {
            restore.execute(SET_FORMAT_VERSION + version);
        } catch (SQLException | RuntimeException e) {
            log.warn(
                    "SQL Studio could not restore {} and drops the connection: {}",
                    FORMAT_VERSION,
                    DriverFailure.describe(e));
            drop(connection);
        }
    }

    /** The application's next borrower must not get the setting. */
    private static void drop(Connection connection) {
        try {
            connection.abort(Runnable::run);
        } catch (SQLException | RuntimeException e) {
            log.warn("SQL Studio could not abort the connection: {}", DriverFailure.describe(e));
        }
    }
}

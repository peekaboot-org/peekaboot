package org.peekaboot.backend.sqlstudio.plan;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import org.peekaboot.backend.sqlstudio.CheckedStatement;
import org.peekaboot.backend.sqlstudio.StatementRefusedException;

/** Shows the plan of H2 and MariaDB as they write it. */
public final class RawPlanReader implements PlanReader {

    @Override
    public boolean supports(DatabaseMetaData metaData) throws SQLException {
        return "H2".equals(metaData.getDatabaseProductName()) || isMariaDb(metaData);
    }

    @Override
    public StatementPlan explain(Connection connection, CheckedStatement statement, boolean timings, PlanCall call)
            throws SQLException {
        if (timings) {
            throw new StatementRefusedException("SQL Studio cannot read real timings from this database.");
        }
        return explain(connection, statement, call);
    }

    /** MySQL's driver calls a MariaDB server MySQL, and only the version it reports tells. */
    static boolean isMariaDb(DatabaseMetaData metaData) throws SQLException {
        return "MariaDB".equals(metaData.getDatabaseProductName())
                || metaData.getDatabaseProductVersion().toLowerCase(Locale.ROOT).contains("mariadb");
    }

    /** The answer to a plain EXPLAIN. */
    static StatementPlan explain(Connection connection, CheckedStatement statement, PlanCall call) throws SQLException {
        try (Statement explain = connection.createStatement()) {
            String sql = "EXPLAIN " + statement.sql();
            return StatementPlan.rawOnly(call.run(explain, () -> PlanText.of(explain.executeQuery(sql))), false);
        }
    }
}

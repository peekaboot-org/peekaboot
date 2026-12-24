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

    /** MySQL's driver calls a MariaDB server MySQL, and only the version it reports tells. */
    @Override
    public boolean supports(DatabaseMetaData metaData) throws SQLException {
        String product = metaData.getDatabaseProductName();
        return "H2".equals(product)
                || "MariaDB".equals(product)
                || metaData.getDatabaseProductVersion().toLowerCase(Locale.ROOT).contains("mariadb");
    }

    @Override
    public StatementPlan explain(Connection connection, CheckedStatement statement, boolean timings, PlanCall call)
            throws SQLException {
        if (timings) {
            throw new StatementRefusedException("SQL Studio cannot read real timings from this database.");
        }
        try (Statement explain = connection.createStatement()) {
            String sql = "EXPLAIN " + statement.sql();
            return StatementPlan.rawOnly(call.run(explain, () -> PlanText.of(explain.executeQuery(sql))), false);
        }
    }
}

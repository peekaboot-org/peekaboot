package org.peekaboot.backend.sqlstudio.plan;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

/** The answer to an EXPLAIN as text. */
final class PlanText {

    private PlanText() {}

    /** One column is the plan's lines; several are a table, which gets its column names and tabs between the cells. */
    static String of(ResultSet result) throws SQLException {
        ResultSetMetaData metaData = result.getMetaData();
        int columns = metaData.getColumnCount();
        List<String> lines = new ArrayList<>();
        if (columns > 1) {
            StringJoiner header = new StringJoiner("\t");
            for (int column = 1; column <= columns; column++) {
                header.add(metaData.getColumnLabel(column));
            }
            lines.add(header.toString());
        }
        while (result.next()) {
            StringJoiner line = new StringJoiner("\t");
            for (int column = 1; column <= columns; column++) {
                line.add(String.valueOf(result.getString(column)));
            }
            lines.add(line.toString());
        }
        return String.join("\n", lines);
    }
}

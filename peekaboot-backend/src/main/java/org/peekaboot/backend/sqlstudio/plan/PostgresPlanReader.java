package org.peekaboot.backend.sqlstudio.plan;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.sqlstudio.CheckedStatement;
import org.peekaboot.backend.sqlstudio.StatementTimedOutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads PostgreSQL's JSON plan. */
public final class PostgresPlanReader implements PlanReader {

    private static final Logger log = LoggerFactory.getLogger(PostgresPlanReader.class);

    /** Its own mapper, so the host application's Jackson configuration never reaches PostgreSQL's format. */
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /** A table as the plan names it. */
    record Table(String schema, String name) {}

    @Override
    public boolean supports(DatabaseMetaData metaData) throws SQLException {
        return "PostgreSQL".equals(metaData.getDatabaseProductName());
    }

    @Override
    public StatementPlan explain(Connection connection, CheckedStatement statement, boolean timings, PlanCall call)
            throws SQLException {
        String options = timings ? "VERBOSE, FORMAT JSON, ANALYZE, BUFFERS" : "VERBOSE, FORMAT JSON";
        String raw;
        try (Statement explain = connection.createStatement()) {
            String sql = "EXPLAIN (" + options + ") " + statement.sql();
            raw = call.run(explain, () -> PlanText.of(explain.executeQuery(sql)));
        }
        return read(raw, timings, tables -> sizesOf(tables, connection, call));
    }

    /** {@code sizes} gives the rows of the tables it knows, and is asked only where the plan does not tell them. */
    static StatementPlan read(String raw, boolean timings, Function<Set<Table>, Map<Table, Double>> sizes) {
        JsonNode plan = parse(raw);
        if (plan == null) {
            return StatementPlan.rawOnly(raw, timings);
        }
        Set<Table> tables = timings ? Set.of() : PostgresPlanTree.filteredTables(plan);
        Map<Table, Double> known = tables.isEmpty() ? Map.of() : sizes.apply(tables);
        return StatementPlan.of(PostgresPlanTree.of(plan, timings, known), raw, timings);
    }

    private static @Nullable JsonNode parse(String raw) {
        try {
            JsonNode plan = MAPPER.readTree(raw).path(0).path("Plan");
            return plan.isObject() ? plan : null;
        } catch (JacksonException e) {
            log.debug("PostgreSQL's plan is not the JSON it should be", e);
            return null;
        }
    }

    /**
     * The rows of each table as the planner reckons: as densely packed as when it was last analyzed, on the pages it
     * has now. Without them the plan is still worth showing.
     */
    private static Map<Table, Double> sizesOf(Set<Table> tables, Connection connection, PlanCall call) {
        List<Table> asked = List.copyOf(tables);
        // -1 stands for a table that was never analyzed, before version 14 it was 0
        String sql =
                "select n.nspname, c.relname, c.reltuples::float8 / c.relpages * pg_catalog.pg_relation_size(c.oid)"
                        + " / pg_catalog.current_setting('block_size')::int from pg_catalog.pg_class c"
                        + " join pg_catalog.pg_namespace n on n.oid = c.relnamespace"
                        + " where c.reltuples > 0 and c.relpages > 0 and (n.nspname, c.relname) in ((?, ?)"
                        + ", (?, ?)".repeat(asked.size() - 1) + ")";
        try (PreparedStatement lookup = connection.prepareStatement(sql)) {
            for (int i = 0; i < asked.size(); i++) {
                lookup.setString(2 * i + 1, asked.get(i).schema());
                lookup.setString(2 * i + 2, asked.get(i).name());
            }
            return call.run(lookup, () -> readSizes(lookup));
        } catch (SQLException | StatementTimedOutException e) {
            log.debug("The sizes of the tables in a plan could not be read", e);
            return Map.of();
        }
    }

    private static Map<Table, Double> readSizes(PreparedStatement lookup) throws SQLException {
        Map<Table, Double> sizes = new HashMap<>();
        try (ResultSet result = lookup.executeQuery()) {
            while (result.next()) {
                sizes.put(new Table(result.getString(1), result.getString(2)), Math.rint(result.getDouble(3)));
            }
        }
        return sizes;
    }
}

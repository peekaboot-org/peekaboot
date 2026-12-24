package org.peekaboot.backend.sqlstudio.plan;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.peekaboot.backend.sqlstudio.plan.PostgresPlanReader.Table;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** The answers the dashboard's tests show (peekaboot-test-support) are what the readers make of the plans in them. */
class DashboardPlansTest {

    private static final JsonMapper STRICT = JsonMapper.builder()
            .enable(
                    DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .build();

    private static final String OPEN_SALES_OF_A_REGION = """
            select c.region, count(*) as open_sales, sum(s.amount) as amount
            from sale s
            join customer c on c.id = s.customer_id
            where s.status = 'OPEN'
            group by c.region
            order by amount desc""";

    @ParameterizedTest
    @CsvSource({
        "postgresql-plan",
        "postgresql-parallel-plan",
        "postgresql-parallel-estimate-plan",
    })
    void aPostgresPlanIsUpToDate(String file) {
        StatementPlan shown = shown(file);

        assertThat(PostgresPlanReader.read(
                        shown.raw(), shown.timings(), _ -> Map.of(new Table("public", "big"), 200_000.0)))
                .isEqualTo(shown);
    }

    /** Its hash was empty, so its first input has no loop. */
    @Test
    void theMySqlPlanWithAStepThatDidNotRunIsUpToDate() {
        String raw = RecordedPlans.recorded("mysql97-empty-hash-analyze");
        String sql = "select o.id from orders o join items i on o.amount = i.qty and i.note like '%zzz%'";

        assertThat(shown("mysql-empty-hash-plan")).isEqualTo(MySqlPlanReader.read(raw, sql, true));
    }

    @Test
    void theMySqlPlanIsUpToDate() {
        StatementPlan shown = shown("mysql-plan");

        assertThat(MySqlPlanReader.read(shown.raw(), OPEN_SALES_OF_A_REGION, shown.timings()))
                .isEqualTo(shown);
    }

    private static StatementPlan shown(String file) {
        return STRICT.readValue(RecordedPlans.read("/sql-studio/" + file + ".json"), StatementPlan.class);
    }
}

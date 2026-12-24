package org.peekaboot.backend.sqlstudio.plan;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MySqlQueryTest {

    /** The plan shows the steps of these without the number of the select. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "/* select#1 */ select `d`.`x` from (/* select#2 */ select 1 AS `x`) `d`",
                "/* select#1 */ select 1 from `t` join (/* select#2 */ select 1) `d`",
                "/* select#1 */ select 1 from `t` join lateral (/* select#2 */ select 1) `d`",
                "with `c` as (/* select#2 */ select 1) /* select#1 */ select 1 from `c`",
                "/* select#1 */ select 1 union /* select#2 */ select 2",
                "/* select#1 */ select 1 union all /* select#2 */ select 2",
                "/* select#1 */ select 1 except /* select#2 */ select 2",
                "/* select#1 */ select 1 intersect /* select#2 */ select 2"
            })
    void aSelectThatGivesRowsIsNoValue(String query) {
        assertThat(new MySqlQuery(query).values()).isEmpty();
    }

    @Test
    void aSubqueryInAConditionIsAValueAndNoColumn() {
        MySqlQuery query =
                new MySqlQuery("/* select#1 */ select 1 from `t` where (`t`.`x` = (/* select#2 */ select 1))");

        assertThat(query.values()).containsExactly("(select #2)");
        assertThat(query.isAColumn("(select #2)")).isFalse();
    }

    @Test
    void aSubqueryInTheSelectListIsAColumn() {
        MySqlQuery query = new MySqlQuery(
                "/* select#1 */ select (/* select#2 */ select 1) AS `a`,(/* select#3 */ select 1) AS `b` from `t`");

        assertThat(query.isAColumn("(select #2)")).isTrue();
        assertThat(query.isAColumn("(select #3)")).isTrue();
    }

    /** MySQL merged the one, or ran the other while it planned. */
    @ParameterizedTest
    @ValueSource(
            strings = {"select x from (select 1 x) d", "SELECT 1 UNION SELECT 2", "select 1 # select", "select 'it\\'s'"
            })
    void aStatementWithMoreSelectsIsNotShownWhole(String sql) {
        assertThat(new MySqlQuery("/* select#1 */ select 1").hasAllSelectsOf(sql))
                .isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"select 1", "select 'select' as `select`, selected /* select */ from t -- select"})
    void aSelectIsCountedOnlyWhereItIsOne(String sql) {
        assertThat(new MySqlQuery("/* select#1 */ select 1").hasAllSelectsOf(sql))
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"`modified_at`", "`t`.`notifications`", "`t`.`testcase`", "nullif(`t`.`x`,1)"})
    void aNameThatContainsAnIfSkipsNothing(String name) {
        assertThat(MySqlQuery.mayBeSkippedIn("(" + name + " > 5)")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"if((1 > 2),1,2)", "ifnull(1,2)", "coalesce(1,2)", "(case when 1 then 2 end)"})
    void whatAFunctionDoesNotNeedIsSkipped(String expression) {
        assertThat(MySqlQuery.mayBeSkippedIn(expression)).isTrue();
    }

    /** {@code if} and the like may leave its second value out. */
    @Test
    void aSubqueryThatMayBeSkippedIsNoColumnOfItsOwn() {
        MySqlQuery query =
                new MySqlQuery("/* select#1 */ select if((`t`.`x` > 5),1,(/* select#2 */ select 1)) from `t`");

        assertThat(query.isAColumn("(select #2)")).isFalse();
    }
}

package org.peekaboot.backend.sqlstudio.plan;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class MySqlConditionTest {

    private static final Set<String> TABLES = Set.of("a", "b", "order lines", "it`s");

    @ParameterizedTest
    @ValueSource(
            strings = {
                "(a.x = 5)",
                "(7.000 = a.x)",
                "(a.x = <cache>(last_day('2024-01-10')))",
                "(a.x = DATE'2024-01-10')",
                "(a.x <=> 5)",
                "((a.x > 1) and (a.y = 5))",
                "((a.x = b.x) and (a.y = 5))",
                "((a.x + 1) = 5)",
                "(a.x = 'b.x')",
                "(a.x = 'it''s b.x')"
            })
    void anEqualityWithAConstantIsFound(String condition) {
        assertThat(MySqlCondition.of(condition, TABLES).holdsToAConstant()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "(a.x = b.x)",
                "(a.x = (b.x + 1))",
                "(cast(a.x as date) = b.x)",
                "(a.x >= 5)",
                "(a.x <= 5)",
                "(a.x <> 5)",
                "(a.x != 5)",
                "(a.x between 1 and 5)",
                "(a.x = `order lines`.x)",
                "(a.x = `it``s`.x)",
                "(a.x like '% = 5')"
            })
    void anythingElseHoldsNothingToAConstant(String condition) {
        assertThat(MySqlCondition.of(condition, TABLES).holdsToAConstant()).isFalse();
    }

    /** MySQL 8.4 writes no spaces. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
                    x = 5 | true
                    x=5 | true
                    x = a.y | false
                    x=a.y | false
                    x = a.y, z = 5 | true
                    (x < 5) | false
                    """)
    void aConditionOnAnIndexLeavesItsTableOut(String condition, boolean constant) {
        assertThat(MySqlCondition.onAnIndex(condition, TABLES).holdsToAConstant())
                .isEqualTo(constant);
    }

    @Test
    void theTablesOfItsColumnsAreNamed() {
        String condition = "((a.x > `order lines`.`b`) and (ba.x < 'b.x') and (c.y = 1))";

        assertThat(MySqlCondition.of(condition, TABLES).named()).containsExactlyInAnyOrder("a", "order lines");
    }
}

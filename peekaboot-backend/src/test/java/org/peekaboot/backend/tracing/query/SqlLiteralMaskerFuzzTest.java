package org.peekaboot.backend.tracing.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.Map;
import java.util.SplittableRandom;
import net.osslabz.jdbc.DatabaseProduct;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.peekaboot.backend.tracing.event.CapturedText;

/** A fixed seed and count make a failure reproducible and keep the run to seconds. */
class SqlLiteralMaskerFuzzTest {

    private static final long SEED = 20261215L;

    private static final int STATEMENTS_PER_PRODUCT = 5_000;

    /** Half the share measured at this seed and count, so only a masker that gives up much earlier fails. */
    private static final Map<DatabaseProduct, Double> MIN_SHARE_MASKED_BY_READING = Map.of(
            DatabaseProduct.MYSQL, 0.06,
            DatabaseProduct.MARIADB, 0.06,
            DatabaseProduct.POSTGRESQL, 0.14,
            DatabaseProduct.ORACLE, 0.07,
            DatabaseProduct.SQLSERVER, 0.25,
            DatabaseProduct.H2, 0.03,
            DatabaseProduct.HSQLDB, 0.36,
            DatabaseProduct.DERBY, 0.36,
            DatabaseProduct.SQLITE, 0.03,
            DatabaseProduct.UNKNOWN, 0.04);

    @ParameterizedTest
    @EnumSource(DatabaseProduct.class)
    @DisplayName("no planted secret survives masking and no statement makes the masker throw")
    void masksEverySecretWithoutThrowing(DatabaseProduct product) {
        MaskerFuzzStatements fuzz = new MaskerFuzzStatements(
                new SplittableRandom(SEED ^ (product.name().hashCode() * 0x9E3779B97F4A7C15L)));
        long planted = 0;
        long secretsMaskedByReading = 0;
        for (int i = 0; i < STATEMENTS_PER_PRODUCT; i++) {
            String wild = fuzz.wild();
            assertThatCode(() -> {
                        String text = SqlLiteralMasker.mask(wild, product).text();
                        SqlLiteralMasker.firstKeyword(wild, product);
                        assertThat(text).hasSizeLessThanOrEqualTo(CapturedText.MAX_LENGTH);
                    })
                    .as(() -> MaskerFuzzStatements.escape(wild))
                    .doesNotThrowAnyException();

            String balanced = fuzz.balanced(product);
            SqlLiteralMasker.MaskedSql masked = SqlLiteralMasker.mask(balanced, product);
            assertThat(masked.text())
                    .as(() -> product + ": " + MaskerFuzzStatements.escape(balanced))
                    .doesNotContain(MaskerFuzzStatements.STRING_MARKER, MaskerFuzzStatements.NUMBER_MARKER);
            planted += fuzz.secrets();
            if (!masked.maskedToTheEnd()) {
                secretsMaskedByReading += fuzz.secrets();
            }
        }
        assertThat((double) secretsMaskedByReading / planted)
                .as("share of planted secrets masked by reading, not by failing closed")
                .isGreaterThanOrEqualTo(MIN_SHARE_MASKED_BY_READING.get(product));
    }

    /** The URL does not tell the setting, so the masker must hold for both. */
    @Test
    @DisplayName("no planted secret survives where PostgreSQL reads a backslash as an escape")
    void masksEverySecretWithStandardConformingStringsOff() {
        MaskerFuzzStatements fuzz = new MaskerFuzzStatements(new SplittableRandom(SEED));
        for (int i = 0; i < 10 * STATEMENTS_PER_PRODUCT; i++) {
            String sql = fuzz.balancedForEscapingPostgresql();
            assertThat(SqlLiteralMasker.mask(sql, DatabaseProduct.POSTGRESQL).text())
                    .as(() -> MaskerFuzzStatements.escape(sql))
                    .doesNotContain(MaskerFuzzStatements.STRING_MARKER, MaskerFuzzStatements.NUMBER_MARKER);
        }
    }
}

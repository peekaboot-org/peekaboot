package org.peekaboot.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.sql.Types;
import javax.sql.rowset.CachedRowSet;
import javax.sql.rowset.RowSetMetaDataImpl;
import javax.sql.rowset.RowSetProvider;
import org.junit.jupiter.api.Test;

class ResultSetsTest {

    @Test
    void movesToTheFirstRowWhenThereIsOne() throws SQLException {
        CachedRowSet rows = rowsOf(1);

        assertThatCode(() -> ResultSets.assertHasRow(rows)).doesNotThrowAnyException();

        assertThat(rows.getInt(1)).isEqualTo(1);
    }

    @Test
    void failsWhenThereIsNoRow() throws SQLException {
        CachedRowSet rows = rowsOf();

        assertThatThrownBy(() -> ResultSets.assertHasRow(rows)).isInstanceOf(AssertionError.class);
    }

    /** A real in-memory result set, so no driver or database sits between the helper and the test. */
    private static CachedRowSet rowsOf(int... values) throws SQLException {
        RowSetMetaDataImpl metaData = new RowSetMetaDataImpl();
        metaData.setColumnCount(1);
        metaData.setColumnType(1, Types.INTEGER);
        CachedRowSet rows = RowSetProvider.newFactory().createCachedRowSet();
        rows.setMetaData(metaData);
        for (int value : values) {
            rows.moveToInsertRow();
            rows.updateInt(1, value);
            rows.insertRow();
            rows.moveToCurrentRow();
        }
        rows.beforeFirst();
        return rows;
    }
}

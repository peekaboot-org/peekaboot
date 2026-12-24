package org.peekaboot.backend.sqlstudio;

import java.nio.charset.StandardCharsets;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.sqlstudio.RunResult.Cell;
import org.peekaboot.backend.sqlstudio.RunResult.Column;
import org.peekaboot.backend.tracing.event.CapturedText;

/** Reads one result as text, up to a number of rows, a length per cell and a size in total. */
final class ResultReader {

    static final int MAX_ROWS = 1_000;

    private static final int MAX_CELL_LENGTH = 10_000;

    private static final long MAX_TEXT_BYTES = 5L * 1024 * 1024;

    /** Bytes are read only for their number, so far more of them pass than of text. */
    private static final long MAX_BYTES_READ = 50L * 1024 * 1024;

    private final ResultSet result;
    private long textBytes;
    private long bytesRead;

    private ResultReader(ResultSet result) {
        this.result = result;
    }

    record Rows(List<Column> columns, List<List<@Nullable Cell>> rows, boolean moreRows, boolean cutBySize) {}

    /** Reads whole rows, so the last one may pass a size limit. */
    static Rows read(ResultSet result) throws SQLException {
        return new ResultReader(result).read();
    }

    private Rows read() throws SQLException {
        ResultSetMetaData metaData = result.getMetaData();
        List<Column> columns = new ArrayList<>();
        for (int column = 1; column <= metaData.getColumnCount(); column++) {
            columns.add(new Column(metaData.getColumnLabel(column), metaData.getColumnTypeName(column)));
        }
        List<List<@Nullable Cell>> rows = new ArrayList<>();
        boolean more = result.next();
        while (more && rows.size() < MAX_ROWS && textBytes < MAX_TEXT_BYTES && bytesRead < MAX_BYTES_READ) {
            List<@Nullable Cell> row = row(metaData);
            rows.add(row);
            textBytes += textBytesOf(row);
            more = result.next();
        }
        return new Rows(columns, rows, more, more && rows.size() < MAX_ROWS);
    }

    private List<@Nullable Cell> row(ResultSetMetaData metaData) throws SQLException {
        List<@Nullable Cell> row = new ArrayList<>();
        for (int column = 1; column <= metaData.getColumnCount(); column++) {
            row.add(
                    switch (metaData.getColumnType(column)) {
                        case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY -> binaryCell(lengthOfBytes(column));
                        case Types.BLOB -> binaryCell(lengthOfBlob(column));
                        case Types.CLOB, Types.NCLOB -> textCell(startOfClob(column));
                        default -> textCell(result.getString(column));
                    });
        }
        return row;
    }

    private static @Nullable Cell textCell(@Nullable String text) {
        return text == null
                ? null
                : new Cell(CapturedText.head(text, MAX_CELL_LENGTH), text.length() > MAX_CELL_LENGTH, null);
    }

    private static @Nullable Cell binaryCell(@Nullable Long length) {
        return length == null ? null : new Cell(null, false, length);
    }

    /** One character past the limit, which is how a cut shows. */
    private @Nullable String startOfClob(int column) throws SQLException {
        Clob clob = result.getClob(column);
        return clob == null ? null : clob.getSubString(1, MAX_CELL_LENGTH + 1);
    }

    private @Nullable Long lengthOfBlob(int column) throws SQLException {
        try {
            Blob blob = result.getBlob(column);
            return blob == null ? null : blob.length();
        } catch (SQLFeatureNotSupportedException e) {
            // SQLite's driver names the type BLOB and has no Blob
            return lengthOfBytes(column);
        }
    }

    private @Nullable Long lengthOfBytes(int column) throws SQLException {
        byte[] bytes = result.getBytes(column);
        if (bytes == null) {
            return null;
        }
        bytesRead += bytes.length;
        return (long) bytes.length;
    }

    private static long textBytesOf(List<@Nullable Cell> row) {
        return row.stream()
                .filter(Objects::nonNull)
                .map(Cell::text)
                .filter(Objects::nonNull)
                .mapToLong(text -> text.getBytes(StandardCharsets.UTF_8).length)
                .sum();
    }
}

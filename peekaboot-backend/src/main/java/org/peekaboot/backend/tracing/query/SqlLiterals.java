package org.peekaboot.backend.tracing.query;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAccessor;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.HexFormat;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.text.CountFormat;
import org.peekaboot.backend.tracing.event.CapturedText;

/**
 * A JDBC bind value as the SQL literal a reader would type for it, in no database's own dialect.
 * The trace view shows it, and the browser puts it in place of its {@code ?} when a query opens in
 * SQL Studio, where the reader may run it. {@code statement-from-trace.js} decides which ones, by
 * their form, so a literal that is not the whole value must end with a comment.
 */
final class SqlLiterals {

    static final String NULL = "NULL";

    /** Behind a value whose text is its class's own, such as an array's or a stream's. */
    private static final String NOT_A_LITERAL = " /* not a literal */";

    /**
     * A literal past this many source characters (or bytes, for {@code byte[]}) is cut and
     * marked with the count dropped; a stray giant BLOB or CLOB bind value should not bloat a
     * trace or its OTLP export.
     */
    static final int MAX_LITERAL_LENGTH = 1000;

    private static final HexFormat HEX = HexFormat.of().withUpperCase();

    private static final DateTimeFormatter OFFSET = DateTimeFormatter.ofPattern("xxxxx", Locale.ROOT);

    private SqlLiterals() {}

    /** {@code calendar} is the one a date, time or timestamp was bound with, null for the JVM's own zone. */
    static String render(@Nullable Object value, @Nullable Calendar calendar) {
        return literal(value, calendar) + offsetNote(value, calendar);
    }

    private static String literal(@Nullable Object value, @Nullable Calendar calendar) {
        return switch (value) {
            case null -> NULL;
            case BigDecimal decimal -> decimal.toPlainString();
            case Number number -> number.toString();
            case Boolean bool -> bool.toString();
            case byte[] bytes -> hex(bytes);
            case CharSequence _, Character _, UUID _, Enum<?> _ -> quoted(value.toString());
            case Timestamp _, Date _, Time _, TemporalAccessor _ -> quoted(text(value, calendar));
            default -> quoted(value.toString()) + NOT_A_LITERAL;
        };
    }

    /** The SQL block comment a cap leaves behind, counting the units it dropped. */
    static String omitted(int count, String unit) {
        return "/* " + CountFormat.of(count, unit) + " omitted */";
    }

    /** Dates and times as ISO-8601; the JDBC types' own toString is the JDBC escape format. */
    private static String text(Object value, @Nullable Calendar calendar) {
        return switch (value) {
            case Timestamp timestamp ->
                wallClock(timestamp, calendar).withNano(timestamp.getNanos()).toString();
            case Date date -> wallClock(date, calendar).toLocalDate().toString();
            case Time time -> wallClock(time, calendar).toLocalTime().toString();
            default -> value.toString();
        };
    }

    /** What a driver writes: the clock of the bound zone, by field, since java.time dates the years before 1582 differently. */
    @SuppressWarnings("JavaUtilDate") // the driver hands these types in; converting them to java.time is the point
    private static LocalDateTime wallClock(java.util.Date value, @Nullable Calendar calendar) {
        Calendar clock = new GregorianCalendar(calendar == null ? TimeZone.getDefault() : calendar.getTimeZone());
        clock.setTime(value);
        return LocalDateTime.of(
                clock.get(Calendar.YEAR),
                clock.get(Calendar.MONTH) + 1,
                clock.get(Calendar.DAY_OF_MONTH),
                clock.get(Calendar.HOUR_OF_DAY),
                clock.get(Calendar.MINUTE),
                clock.get(Calendar.SECOND),
                (int) TimeUnit.MILLISECONDS.toNanos(clock.get(Calendar.MILLISECOND)));
    }

    /**
     * The offset of the bound zone where it is not the JVM's, as a comment: PostgreSQL's driver sends the instant, and
     * a {@code timestamptz} column would read the bare literal in the session's zone. An offset rather than the zone's
     * id, which is any text the application likes.
     */
    @SuppressWarnings("JavaUtilDate") // the driver hands these types in
    private static String offsetNote(@Nullable Object value, @Nullable Calendar calendar) {
        if (calendar == null || !(value instanceof java.util.Date date)) {
            return "";
        }
        int offset = calendar.getTimeZone().getOffset(date.getTime());
        if (offset == TimeZone.getDefault().getOffset(date.getTime())) {
            return "";
        }
        ZoneOffset zone = ZoneOffset.ofTotalSeconds((int) TimeUnit.MILLISECONDS.toSeconds(offset));
        return " /* UTC" + OFFSET.format(zone) + " */";
    }

    /**
     * Capped before quoting: the source text, not the escaped-and-quoted output, is what a huge
     * value inflates. The marker is a trailing SQL block comment, not text spliced after the
     * closing quote, so a truncated literal substituted into query text still parses.
     */
    private static String quoted(String text) {
        if (text.length() <= MAX_LITERAL_LENGTH) {
            return "'" + text.replace("'", "''") + "'";
        }
        String kept = CapturedText.head(text, MAX_LITERAL_LENGTH);
        return "'" + kept.replace("'", "''") + "' " + omitted(text.length() - kept.length(), "character");
    }

    /**
     * Capped before hex-encoding: hex-encoding doubles length, so capping the output string
     * would let twice as many source bytes through. Hex cannot carry the marker inside the
     * quotes the way text can, so it too gets a trailing block comment.
     */
    private static String hex(byte[] bytes) {
        if (bytes.length <= MAX_LITERAL_LENGTH) {
            return "X'" + HEX.formatHex(bytes) + "'";
        }
        String kept = HEX.formatHex(bytes, 0, MAX_LITERAL_LENGTH);
        return "X'" + kept + "' " + omitted(bytes.length - MAX_LITERAL_LENGTH, "byte");
    }
}

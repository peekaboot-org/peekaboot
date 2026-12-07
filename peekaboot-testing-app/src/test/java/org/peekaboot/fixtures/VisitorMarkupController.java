package org.peekaboot.fixtures;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Carries a visitor's {@code note} into the places a trace keeps a string from: the path, the
 * query, a header, SQL text and its binds, a log line, an exception and a span. The page it
 * answers with is plain, so the dev toolbar has somewhere to render. A form value needs no
 * fixture of its own: the person edit form is one a visitor can submit.
 */
@RestController
public class VisitorMarkupController {

    public static final String PAGE_PATH = "/fixtures/visitor-markup";

    public static final String PATH_PREFIX = PAGE_PATH + "/path/";

    public static final String SQL_PATH = PAGE_PATH + "/sql";

    public static final String LOG_PATH = PAGE_PATH + "/log";

    public static final String EXCEPTION_PATH = PAGE_PATH + "/exception";

    public static final String SPAN_PATH = PAGE_PATH + "/span";

    public static final String FAILED_SPAN_PATH = PAGE_PATH + "/failed-span";

    public static final String NOTE = "note";

    public static final String NOTE_HEADER = "X-Visitor-Note";

    private static final String PAGE =
            "<!DOCTYPE html><html><head><title>Visitor markup</title></head><body>ok</body></html>";

    private static final Logger log = LoggerFactory.getLogger(VisitorMarkupController.class);

    private final JdbcClient jdbcClient;

    private final Tracer tracer;

    public VisitorMarkupController(DataSource dataSource, Tracer tracer) {
        this.jdbcClient = JdbcClient.create(dataSource);
        this.tracer = tracer;
    }

    @GetMapping(value = PATH_PREFIX + "{segment}", produces = MediaType.TEXT_HTML_VALUE)
    public String path(@PathVariable("segment") String segment) {
        return PAGE;
    }

    /** The query and the header arrive with the request itself; nothing here has to read them. */
    @GetMapping(value = PAGE_PATH, produces = MediaType.TEXT_HTML_VALUE)
    public String page() {
        return PAGE;
    }

    /** The note reaches the SQL text as a quoted literal, the way an ORM that inlines literals writes it, and as a bind. */
    @GetMapping(value = SQL_PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String sql(@RequestParam(NOTE) String note) {
        String literal = "'" + note.replace("'", "''") + "'";
        return String.valueOf(jdbcClient
                .sql("select count(*) from person where last_name = ? or first_name = " + literal)
                .param(note)
                .query(Integer.class)
                .single());
    }

    /** INFO stays off the console, so the line reaches only Peekaboot's appender. */
    @GetMapping(value = LOG_PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String log(@RequestParam(NOTE) String note) {
        log.info("visitor note {}", note, new IllegalArgumentException(note));
        return "logged";
    }

    /** Spring maps the exception to a 500 without logging it, so the error page renders and the console stays quiet. */
    @GetMapping(value = EXCEPTION_PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String exception(@RequestParam(NOTE) String note) {
        throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, note);
    }

    @GetMapping(value = SPAN_PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String span(@RequestParam(NOTE) String note) {
        Span span = tracer.nextSpan()
                .name("visitor " + note)
                .tag("visitor.note", note)
                .start();
        span.end();
        return "spanned";
    }

    /** The exception fails a span of its own and goes no further, so nothing logs it. */
    @GetMapping(value = FAILED_SPAN_PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String failedSpan(@RequestParam(NOTE) String note) {
        Span span = tracer.nextSpan().name("visitor failure").start();
        span.error(new IllegalStateException(note));
        span.end();
        return "failed";
    }
}

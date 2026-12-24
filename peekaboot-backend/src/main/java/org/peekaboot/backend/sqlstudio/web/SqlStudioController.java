package org.peekaboot.backend.sqlstudio.web;

import net.osslabz.jdbc.DatabaseProduct;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.mapper.trace.SqlFormatter;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * SQL Studio's own endpoints, for the dashboard alone: {@link OwnPageOnly} is asked ahead of each, and Peekaboot's
 * published API does not name them.
 */
@RestController
@RequestMapping(SqlStudioController.PATH)
public class SqlStudioController extends OwnPageController {

    public static final String PATH = PeekabootPaths.BASE_PATH + "/api/sql-studio";

    public SqlStudioController(OwnPageOnly ownPageOnly, Studio studio) {
        super(ownPageOnly, studio);
    }

    @GetMapping("/data-sources")
    public DataSourcesResponse dataSources(@ModelAttribute(STUDIO) Studio studio) {
        return new DataSourcesResponse(
                studio.dataSources().describe(), !studio.formatter().equals(SqlFormatter.NONE));
    }

    @GetMapping("/csrf")
    public CsrfResponse csrf(@ModelAttribute(STUDIO) Studio studio) {
        return studio.csrfTokens().read();
    }

    @PostMapping("/run")
    public ResponseEntity<Unlogged<?>> run(@ModelAttribute(STUDIO) Studio studio, @RequestBody RunRequest request) {
        return SqlStudioAnswer.of(() -> studio.statements().run(request));
    }

    @PostMapping("/count")
    public ResponseEntity<Unlogged<?>> count(@ModelAttribute(STUDIO) Studio studio, @RequestBody CountRequest request) {
        return SqlStudioAnswer.of(() -> studio.statements().count(request));
    }

    @PostMapping("/explain")
    public ResponseEntity<Unlogged<?>> explain(
            @ModelAttribute(STUDIO) Studio studio, @RequestBody ExplainRequest request) {
        return SqlStudioAnswer.of(() -> studio.statements().explain(request));
    }

    @PostMapping("/format")
    public FormatResponse format(@ModelAttribute(STUDIO) Studio studio, @RequestBody FormatRequest request) {
        String sql = StudioStatements.required("sql", request.sql());
        DatabaseProduct product = studio.dataSources().productOf(request.dataSource());
        try {
            String formatted = studio.formatter().format(sql);
            // Hibernate's formatter breaks lines inside comments and the texts it does not know
            boolean kept = formatted != null && LayoutCheck.keeps(sql, formatted, product);
            return FormatResponse.of(kept ? formatted : null);
        } catch (RuntimeException e) {
            // Hibernate's formatter chokes on some SQL
            return FormatResponse.of(null);
        }
    }

    @PostMapping("/cancel")
    public CancelResponse cancel(@ModelAttribute(STUDIO) Studio studio, @RequestBody CancelRequest request) {
        return studio.statements().cancel(request);
    }
}

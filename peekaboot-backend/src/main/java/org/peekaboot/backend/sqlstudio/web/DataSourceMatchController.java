package org.peekaboot.backend.sqlstudio.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * SQL Studio's match of a traced query to this run's data sources, held to the same rules as
 * {@link SqlStudioController}.
 */
@RestController
@RequestMapping(SqlStudioController.PATH)
public class DataSourceMatchController extends OwnPageController {

    public DataSourceMatchController(OwnPageOnly ownPageOnly, Studio studio) {
        super(ownPageOnly, studio);
    }

    /** The data source of this run that the traced query fits. */
    @GetMapping("/data-sources/match")
    public MatchedDataSource match(
            @ModelAttribute(STUDIO) Studio studio,
            @RequestParam(name = "trace") String traceId,
            @RequestParam(name = "span") String spanId) {
        return studio.tracedDataSources().match(traceId, spanId);
    }
}

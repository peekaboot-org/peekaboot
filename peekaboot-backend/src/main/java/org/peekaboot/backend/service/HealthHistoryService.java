package org.peekaboot.backend.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.domain.health.HealthCall;
import org.peekaboot.backend.domain.health.HealthCallSummary;
import org.peekaboot.backend.domain.health.HealthHistoryParameters;
import org.peekaboot.backend.domain.health.HealthHistoryResponse;
import org.peekaboot.backend.domain.health.HealthReport;
import org.peekaboot.backend.health.HealthCallHistory;

/** Pages the health history newest first and finds one call in it by its id. */
public class HealthHistoryService {

    /** An id as the history writes it, short enough to parse as a long. */
    private static final Pattern ID = Pattern.compile("[1-9]\\d{0,17}");

    private static final String PATH_SEPARATOR = "/";

    private final HealthCallHistory history;

    public HealthHistoryService(HealthCallHistory history) {
        this.history = history;
    }

    /**
     * One page of the calls that started inside the window, newest first. {@code next} names the
     * page's last call while an older one matched.
     */
    public HealthHistoryResponse list(HealthHistoryParameters parameters) {
        HealthHistoryQuery query = HealthHistoryQuery.of(parameters);
        @Nullable Long before = query.beforeIn(history.numbering());
        List<HealthCallSummary> page = new ArrayList<>();
        for (HealthCall call : history.newestFirst()) {
            if (!query.admits(call, before)) {
                continue;
            }
            if (page.size() == query.limit()) {
                return new HealthHistoryResponse(
                        page,
                        Cursors.ofHealthCall(history.numbering(), page.getLast().id()));
            }
            page.add(summary(call));
        }
        return new HealthHistoryResponse(page, null);
    }

    /** Empty where {@code id} is not a call's id as written or names no call the history keeps. */
    public Optional<HealthCall> call(String id) {
        return ID.matcher(id).matches() ? history.call(Long.parseLong(id)) : Optional.empty();
    }

    private static HealthCallSummary summary(HealthCall call) {
        List<HealthCallSummary.Check> checks = new ArrayList<>();
        addLeaves("", call.components(), checks);
        return new HealthCallSummary(
                call.id(), call.start(), call.durationMs(), call.status(), call.httpStatus(), call.timedOut(), checks);
    }

    private static void addLeaves(
            String prefix, Map<String, HealthReport.Component> components, List<HealthCallSummary.Check> checks) {
        components.forEach((name, component) -> {
            String path = prefix + name;
            if (component.components().isEmpty()) {
                checks.add(new HealthCallSummary.Check(
                        path, component.status(), component.durationMs(), component.timedOut()));
            } else {
                addLeaves(path + PATH_SEPARATOR, component.components(), checks);
            }
        });
    }
}

package org.peekaboot.backend.sqlstudio.web;

import java.sql.SQLException;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.problem.ApiProblem;
import org.peekaboot.backend.problem.ApiProblemException;
import org.peekaboot.backend.problem.RequestParameters;
import org.peekaboot.backend.sqlstudio.RunResult;
import org.peekaboot.backend.sqlstudio.RunningStatements;
import org.peekaboot.backend.sqlstudio.StatementRunner;
import org.peekaboot.backend.sqlstudio.plan.StatementExplainer;
import org.peekaboot.backend.sqlstudio.plan.StatementPlan;

/** Checks what a request names, then runs, counts, explains or cancels the statement. An id runs once. */
public final class StudioStatements {

    /** Three times what the dashboard sends. */
    private static final int MAX_ID_LENGTH = 100;

    private final StudioDataSources dataSources;
    private final StatementRunner runner;
    private final StatementExplainer explainer;
    private final RunningStatements running;
    private final AcceptedIds accepted = new AcceptedIds();

    /** {@code running} is the one the runner and the explainer share. */
    public StudioStatements(
            StudioDataSources dataSources,
            StatementRunner runner,
            StatementExplainer explainer,
            RunningStatements running) {
        this.dataSources = dataSources;
        this.runner = runner;
        this.explainer = explainer;
        this.running = running;
    }

    RunResult run(RunRequest request) throws SQLException {
        Target target = target(request.id(), request.dataSource(), request.sql());
        return accepted.once(
                target.id(),
                request.commit(),
                () -> runner.run(target.id(), target.name(), target.dataSource(), target.sql(), request.commit()));
    }

    CountResponse count(CountRequest request) throws SQLException {
        Target target = target(request.id(), request.dataSource(), request.sql());
        return new CountResponse(accepted.once(
                target.id(), false, () -> runner.count(target.id(), target.name(), target.dataSource(), target.sql())));
    }

    StatementPlan explain(ExplainRequest request) throws SQLException {
        Target target = target(request.id(), request.dataSource(), request.sql());
        return accepted.once(
                target.id(),
                false,
                () -> explainer.explain(
                        target.id(), target.name(), target.dataSource(), target.sql(), request.timings()));
    }

    CancelResponse cancel(CancelRequest request) {
        return new CancelResponse(running.cancel(required("id", request.id())));
    }

    /** For the end of the application: cancels what runs and accepts nothing more. */
    public void shutDown() {
        running.shutDown();
    }

    static String required(String field, @Nullable Unlogged<String> value) {
        return required(field, value == null ? null : value.value());
    }

    private static String required(String field, @Nullable String value) {
        String present = RequestParameters.text(value);
        if (present == null) {
            throw ApiProblemException.badParameter(field, field + " is required.");
        }
        return present;
    }

    private Target target(@Nullable String id, @Nullable String dataSource, @Nullable Unlogged<String> sql) {
        String presentId = required("id", id);
        if (presentId.length() > MAX_ID_LENGTH) {
            throw ApiProblemException.badParameter(
                    "id", "id must not be longer than " + MAX_ID_LENGTH + " characters.");
        }
        String name = required("dataSource", dataSource);
        String presentSql = required("sql", sql);
        DataSource named = dataSources
                .named(name)
                .orElseThrow(() -> new ApiProblemException(ApiProblem.notFound("Unknown data source '" + name + "'.")));
        return new Target(presentId, name, named, presentSql);
    }

    /** What a statement runs on. */
    private record Target(String id, String name, DataSource dataSource, String sql) {}
}

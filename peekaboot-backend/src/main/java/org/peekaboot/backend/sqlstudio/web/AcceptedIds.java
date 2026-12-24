package org.peekaboot.backend.sqlstudio.web;

import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.SequencedSet;
import org.peekaboot.backend.sqlstudio.SqlCall;
import org.peekaboot.backend.sqlstudio.StatementRefusedException;
import org.peekaboot.backend.sqlstudio.StudioBusyException;

/** Runs a statement once for its id, because a browser can send a POST again by itself. */
final class AcceptedIds {

    /** Far more than a browser sends before it repeats one. */
    static final int LIMIT = 1_000;

    private final SequencedSet<String> ids = new LinkedHashSet<>();

    /**
     * Throws a {@link StatementRepeatedException} for an id that was accepted before. A call refused before it ran
     * anything leaves its id free. {@code commit} is whether the call commits its changes.
     */
    <T> T once(String id, boolean commit, SqlCall<T> call) throws SQLException {
        if (!accept(id)) {
            throw new StatementRepeatedException(commit);
        }
        try {
            return call.call();
        } catch (StudioBusyException | StatementRefusedException e) {
            giveBack(id);
            throw e;
        }
    }

    private synchronized boolean accept(String id) {
        boolean accepted = ids.add(id);
        if (ids.size() > LIMIT) {
            ids.removeFirst();
        }
        return accepted;
    }

    private synchronized void giveBack(String id) {
        ids.remove(id);
    }
}

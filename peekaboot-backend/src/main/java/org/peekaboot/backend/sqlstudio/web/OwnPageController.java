package org.peekaboot.backend.sqlstudio.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.peekaboot.backend.problem.Problem;
import org.peekaboot.backend.security.Refusals;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * Asks {@link OwnPageOnly} ahead of every handler method and before a body is read. A handler method takes the
 * {@link Studio} as the model attribute {@link #STUDIO}, which only an admitted request has.
 *
 * <p>No interceptor asks, since Spring silently leaves out one that it cannot create in time. Spring also skips the
 * check here where an advice of the application put an attribute of that name into the model. The handler method then
 * gets that attribute for its studio and fails.
 */
abstract class OwnPageController {

    static final String STUDIO = "peekabootSqlStudio";

    private final OwnPageOnly ownPageOnly;
    private final Studio studio;

    OwnPageController(OwnPageOnly ownPageOnly, Studio studio) {
        this.ownPageOnly = ownPageOnly;
        this.studio = studio;
    }

    @ModelAttribute(name = STUDIO, binding = false)
    public Studio admit(HttpServletRequest request) {
        Problem refusal = ownPageOnly.refusalOf(request);
        if (refusal != null) {
            throw new TurnedAwayException(refusal);
        }
        return studio;
    }

    /** Here and not in an advice, because an advice of the application could answer instead. */
    @ExceptionHandler
    public void turnAway(TurnedAwayException e, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        Refusals.answer(request, response, e.problem());
    }
}

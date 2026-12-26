/**
 * SQL Studio's own endpoints. Peekaboot answers them only to the dashboard's page, which the
 * header says, and an application with Spring Security also wants its CSRF token on every POST.
 */
const PATH = '/api/sql-studio';
const FROM_THE_PAGE = {'X-Peekaboot-Sql-Studio': '1'};

export function createStudioApi(client, {cookies = () => document.cookie} = {}) {
    // Asking can create an HTTP session, so the first POST asks and the later ones reuse the answer.
    let csrf = null;
    // Spring Security's csrf.spa() refuses the token and takes the cookie's raw value.
    let takesCookie = false;

    /** `options` are the client's own, `params` and `dedupeKey`. */
    function get(route, options = {}) {
        return client.get(PATH + route, {...options, headers: FROM_THE_PAGE});
    }

    function csrfToken() {
        csrf ??= get('/csrf').catch(error => {
            csrf = null;
            throw Object.assign(error, {neverSent: true});
        });
        return csrf;
    }

    async function post(route, body) {
        const {headerName, token} = await csrfToken();
        const send = value => client.post(PATH + route, body,
            {headers: headerName && value ? {...FROM_THE_PAGE, [headerName]: value} : FROM_THE_PAGE});

        try {
            return await send(takesCookie ? xsrfCookie(cookies()) : token);
        } catch (error) {
            if (!headerName || !refusedAhead(error)) throw error;
            return retryWithCookie(send, error);
        }
    }

    async function retryWithCookie(send, refusal) {
        const cookie = xsrfCookie(cookies());
        if (cookie) {
            try {
                const answer = await send(cookie);
                takesCookie = true;
                return answer;
            } catch (error) {
                if (!refusedAhead(error)) {
                    takesCookie = true;
                    throw error;
                }
            }
        }
        // the token may have gone with its session, so the next POST asks for a new one
        csrf = null;
        takesCookie = false;
        throw Object.assign(refusal, {csrfRefused: true});
    }

    return {get, post};
}

/** A 401 or 403 that is not Peekaboot's own came before the request reached SQL Studio, so nothing ran. */
function refusedAhead({status, problem}) {
    return (status === 401 || status === 403) && !problem?.reason;
}

function xsrfCookie(cookies) {
    return cookies.match(/(?:^|;\s*)XSRF-TOKEN=([^;]*)/)?.[1];
}

/**
 * What to tell the reader about a failed request. A problem's own detail is shown as it is, since
 * it knows whether a change may have gone through. `commit` is for a request that runs a statement,
 * whether its changes were to be committed: when no such detail came back, that is all there is to say.
 */
export function failureText({message, status, problem, neverSent, csrfRefused}, {commit} = {}) {
    const detail = problem?.detail;
    if (csrfRefused) {
        const csrf = `The application answered HTTP ${status} before the request reached SQL Studio.`
            + ' Its CSRF protection is the likely cause. Try again, or reload this page.';
        return detail ? `${detail}\n${csrf}` : csrf;
    }
    if (detail) return detail;

    const unanswered = !status || status >= 500;
    const what = status ? `${message}, with no explanation.` : `The application gave no readable answer: ${message}.`;
    if (commit === undefined || !unanswered || neverSent) return what;
    return commit
        ? `${what} It may have taken effect all the same.`
        : `${what} The statement may have run. SQL Studio does not commit its changes.`;
}

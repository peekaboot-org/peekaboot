/**
 * What the Health tab reads off one call of /api/health/history at the reader's slow
 * threshold: how the call is classed, which of its checks were slow, and which calls a
 * filter keeps. Pure, so the table and the chart class a call the same way.
 *
 * Slow means at or over the threshold. A timed-out call is a problem as well, and its class
 * says timed out, since that is the stronger statement.
 */

export const THRESHOLDS_MS = [500, 1000, 5000];
export const DEFAULT_THRESHOLD_MS = 1000;

/** 'timed-out', 'problem' (not UP), 'slow' or 'healthy', the first that applies. */
export function callClass(call, thresholdMs) {
    if (call.timedOut) return 'timed-out';
    if (call.status !== 'UP') return 'problem';
    if (isSlow(call.durationMs, thresholdMs)) return 'slow';
    return 'healthy';
}

/**
 * The call's leaf checks at or over the threshold, slowest first. Leaves only: a composite
 * takes as long as its slowest child, so listing it would repeat the child.
 */
export function slowChecks(call, thresholdMs) {
    return (call.checks ?? [])
        .filter(check => isSlow(check.durationMs, thresholdMs))
        .map(({name, durationMs}) => ({name, durationMs}))
        .sort((a, b) => b.durationMs - a.durationMs);
}

/** Whether a measured duration is at or over the threshold; an unmeasured one never is. */
export function isSlow(durationMs, thresholdMs) {
    return typeof durationMs === 'number' && durationMs >= thresholdMs;
}

/** The predicate of the table's filter: 'all', 'problems' (not UP or timed out) or 'slow'. */
export function keptBy(filter, thresholdMs) {
    switch (filter) {
        case 'problems':
            return call => call.status !== 'UP' || call.timedOut;
        case 'slow':
            return call => isSlow(call.durationMs, thresholdMs);
        default:
            return () => true;
    }
}

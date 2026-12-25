/**
 * Where the dashboard, the toolbar and the trace-detail overlay decide how a duration, a
 * span's issues, a log level or a health status is coloured.
 *
 * The duration thresholds are the backend's effective ones, handed in as `features` by every
 * caller: the dashboard's from /api/features (see the backend's Features record), the dev
 * toolbar's from its data blob, under the same names.
 */

/**
 * Severity of a latency, as a CSS modifier suffix, at the span thresholds. Deliberately
 * distinct from log-level vocabulary: 'warn' and 'error' describe log records and health
 * status, never how long something took. At or above a threshold is slow (>=), the same
 * comparison IssueDetector raises SLOW/VERY_SLOW with. Where a span's own issues are in
 * hand, issueSeverity() is the backend's judgement and is preferred over re-deriving one
 * here.
 */
export function durationSeverity(ms, features) {
    if (ms == null) return '';
    if (ms >= features?.verySlowSpanThresholdMs) return 'very-slow';
    if (ms >= features?.slowSpanThresholdMs) return 'slow';
    return '';
}

/** A severity suffix as the components.css class that colours a duration by it; '' for none. */
export function severityClass(severity) {
    return severity ? `pk-duration--${severity}` : '';
}

/**
 * Severity of a query's duration at the query threshold - the one behind the backend's
 * SLOW_QUERY issue, which knows a single tier: a query at or above it (>=) is slow.
 */
export function querySeverity(ms, features) {
    if (ms == null) return '';
    return ms >= features?.slowQueryThresholdMs ? 'slow' : '';
}

/** Every IssueSeverity word the backend sends with an issue, in the enum's order: the suffix it colours a duration with, and the badge tier (components.css) it takes where it has no duration to colour. */
const ISSUE_SEVERITY_STYLES = Object.freeze({
    info: Object.freeze({duration: '', badge: 'info'}),
    warning: Object.freeze({duration: 'slow', badge: 'warn'}),
    error: Object.freeze({duration: 'very-slow', badge: 'error'})
});

export const ISSUE_SEVERITIES = Object.keys(ISSUE_SEVERITY_STYLES);

/** The issue types that say how long a span took; any other type, one the frontend has never heard of included, gets a badge instead. */
export const DURATION_ISSUE_TYPES = Object.freeze(new Set(['SLOW', 'VERY_SLOW', 'SLOW_QUERY']));

/** Whether an issue colours its span's duration. A held connection is measured in milliseconds too, but of idle time, not of latency. */
export function coloursDuration(issue) {
    return DURATION_ISSUE_TYPES.has(issue.type);
}

/**
 * The worst latency severity among a span's issues, read off each issue's severity. Only an issue
 * that says how long the span took colours a duration; a repeated query's count or a held
 * connection's idle time say nothing about it.
 */
export function issueSeverity(issues) {
    const severities = (issues || [])
        .filter(coloursDuration)
        .map(issue => ISSUE_SEVERITY_STYLES[issue.severity]?.duration || '');
    if (severities.includes('very-slow')) return 'very-slow';
    if (severities.includes('slow')) return 'slow';
    return '';
}

/** The badge variant an issue's severity word takes; an unknown word stays muted. */
export function issueBadgeVariant(severity) {
    return ISSUE_SEVERITY_STYLES[severity]?.badge || 'muted';
}

/** The levels a captured log line can carry, most severe first - Logback's, minus OFF and ALL, which never label an event. */
export const LOG_LEVELS = Object.freeze(['ERROR', 'WARN', 'INFO', 'DEBUG', 'TRACE']);

/** A log level as a badge variant: ERROR/WARN/INFO map to their own tier; DEBUG, TRACE and unset are muted. */
export function logLevelVariant(level) {
    if (level === 'ERROR') return 'error';
    if (level === 'WARN') return 'warn';
    if (level === 'INFO') return 'info';
    return 'muted';
}

/** Actuator health status as a badge modifier suffix. */
export function healthSeverity(status) {
    if (status === 'UP') return 'ok';
    if (status === 'DOWN' || status === 'OUT_OF_SERVICE') return 'error';
    return 'muted';
}

/** A scheduled task's last-execution status: SUCCESS -> ok, FAILED -> error, everything else (PENDING/RUNNING/UNKNOWN/unset) -> muted. */
export function taskStatusVariant(status) {
    if (status === 'SUCCESS') return 'ok';
    if (status === 'FAILED') return 'error';
    return 'muted';
}

/** Every MigrationState the backend collapses Flyway's states onto, and the badge tier each gets. */
const MIGRATION_STATE_VARIANTS = Object.freeze({
    SUCCESS: 'ok', PENDING: 'muted', FAILED: 'error', IGNORED: 'muted', UNKNOWN: 'muted'
});

export const MIGRATION_STATES = Object.keys(MIGRATION_STATE_VARIANTS);

export function migrationStateVariant(state) {
    return MIGRATION_STATE_VARIANTS[state] || 'muted';
}

const CHANGE_SET_EXEC_TYPE_VARIANTS = Object.freeze({
    EXECUTED: 'ok', FAILED: 'error', SKIPPED: 'muted', RERAN: 'ok', MARK_RAN: 'muted', UNKNOWN: 'muted'
});

export const CHANGE_SET_EXEC_TYPES = Object.keys(CHANGE_SET_EXEC_TYPE_VARIANTS);

export function changeSetExecTypeVariant(execType) {
    return CHANGE_SET_EXEC_TYPE_VARIANTS[execType] || 'muted';
}

const IDLE_LEVEL_VARIANTS = Object.freeze({OK: 'ok', LOW: 'warn', EXHAUSTED: 'error'});

export const IDLE_LEVELS = Object.keys(IDLE_LEVEL_VARIANTS);

const FINDING_SEVERITY_VARIANTS = Object.freeze({WARNING: 'warn', NOTE: 'info'});

export const FINDING_SEVERITIES = Object.keys(FINDING_SEVERITY_VARIANTS);

/** How serious a finding on a query plan is, as a badge variant. */
export function findingSeverityVariant(severity) {
    return FINDING_SEVERITY_VARIANTS[severity] || 'muted';
}

/** How close a connection pool is to making a borrower wait, as a badge variant. */
export function idleLevelVariant(level) {
    return IDLE_LEVEL_VARIANTS[level] || 'muted';
}

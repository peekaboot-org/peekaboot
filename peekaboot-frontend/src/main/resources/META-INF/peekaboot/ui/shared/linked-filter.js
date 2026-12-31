/**
 * The filter another tab links into the Traces tab with (the Systems tab's numbers): the
 * hash keys are the /api/traces parameters of the same names, passed through untouched.
 */
import {formatDateTime} from './format.js';

export const LINKED_FILTER_KEYS = ['system', 'failedSystem', 'consumedFrom', 'failedConsumedFrom', 'run', 'route', 'outcome'];

// The listing's only outcome filter is the failed traces, so nothing else is accepted.
const FAILED_OUTCOME = 'ERROR';

/** The linked filter the hash params name: only the keys that hold a value, a stale outcome dropped. */
export function linkedFilterFromParams(params) {
    const filter = {};
    for (const key of LINKED_FILTER_KEYS) {
        const value = params?.[key];
        if (typeof value === 'string' && value !== '') filter[key] = value;
    }
    if (filter.outcome !== FAILED_OUTCOME) delete filter.outcome;
    return filter;
}

/** The chip's words, like "System orders-db, failed calls, run 30 Dec 2026, 08:00"; `display` is the reader's {locale, timeZone}. */
export function linkedFilterText(filter, display = {}) {
    const parts = [];
    if (filter.system && filter.system !== filter.failedSystem) parts.push(`System ${filter.system}`);
    if (filter.failedSystem) parts.push(`System ${filter.failedSystem}`, 'failed calls');
    if (filter.consumedFrom && filter.consumedFrom !== filter.failedConsumedFrom) parts.push(`Consumed from ${filter.consumedFrom}`);
    if (filter.failedConsumedFrom) parts.push(`Consumed from ${filter.failedConsumedFrom}`, 'failed calls');
    if (filter.route) parts.push(`Route ${filter.route}`);
    if (filter.outcome) parts.push('failed traces');
    if (filter.run) parts.push(`run ${formatDateTime(filter.run, display)}`);
    return parts.join(', ');
}

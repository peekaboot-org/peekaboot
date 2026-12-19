/**
 * The "Health" tab: the calls to /peekaboot/api/health over the last 24 hours, newest first,
 * against a slow threshold the reader picks here. Peekaboot keeps no threshold of its own for
 * them.
 *
 * Fetched from its own endpoint, on the self-fetching-tab.js contract: the whole history on
 * every show and refresh. The threshold, the filter and the last calls live in this tab
 * instance, so the two controls re-render without a fetch and survive every refresh.
 */
import {selfFetchingTab} from '../../shared/self-fetching-tab.js';
import {DEFAULT_THRESHOLD_MS} from './health-calls.js';
import {createHealthTable} from './health-table.js';

export const id = 'health';

// The history's own cap, so one request holds all of it.
const HISTORY_LIMIT = 10000;

export function isAvailable(data, features) {
    return Boolean(features?.health);
}

export function create(container) {
    const thresholdSelect = container.querySelector('#health-threshold');
    const filterSelect = container.querySelector('#health-filter');
    let thresholdMs = DEFAULT_THRESHOLD_MS;
    let filter = filterSelect.value;
    let calls = [];
    // made on the first answer, when the context's client is known
    let table = null;

    const tab = selfFetchingTab({
        fetch: fetchHistory,
        renderResult: (panel, result, context) => {
            calls = result;
            table ??= createHealthTable(container, {client: context.client, display: currentDisplay});
            renderTable();
        },
        renderError: (panel, error) => {
            console.warn('Health history unavailable:', error);
            container.querySelector('#health-calls').hidden = true;
            container.querySelector('#health-more').classList.add('hidden');
            const note = container.querySelector('#no-health-calls');
            note.textContent = `Failed to load the health history: ${error.message}`;
            note.hidden = false;
        }
    });

    thresholdSelect.value = String(thresholdMs);
    thresholdSelect.addEventListener('change', () => {
        thresholdMs = Number(thresholdSelect.value);
        renderTable();
    });
    filterSelect.addEventListener('change', () => {
        filter = filterSelect.value;
        renderTable();
    });

    function currentDisplay() {
        const {locale, timeZone} = tab.context();
        return {locale, timeZone};
    }

    function renderTable() {
        table?.render(calls, {thresholdMs, filter});
    }

    function load(data, context) {
        return tab.load(container, context);
    }

    return {show: load, update: load, hide: tab.stop};
}

/** Every call of the history, following `next` until the last page; null once a newer request overtook one. */
async function fetchHistory(context) {
    const calls = [];
    let cursor;
    do {
        const page = await context.client.get('/api/health/history', {params: {limit: HISTORY_LIMIT, cursor}});
        if (page === null) return null;
        calls.push(...page.calls);
        cursor = page.next;
    } while (cursor != null);
    return calls;
}

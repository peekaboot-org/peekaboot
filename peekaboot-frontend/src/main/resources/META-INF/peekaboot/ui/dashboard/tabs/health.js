/**
 * The "Health" tab: the calls to /peekaboot/api/health over the last 24 hours, charted and
 * listed newest first, against a slow threshold the reader picks here. Peekaboot keeps no
 * threshold of its own for them. The chart shows every call whatever the filter.
 *
 * Fetched from its own endpoint, on the self-fetching-tab.js contract: the whole history on
 * every show and refresh. The threshold, the filter and the last calls live in this tab
 * instance, so the two controls re-render without a fetch and survive every refresh.
 */
import {selfFetchingTab} from '../../shared/self-fetching-tab.js';
import {keptBy} from './health-calls.js';
import {createHealthChart} from './health-chart.js';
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
    let thresholdMs = Number(thresholdSelect.value);
    let filter = filterSelect.value;
    let calls = [];
    // made on the first answer or failure, when the context's client is known
    let table = null;
    // made on the first answer, so a dashboard that never opens the tab never loads uPlot
    let chart = null;

    const tab = selfFetchingTab({
        fetch: fetchHistory,
        renderResult: (panel, result, context) => {
            calls = result;
            tableFor(context).clearFailure();
            chart ??= createHealthChart(container.querySelector('#health-chart'), {dateOptions: currentDisplay, onSelect: revealCall});
            render();
        },
        renderError: (panel, error, context) => tableFor(context).showFailure(error)
    });

    thresholdSelect.addEventListener('change', () => {
        thresholdMs = Number(thresholdSelect.value);
        render();
    });
    filterSelect.addEventListener('change', () => {
        filter = filterSelect.value;
        renderTable();
    });

    function tableFor(context) {
        table ??= createHealthTable(container, {client: context.client, display: currentDisplay});
        return table;
    }

    function currentDisplay() {
        const {locale, timeZone} = tab.context();
        return {locale, timeZone};
    }

    function render() {
        chart?.setCalls(calls, thresholdMs, Date.now())
            ?.catch(error => console.warn('Health chart could not be drawn:', error));
        renderTable();
    }

    function renderTable() {
        table?.render(calls, {thresholdMs, filter});
    }

    /** A clicked point's row, under All when the chosen filter hides the call. */
    function revealCall(id) {
        if (!keptBy(filter, thresholdMs)(calls.find(call => call.id === id))) {
            filter = 'all';
            filterSelect.value = filter;
            renderTable();
        }
        table.reveal(id);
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

/**
 * One of the application's data sources as a card: the Overview tab shows one for each, the SQL
 * Studio tab the one its statements run on.
 */
import {badge, disclosure, emptyState, kvRow} from '../shared/components.js';
import {el, button} from '../shared/dom.js';
import {formatHosts} from '../shared/format.js';
import {healthSeverity} from '../shared/severity.js';

// Both tabs' cards are in the document at once, and an id names one element.
let paramsSequence = 0;

/**
 * `dataSource` is one entry of the insights payload's `dataSources`. With `collapsible`, the
 * header alone is always in sight and its button shows the rest: `expanded` is where it starts,
 * `onToggle(expanded)` hears of every change.
 */
export function dataSourceCard(dataSource, {collapsible} = {}) {
    const {name, health, databaseName, hosts, username, databaseProduct, driver, properties} = dataSource;
    const {card, body} = emptyCard(name || 'DataSource', health ? badge(health, healthSeverity(health)) : null);
    body.append(
        kvRow('Database', databaseName),
        kvRow('Host', formatHosts(hosts), {mono: true}),
        kvRow('User', username),
        kvRow('Product', databaseProduct),
        kvRow('Driver', driver));

    const params = Object.entries(properties || {});
    if (params.length > 0) {
        // The backend (MaskingEngine) already masked sensitive connection params -
        // this just renders whatever value it sent, same as every other tab.
        const paramsId = `datasource-params-${++paramsSequence}`;
        const paramsEl = el('div', {className: 'pk-datasources__params', attrs: {id: paramsId, hidden: ''}},
            el('div', {className: 'pk-datasources__params-list'},
                ...params.map(([key, value]) => kvRow(key, value, {tight: true, mono: true}))));

        const toggleBtn = button({
            className: 'pk-btn pk-btn--small pk-btn--expand',
            text: 'Connection Params',
            attrs: {'aria-expanded': 'false', 'aria-controls': paramsId}
        });
        body.appendChild(el('div', {className: 'pk-datasources__toggle'}, toggleBtn));
        card.appendChild(paramsEl);

        toggleBtn.addEventListener('click', () => {
            const willExpand = toggleBtn.getAttribute('aria-expanded') !== 'true';
            toggleBtn.setAttribute('aria-expanded', String(willExpand));
            paramsEl.hidden = !willExpand;
        });
    }

    if (collapsible) collapse(card, collapsible);
    return card;
}

function collapse(card, {expanded, onToggle}) {
    const [header, ...rest] = card.children;
    const details = el('div', {}, ...rest);
    const toggle = button({className: 'pk-btn pk-btn--small pk-btn--expand pk-card__toggle', text: 'Details'});
    const panel = disclosure(toggle, details, {expanded});
    toggle.addEventListener('click', () => onToggle(panel.isExpanded()));
    header.append(toggle);
    card.append(details);
}

/** The card of a data source the payload does not hold, because its database never answered, say. */
export function unreadDataSourceCard(name) {
    const {card, body} = emptyCard(name);
    body.append(emptyState('No connection details yet'));
    return card;
}

function emptyCard(name, status) {
    const header = el('div', {className: 'pk-card__header pk-label'},
        el('span', {className: 'pk-card__icon', text: '\u{1F5C2}', attrs: {'aria-hidden': 'true'}}),
        el('h2', {className: 'pk-card__title', text: name}),
        status);
    const body = el('div', {className: 'pk-card__body'});
    return {card: el('div', {className: 'pk-card', attrs: {'data-datasource': name}}, header, body), body};
}

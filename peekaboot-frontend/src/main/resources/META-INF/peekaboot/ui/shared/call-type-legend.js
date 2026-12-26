/**
 * The call types as one row of toggle chips: the key to the Spans tab's icons and colours and
 * its filter, and the call-type filter of the Traces list. The caller keeps the selection and
 * hands it back to `showPressed` after each change.
 */
import {el, button, svgIcon} from './dom.js';
import {CALL_TYPES, cssClass} from './call-types.js';

/** A chip per type of `types`, in CALL_TYPES order, named `label` for assistive technology. */
export function callTypeLegend(types, label = 'Call types') {
    return el('ul', {className: 'pk-gantt-legend', attrs: {'aria-label': label}},
        ...CALL_TYPES.filter(type => types.has(type.id)).map(type =>
            el('li', {className: `pk-gantt-legend__item ${cssClass(type.id)}`},
                button({className: 'pk-unbutton pk-gantt-legend__button', attrs: {'aria-pressed': 'false', 'data-call-type': type.id}},
                    callTypeIcon(type), type.label))));
}

export function callTypeIcon(type, system) {
    return svgIcon(type.shapes, {
        size: 14, strokeWidth: 2, className: 'pk-gantt-type-icon', title: system ? `${type.label} · ${system}` : undefined
    });
}

/** Presses the chips of `selected` and releases the rest. */
export function showPressed(legend, selected) {
    legend.querySelectorAll('.pk-gantt-legend__button').forEach(chip =>
        chip.setAttribute('aria-pressed', String(selected.has(chip.dataset.callType))));
}

/** The id of the type whose chip `event` hit, null for a click elsewhere in the legend. */
export function pressedTypeOf(event) {
    return event.target.closest('.pk-gantt-legend__button')?.dataset.callType ?? null;
}

/** `selected` with `id` added, or removed when it is in. */
export function toggled(selected, id) {
    const next = new Set(selected);
    if (!next.delete(id)) next.add(id);
    return next;
}

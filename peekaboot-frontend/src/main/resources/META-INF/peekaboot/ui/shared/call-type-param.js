/** How a call-type selection is read from and written to a link: the Spans tab's "?type=" and the Traces list's "calls=". */
import {CALL_TYPES} from './call-types.js';

/** The selected types: the param's known ids that the tree has, once each. */
export function parseTypes(param, presentIds) {
    return new Set((param || '').split(',').filter(id => presentIds.has(id)));
}

/** The "?type=" value for `selected`, in legend order whatever order it was pressed in; '' for none. */
export function formatTypes(selected) {
    return CALL_TYPES.filter(type => selected.has(type.id)).map(type => type.id).join(',');
}

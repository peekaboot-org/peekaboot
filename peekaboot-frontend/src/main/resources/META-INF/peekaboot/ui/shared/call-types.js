/**
 * The seven call types the backend gives every span (CallType), in legend order, with the
 * label and the 24x24 icon shapes (for svgIcon in dom.js) each is shown by. Colour never
 * carries a type alone: the shape and the label say it too. Dependency-free so the tab, its
 * filter and the tests share one list.
 */
export const CALL_TYPES = Object.freeze([
    {id: 'INCOMING', label: 'Incoming request', shapes: [
        ['path', {d: 'M12 3v12'}], ['path', {d: 'M7 10l5 5 5-5'}], ['path', {d: 'M5 20h14'}]]},
    {id: 'OUTGOING', label: 'Outgoing call', shapes: [
        ['path', {d: 'M7 17L17 7'}], ['path', {d: 'M8 7h9v9'}]]},
    {id: 'SQL', label: 'SQL', shapes: [
        ['ellipse', {cx: 12, cy: 6, rx: 7, ry: 3}],
        ['path', {d: 'M5 6v12c0 1.7 3.1 3 7 3s7-1.3 7-3V6'}],
        ['path', {d: 'M5 12c0 1.7 3.1 3 7 3s7-1.3 7-3'}]]},
    {id: 'DATA_STORE', label: 'Data store', shapes: [
        ['path', {d: 'M12 3l9 5-9 5-9-5 9-5z'}], ['path', {d: 'M3 13l9 5 9-5'}]]},
    {id: 'MESSAGING', label: 'Messaging', shapes: [
        ['rect', {x: 3, y: 5, width: 18, height: 14, rx: 2}], ['path', {d: 'M3 7l9 6 9-6'}]]},
    {id: 'BACKGROUND', label: 'Background', shapes: [
        ['circle', {cx: 12, cy: 12, r: 9}], ['path', {d: 'M12 7v5l3 2'}]]},
    {id: 'APP_CODE', label: 'App code', shapes: [
        ['path', {d: 'M8 7l-5 5 5 5'}], ['path', {d: 'M16 7l5 5-5 5'}]]}
].map(Object.freeze));

const KNOWN_IDS = new Set(CALL_TYPES.map(type => type.id));

/** The span's call type id; a newer server's unknown value, or an older server's missing one, reads as app code. */
export function callTypeOf(span) {
    return KNOWN_IDS.has(span.callType) ? span.callType : 'APP_CODE';
}

/** A command to a data store such as Redis or MongoDB: no SQL, so neither shown as SQL nor judged slow as a query. */
export function isDataStoreCall(span) {
    return span != null && callTypeOf(span) === 'DATA_STORE';
}

export function cssClass(id) {
    return `pk-gantt-type--${id.toLowerCase().replaceAll('_', '-')}`;
}

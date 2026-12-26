/**
 * Walks a served trace's spans. Free of the DOM, so the trace overlay and SQL Studio share it and
 * the Node tests can import it.
 */

/** The trees a trace holds: the span tree, or for a trace whose root has not arrived, each subtree that has. */
export function topLevelSpans(trace) {
    return trace.data.rootSpan ? [trace.data.rootSpan] : (trace.data.orphans || []);
}

/** Every span of the trace, depth first: the root's tree, or each arrived subtree in turn. */
export function* traceSpans(trace) {
    for (const top of topLevelSpans(trace)) yield* spansOf(top);
}

/** Every span of the tree under `root`, `root` first, depth first. */
export function* spansOf(root) {
    if (!root) return;
    yield root;
    for (const child of root.children || []) yield* spansOf(child);
}

export function findSpan(trace, spanId) {
    for (const span of traceSpans(trace)) {
        if (span.spanId === spanId) return span;
    }
    return null;
}

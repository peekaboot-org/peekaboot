/**
 * Copy-to-clipboard controls: a labelled, full-length trace or span id that copies itself
 * when clicked, and a copy button for text a view is showing, read when it is clicked.
 *
 * Ids appear on three surfaces - the dashboard document, the toolbar's shadow root and
 * the overlay's shadow root - and the click is handled by a single delegated listener per
 * root: content re-renders freely without leaking listeners or needing to re-bind. The
 * result of a copy is announced by the root's one live region. A button's children are
 * presentational, so a status inside the control itself would never be read out.
 */
import {el, button} from './dom.js';

const COPY_ICON = '⧉';
const COPIED_ICON = '✓';
const COPIED_FEEDBACK_MS = 1500;

const boundRoots = new WeakSet();
/** The live region of each bound root. */
const statusRegions = new WeakMap();
/** The feedback timer of each control and each live region, keyed by the element so the DOM carries no expando. */
const feedbackTimers = new WeakMap();

/** The text source of each copyableText control, called on click so it copies what is shown then. */
const textSources = new WeakMap();

/**
 * The control as a detached element. `label` names the kind of id ("traceId", "spanId")
 * and is shown as a prefix, so the value is never a bare hex string with no explanation.
 */
export function copyableId(value, {label, truncate = false} = {}) {
    if (!value) {
        return el('span', {className: 'pk-copy pk-copy--empty', text: `${label || ''} -`});
    }
    const id = String(value);
    return button({
        className: 'pk-copy' + (truncate ? ' pk-copy--truncate' : ''),
        title: `Copy ${label || ''}`,
        attrs: {'data-pk-copy': id, 'aria-label': `Copy ${label || ''} ${id}`}
    },
    label ? el('span', {className: 'pk-copy__label', text: label}) : null,
    // Not painted between flex items; without it the visible text is one word the aria-label lacks.
    label ? ' ' : null,
    el('span', {className: 'pk-copy__value', text: id}),
    el('span', {className: 'pk-copy__icon', text: COPY_ICON, attrs: {'aria-hidden': 'true'}}));
}

/**
 * A copy button for text that is not its own label - the SQL a view is showing, say.
 * `textSource` is called on every click, so the control copies what the view shows at that
 * moment rather than what it showed when it was built.
 */
export function copyableText(textSource, {label}) {
    const control = button({
        className: 'pk-copy',
        title: `Copy ${label}`,
        attrs: {'aria-label': `Copy ${label}`}
    },
    el('span', {className: 'pk-copy__label', text: `Copy ${label}`}),
    el('span', {className: 'pk-copy__icon', text: COPY_ICON, attrs: {'aria-hidden': 'true'}}));
    textSources.set(control, textSource);
    return control;
}

/**
 * Attaches the one delegated click listener a root needs and gives it the live region its
 * copies are announced in. Safe to call repeatedly - a root is only ever bound once. Pass
 * a document, a shadow root or an element that outlives the re-renders of its controls.
 */
export function bindCopyables(root) {
    if (!root || boundRoots.has(root)) {
        return;
    }
    boundRoots.add(root);
    // In place before the first copy: a region that arrives together with its text can go unannounced.
    statusRegion(root);
    // Capture, not bubble. The clickable things an id sits inside - the toolbar bar, a
    // trace row - listen on elements *below* this root, so a bubbling listener here would
    // run after them and stopPropagation would come too late to stop the overlay opening.
    root.addEventListener('click', event => {
        const target = event.target;
        const button = target && target.closest ? target.closest('.pk-copy') : null;
        const value = button ? copyValue(button) : null;
        if (value == null || !root.contains(button)) {
            return;
        }
        // copying an id is not a request to also open or filter whatever contains it
        event.stopPropagation();
        event.preventDefault();
        copyText(value).then(ok => showResult(button, statusRegion(root), ok));
    }, true);
}

/** A text control's current answer, or the id an id control was built with; nothing for the empty placeholder. */
function copyValue(control) {
    return textSources.has(control) ? textSources.get(control)() : control.dataset.pkCopy;
}

/** The root's live region, appended again when a re-render of the root took it out. */
function statusRegion(root) {
    const parent = root.body ?? root;
    let region = statusRegions.get(root);
    if (region?.parentNode !== parent) {
        region = parent.appendChild(el('span', {className: 'pk-copy__status', attrs: {role: 'status'}}));
        statusRegions.set(root, region);
    }
    return region;
}

function showResult(button, status, ok) {
    const icon = button.querySelector('.pk-copy__icon');
    if (icon) icon.textContent = ok ? COPIED_ICON : COPY_ICON;
    status.textContent = ok ? 'Copied' : 'Copy failed';
    button.classList.toggle('pk-copy--copied', ok);
    button.classList.toggle('pk-copy--failed', !ok);

    resetAfterFeedback(button, () => {
        if (icon) icon.textContent = COPY_ICON;
        button.classList.remove('pk-copy--copied', 'pk-copy--failed');
    });
    // On its own timer: the region is shared, and a control's reset must not cut short a later copy's result.
    resetAfterFeedback(status, () => {
        status.textContent = '';
    });
}

/** Runs `reset` once the feedback period is over, in place of a reset `element` still has pending. */
function resetAfterFeedback(element, reset) {
    clearTimeout(feedbackTimers.get(element));
    feedbackTimers.set(element, setTimeout(reset, COPIED_FEEDBACK_MS));
}

/**
 * navigator.clipboard exists only in a secure context, which rules out an app served
 * over plain HTTP from anything but localhost - exactly where a dev toolbar tends to
 * run. Falls back to the legacy selection copy there.
 */
function copyText(value) {
    if (navigator.clipboard && window.isSecureContext) {
        return navigator.clipboard.writeText(value).then(() => true, () => legacyCopy(value));
    }
    return Promise.resolve(legacyCopy(value));
}

function legacyCopy(value) {
    // must live in the document, not a shadow root: execCommand acts on the document
    // selection, which cannot address nodes inside a shadow tree
    const area = document.createElement('textarea');
    area.value = value;
    area.setAttribute('readonly', '');
    area.style.position = 'fixed';
    area.style.top = '-1000px';
    area.style.opacity = '0';
    document.body.appendChild(area);
    try {
        area.select();
        return document.execCommand('copy');
    } catch {
        return false;
    } finally {
        area.remove();
    }
}

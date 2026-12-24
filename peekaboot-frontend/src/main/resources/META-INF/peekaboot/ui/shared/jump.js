/**
 * Takes the reader from a link to the row it is about, on the same page or behind a tab switch.
 */
const JUMP_FLASH_MS = 2000;

// The running timer per target: a second jump to a row must not lose its flash to the first one's.
const flashTimers = new WeakMap();

/** Scrolls to `target`, moves the focus onto it and flashes it, so the eye lands where the focus went. */
export function jumpTo(target) {
    target.scrollIntoView({block: 'center'});
    target.tabIndex = -1;
    target.focus({preventScroll: true});
    target.classList.add('pk-jump-flash');
    clearTimeout(flashTimers.get(target));
    flashTimers.set(target, setTimeout(() => target.classList.remove('pk-jump-flash'), JUMP_FLASH_MS));
}

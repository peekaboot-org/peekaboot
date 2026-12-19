/**
 * Lazy loading of the vendored uPlot chart library, and the width a chart is drawn at, shared
 * by every tab that draws a chart.
 */

const UPLOT_SCRIPT = new URL('../vendor/uplot/uplot.iife.min.js', import.meta.url);
const UPLOT_STYLES = new URL('../vendor/uplot/uplot.min.css', import.meta.url);
const MIN_CHART_WIDTH = 200;

let uplotReady = null;
let stylesInjected = false;

/** Resolves once window.uPlot is usable; injects the vendored script/stylesheet on first call. */
export function ensureUplot() {
    if (window.uPlot) return Promise.resolve();
    if (!uplotReady) {
        // its own flag: a failed script load resets uplotReady for a retry, and the retry
        // must not append a second copy of the stylesheet
        if (!stylesInjected) {
            stylesInjected = true;
            const styles = document.createElement('link');
            styles.rel = 'stylesheet';
            styles.href = UPLOT_STYLES.href;
            document.head.appendChild(styles);
        }

        uplotReady = new Promise((resolve, reject) => {
            const script = document.createElement('script');
            script.src = UPLOT_SCRIPT.href;
            script.onload = () => resolve();
            script.onerror = () => {
                uplotReady = null;             // let a later chart retry the load
                reject(new Error('uPlot failed to load'));
            };
            document.head.appendChild(script);
        });
    }
    return uplotReady;
}

/** The width of a chart in a mount `width` CSS px wide, never under the least a chart is drawn at. */
export function chartWidth(width) {
    return Math.max(width || 0, MIN_CHART_WIDTH);
}

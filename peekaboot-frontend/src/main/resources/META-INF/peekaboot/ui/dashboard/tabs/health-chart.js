/**
 * The Health tab's duration chart: one point per call over the last 24 hours, styled by the
 * call's class (see health-calls.js), on a log scale, with a dashed line at the reader's slow
 * threshold. A click on a point hands its call's id to onSelect.
 *
 * The draw hook writes what it drew onto the mount, for the browser tests: data-threshold-y,
 * the line's y, and data-marks, space-separated "<id>:<class>:<x>:<y>". Both are in CSS px
 * inside .u-over.
 */
import {setDataAttribute} from '../../shared/dom.js';
import {formatDurationMs, instantMs} from '../../shared/format.js';
import {chartWidth, ensureUplot} from '../../shared/uplot.js';
import {axisColors, themeToken} from '../../shared/chart-colors.js';
import {timeAxis, valueAxis, zonedDate} from '../../shared/chart-axes.js';
import {callClass} from './health-calls.js';

const WINDOW_MS = 24 * 60 * 60 * 1000;
const CHART_HEIGHT = 200;
// A log scale has no zero, and a call under a millisecond is plotted as one.
const MIN_DURATION_MS = 1;
// CSS px around a point that still selects it: a healthy point alone is too small a target.
const HIT_RADIUS = 8;

/** Drawn in this order, so a healthy point never covers one that stands out. */
const CLASSES = [
    {name: 'healthy', label: 'Healthy', token: '--pk-text-muted', size: 5, hollow: false},
    {name: 'slow', label: 'Slow', token: '--pk-warning-text', size: 8, hollow: false},
    {name: 'problem', label: 'Problem', token: '--pk-danger', size: 8, hollow: false},
    {name: 'timed-out', label: 'Timed out', token: '--pk-danger', size: 10, hollow: true}
];

/** `dateOptions()` answers the reader's current {locale, timeZone}; `onSelect(id)` gets a clicked call's id. */
export function createHealthChart(mount, {dateOptions, onSelect}) {
    let plot = null;
    let shown = null;
    // the points drawn last, for the click: {id, name, x, y} in CSS px inside .u-over
    let marks = [];

    new ResizeObserver(entries => {
        const {width} = entries[0].contentRect;
        // zero while the tab is hidden
        if (width > 0) plot?.setSize({width: chartWidth(width), height: CHART_HEIGHT});
    }).observe(mount);
    // uPlot bakes the resolved token colours into the canvas, so a theme switch rebuilds the chart
    new MutationObserver(() => {
        plot?.destroy();
        plot = null;
        draw();
    }).observe(document.documentElement, {attributes: true, attributeFilter: ['data-theme']});

    async function setCalls(calls, thresholdMs, nowMs) {
        const data = chartData(calls, thresholdMs);
        // A browser clock behind the application's would otherwise leave its newest calls past the plot's edge.
        const newestMs = (data.data[0].at(-1) ?? 0) * 1000;
        shown = {...data, thresholdMs, endMs: Math.max(nowMs, newestMs)};
        try {
            await ensureUplot();
        } catch (error) {
            console.warn('Health chart could not be loaded:', error);
            return;
        }
        draw();
    }

    function draw() {
        if (!shown || !window.uPlot) return;
        if (plot) {
            plot.setData(shown.data);
        } else {
            plot = new window.uPlot(options(), shown.data, mount);
            plot.over.addEventListener('click', select);
        }
    }

    function options() {
        const colors = themeColors();
        return {
            width: chartWidth(mount.clientWidth),
            height: CHART_HEIGHT,
            tzDate: zonedDate(dateOptions),
            scales: {
                x: {time: true, range: () => [(shown.endMs - WINDOW_MS) / 1000, shown.endMs / 1000]},
                y: {distr: 3, log: 10, range: (u, min, max) => decades(min, max, shown.thresholdMs)}
            },
            series: [{}, ...CLASSES.map((style, index) => pointSeries(style, colors.points[index]))],
            axes: [
                timeAxis(colors, dateOptions),
                valueAxis('y', 3, colors, value => formatDurationMs(value, {locale: dateOptions().locale}))
            ],
            legend: {
                show: true,
                live: false,
                markers: {fill: (u, seriesIndex) => u.series[seriesIndex].points.fill(u, seriesIndex)}
            },
            // uPlot's drag.click drops a click that moved, as its edge snap makes one on the newest calls
            cursor: {drag: {x: false, y: false, click: () => {}}, points: {show: false}},
            hooks: {draw: [u => drawThreshold(u, colors.threshold)]}
        };
    }

    function drawThreshold(u, color) {
        const ratio = window.uPlot.pxRatio || window.devicePixelRatio || 1;
        const y = Math.round(u.valToPos(shown.thresholdMs, 'y', true));
        const {left, width} = u.bbox;
        const ctx = u.ctx;
        ctx.save();
        ctx.strokeStyle = color;
        ctx.lineWidth = ratio;
        ctx.setLineDash([4 * ratio, 4 * ratio]);
        ctx.beginPath();
        ctx.moveTo(left, y);
        ctx.lineTo(left + width, y);
        ctx.stroke();
        ctx.restore();
        readBack(u);
    }

    function readBack(u) {
        const [xs, ...ys] = shown.data;
        marks = [];
        shown.calls.forEach((call, i) => {
            const series = CLASSES.findIndex(style => style.name === shown.classes[i]);
            if (!u.series[series + 1].show) return;
            marks.push({id: call.id, name: shown.classes[i], x: u.valToPos(xs[i], 'x'), y: u.valToPos(ys[series][i], 'y')});
        });
        setDataAttribute(mount, 'thresholdY', String(tenths(u.valToPos(shown.thresholdMs, 'y'))));
        setDataAttribute(mount, 'marks', marks.map(mark => `${mark.id}:${mark.name}:${tenths(mark.x)}:${tenths(mark.y)}`).join(' '));
    }

    function select(event) {
        const box = plot.over.getBoundingClientRect();
        const x = event.clientX - box.left;
        const y = event.clientY - box.top;
        let nearest = null;
        let nearestDistance = HIT_RADIUS;
        for (const mark of marks) {
            const distance = Math.hypot(mark.x - x, mark.y - y);
            if (distance <= nearestDistance) {
                nearest = mark;
                nearestDistance = distance;
            }
        }
        if (nearest) onSelect(nearest.id);
    }

    return {setCalls};
}

function themeColors() {
    return {
        points: CLASSES.map(style => themeToken(style.token)),
        threshold: themeToken('--pk-warning-text'),
        ...axisColors()
    };
}

/** Points only: `paths` draws no line between them. */
function pointSeries({label, size, hollow}, color) {
    return {
        label,
        stroke: color,
        paths: () => null,
        points: {show: true, size, width: hollow ? 2 : 1, stroke: color, fill: hollow ? 'transparent' : color}
    };
}

/**
 * Whole decades around the calls and the threshold. The top is the decade above the larger
 * and the bottom the decade below the smaller, so the line never sits on the plot's edge.
 */
function decades(min, max, thresholdMs) {
    const low = Math.min(Number.isFinite(min) ? min : thresholdMs, thresholdMs);
    const high = Math.max(Number.isFinite(max) ? max : thresholdMs, thresholdMs);
    return [10 ** (Math.ceil(Math.log10(low)) - 1), 10 ** (Math.floor(Math.log10(high)) + 1)];
}

/**
 * uPlot's columns: the call starts in epoch seconds, ascending, then one column per class
 * holding the durations of that class's calls and null elsewhere.
 */
function chartData(calls, thresholdMs) {
    const ordered = [...calls].sort((a, b) => instantMs(a.start) - instantMs(b.start));
    const classes = ordered.map(call => callClass(call, thresholdMs));
    const xs = ordered.map(call => instantMs(call.start) / 1000);
    const ys = CLASSES.map(({name}) => ordered.map((call, i) =>
        (classes[i] === name ? Math.max(call.durationMs, MIN_DURATION_MS) : null)));
    return {calls: ordered, classes, data: [xs, ...ys]};
}

function tenths(value) {
    return Math.round(value * 10) / 10;
}

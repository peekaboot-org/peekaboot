# Peekaboot Frontend

Static resources served from `/peekaboot/ui/`, backing four UI surfaces that share one
design system:

- **Dashboard** (`dashboard/`). The standalone app-insights page.
- **Dev toolbar** (`toolbar/`). Rendered into host-application pages by `DevToolbarFilter`
  and enhanced in place by `toolbar.js`, inside a shadow root so host-page CSS can't reach
  it and vice versa.
- **Trace-detail overlay** (`trace-detail/`). A full-screen dialog, also shadow-rooted,
  opened from the dashboard or the toolbar.
- **Error page** (`error-page/`). Rendered by `PeekabootErrorView` where Spring Boot would
  render its whitelabel page: the failing request, the exception and its stack trace. Its one
  script, `reveal.js`, opens every folded run at once; the page works without it.

No build step. Plain ES modules and CSS, served as-is. They are linted, though, and the
modules that need no DOM are tested on Node: see [Linting](#linting).

```
META-INF/peekaboot/ui/
├── assets/          tokens.css, base.css, components.css: the shared design system
│                    theme-boot.js: the dashboard's pre-paint theme stamp
│                    favicon-16/32.png, logo-mark.png, logo-mark-dark.png: the icon set
├── shared/          the modules used by two or more surfaces; see the inventory below
│                    log-entry.js: one captured log, for the Logs tab and a span's details
├── dashboard/       index.html, dashboard.css, main.js, tabs/*.js  (one per tab, plus the
│                    Insights tab's own insights-stream.js, insights-panels.js,
│                    insights-store.js, insights-chart.js and insights-markers.js,
│                    and the Health tab's own health-calls.js, health-chart.js and
│                    health-table.js, and the Systems tab's own systems-model.js)
│                    sql-studio/*.js and sql-studio.css: the SQL Studio tab's own
│                    data-source-card.js: a data source, on the Overview and SQL Studio tabs
│                    boot-recovery.js: reloads once, then says so, when main.js never loads
├── trace-detail/    trace-detail.css, trace-detail.js, tabs/*.js   (4 tabs)
│                    span-tree-link.js: the Queries and Logs tabs' link back to a span
│                    sql-studio-link.js: the Queries and Spans tabs' link to SQL Studio
│                    statement-view.js: a query's statement on both, plain text for a data store
│                    call-target-view.js: the rows of a span's call target, apart from the DOM
│                    call-type-filter.js: what each span row shows under a call-type selection
│                    span-window.js: span time windows and the scale of an async subtree
├── toolbar/         toolbar.css, toolbar.js
├── error-page/      error-page.css: the page Peekaboot renders in place of Boot's
│                    whitelabel page
│                    reveal.js: the control that opens every folded run at once
└── vendor/          uplot/: the chart library, loaded on demand (see below)
                     geist/: the bundled webfont, with both its licence files
```

The Insights tab and the Health tab's duration chart (`dashboard/tabs/health-chart.js`) chart
with [uPlot](https://github.com/leeoniya/uPlot), vendored under `vendor/uplot/` (MIT, version
pinned in `VERSION`) and the one exception to "plain ES modules". `shared/uplot.js` injects
the script and stylesheet the first time a chart has to be drawn, so a dashboard that never
opens either tab never loads it.
`shared/chart-axes.js` replaces uPlot's own time labels: they follow the dashboard's locale
and timezone, and the tick spacing is fitted to their measured width, so no two labels
overlap.

## Linting

`mvn verify` and `gradlew check` run ESLint, stylelint and html-validate over this tree on
a Node the build downloads and pins, and `node --test` over `src/test/js` on the same Node.
html-validate also checks the testing app's Thymeleaf templates
(`../peekaboot-testing-app/src/main/resources/templates`), which have no toolchain of their
own. Their inline `<script>` and `<style>` blocks are not linted. The HTML, JS and CSS fixtures
under `src/test/resources` of the testing app and the autoconfigure module go through the same
three tools. To run one by hand:

```bash
npm ci && npm run lint:js     # or lint:css, lint:html, lint:thymeleaf, test:js
```

`src/test/js` holds the tests of the modules that need no DOM (`format.js`, `markup.js`,
`url-filter.js`, `api.js`, `dashboard/tabs/health-calls.js`, SQL Studio's request, history
and CSV modules), each in a `<module>.test.mjs` that imports the served file.
`local-server.mjs` gives a test a client of a real HTTP server. ESLint reads those files
too. A module that builds or reads elements is tested in a browser, by the Playwright
classes under `peekaboot-testing-app`.

A Node test passes a locale (`'en-US'` or `'de-DE'`) to every formatter that takes one.
Node's default follows the machine, so a call without one passes on one host and fails on
the next.

Five things about the setup are deliberate and easy to undo by accident.

The tool configs sit here, beside `package.json`, not in the repo-root `config/` directory
where `checkstyle.xml` and the rest live. All three tools resolve their plugin packages
relative to their own config file, so a config in `config/` would look for them in
`config/node_modules`.

`eslint.config.mjs` lints this tree as ES modules and names the three exceptions, which a
plain `<script>` tag loads: `assets/theme-boot.js`, `dashboard/boot-recovery.js` and
`error-page/reveal.js`. Add a file that a `<script>` tag loads and it belongs in that
list; leave it out and an `import` in it lints clean and throws in the browser.

The same file refuses an assignment to `innerHTML` or `outerHTML` and a call to
`insertAdjacentHTML`. Backend data reaches the page as text nodes only, through `el()` in
`shared/dom.js`, and one parsed string would undo that. A container is emptied with
`replaceChildren()`. No disable comment lifts the rule anywhere in the tree.

`js-defined-css-tokens.json` registers the custom properties that JavaScript sets and CSS reads:
`--pk-gantt-depth` (`trace-detail/tabs/spans.js`), `--pk-plan-depth` and `--pk-plan-deepest`
(`dashboard/sql-studio/plan-view.js`). stylelint cannot see a `setProperty` call, so the rules
using them report as unknown without it. Any new token on that side of the contract goes in the
same file.

`.npmrc` sets `ignore-scripts=true`, so `npm ci` runs no dependency's install script. The
lockfile holds one, `unrs-resolver`'s postinstall, a fallback for platforms whose prebuilt
binding is missing; the binding installs as a normal optional dependency here. `package.json`
denies it by name as well, which keeps npm from warning about it if the `.npmrc` line goes.

## The three shared layers

`assets/` holds three stylesheets, each with a distinct job, loaded in this order by every
surface:

1. **`tokens.css`**. Custom properties only. Every colour, space, radius and type size the
   other sheets use resolves through a `--pk-*` token, which is what keeps a literal from
   settling into a component rule. Light palette on `:root`, dark under
   `[data-theme="dark"]`.
2. **`base.css`**. The reset (`box-sizing`), bare element defaults (`body`, `mark`), the one
   `:focus-visible` ring, and the two classes the dev toolbar needs before it can load
   `components.css`: `.pk-unbutton` (a `<button>` with its chrome reset away) and
   `.pk-logo-mark` (the Peekaboot mark with its dark-theme swap). The toolbar inlines only
   `tokens.css`, `base.css` and `toolbar.css` (see `ToolbarShell`), so anything its
   server-rendered markup depends on before `toolbar.js` runs has to live in one of those.
3. **`components.css`**. The `.pk-*` primitives (badge, coloured duration, stat line, label,
   icon button, group, kv row, meter, button, copy control, table with its card and stripe
   modifiers, tab strip, icon link, placeholder note with its centred empty-state form,
   loading block and spinner, pager, callout, text area, folded stack trace) every surface's
   own CSS builds on. A surface stylesheet (`dashboard.css`, `toolbar.css`,
   `trace-detail.css`, `error-page.css`) only adds surface-specific chrome, never a second
   copy of a primitive. A variant one surface needs becomes a modifier here
   (`.pk-table--kv`, the overlay's key/value table); a surface element that only sizes or
   spaces a primitive carries its own class beside the primitive's (`.pk-note
   .pk-insight-empty`).

### The doubled-selector mechanism

`tokens.css` and `base.css` each declare their rules twice, which is what lets one file
serve every DOM context a surface renders into:

```css
:root, :host { --pk-bg: #ffffff; /* ... */ }
[data-theme="dark"], :host([data-theme="dark"]) { --pk-bg: #0d1117; /* ... */ }
```

`:root` matches Peekaboot's own documents, the dashboard and the error page. `:host` matches
the shadow root of an element these same `<link>` tags are loaded into. The identical file
works unmodified whether it is linked into `dashboard/index.html`'s `<head>` or into the
toolbar's or overlay's shadow root. No surface-specific variant, no build step to generate
one.

The type scale is the one place the two deliberately differ. `:root` keeps it in `rem`, so
Peekaboot's own pages follow a reader's root-size preference; a `:host`-only block below
pins the same sizes in `px`, because `rem` resolves against the *host document's* root font
size and the toolbar and overlay live in pages Peekaboot does not own. A host with the common
`html { font-size: 62.5% }` reset would render the bar at 7.5px. The two blocks move
together: change `--pk-text-*` in one and change it in the other, or the embedded surfaces
drift away from the dashboard.

### Two token pairs the file does not explain

| Token | What it paints |
|---|---|
| `--pk-mark-bg` / `--pk-on-mark` | The search highlight's fill and its ink (`base.css`'s `mark`). It needs both. With one missing the highlight is unreadable, not merely off-theme. |
| `--pk-danger-tint` | The error banner's, the tab failure note's and the failed-task block's wash: each theme's own `--pk-danger` at 4% alpha. |
| `--pk-select-wash` | The drag selection on an Insights chart (`dashboard.css`'s `.pk-insight-chart .u-select`): a dark wash in the light theme, a light one in the dark theme. The one token here whose rule carries no literal fallback. Without the token the selection keeps its two edges. |

Every rule reading one of them repeats the light-theme literal as its `var()` fallback:
`base.css`'s `mark`, `dashboard.css`'s `.pk-error-banner` and `.pk-task__exception`. A token
that goes missing then costs the dark palette for that rule and nothing else, rather than
leaving the element with no fill or no ink.

`components.css` holds the same policy for `--pk-pink` (the data store span colour), and
`trace-detail.css` for the six `--pk-sql-*` and `--pk-on-primary-wash` (the span-filter chip's
hover wash). `ThemeTokenIT` strips all of them from a served `tokens.css` and checks
that every rule still paints.

## The bundled webfont

The UI renders in [Geist and Geist Mono](https://github.com/vercel/geist-font), vendored
under `vendor/geist/` and served from the jar. Never a CDN and never Google Fonts: a dev
tool has no business making a host application's pages call a third party.

Both are the variable woff2 faces from the upstream release, shipped whole rather than
subset, so one file per family covers every weight the UI asks for. `VERSION` records the
upstream version, the release it came from and the date. The files are renamed only because
the upstream names carry square brackets (`Geist[wght].woff2`), illegal unencoded in a URL.

Upstream ships italic faces too; bundling neither is a payload decision, so the two rules
asking for italic get synthetic oblique. Both upstream licence files travel with the fonts
(`OFL.txt`, `LICENSE.txt`) and the root `NOTICE` points at them.

`tokens.css` declares the faces and puts them at the front of `--pk-font` and
`--pk-font-mono`, keeping the system stacks behind them. The dashboard's rules use
`font-display: optional`, the only value with a no-layout-shift guarantee, which costs
nothing there because `index.html` preloads both. No `size-adjust`: no shipping Safari has it.

### Why the shadow surfaces need JavaScript for this

An `@font-face` rule in `tokens.css` styles the dashboard and nothing else. CSS scopes font
family names to the tree that declares them, with upward fallback only: a rule declared
inside a shadow root is ignored. The toolbar and the overlay are shadow-rooted and Peekaboot
adds no document-level CSS to a host page, so both would go on rendering in its system font.

`shared/fonts.js` registers the same two faces with `document.fonts.add(new FontFace(...))`
instead, adding no rule to the host page's cascade, which is the isolation both surfaces
promise. `toolbar.js` calls it while enhancing the bar, `trace-detail.js` as it opens.

The call is idempotent and skips a document that already declares the faces: the dashboard,
where `main.js` imports the overlay statically. A missing or blocked file is caught and
warned about, not left to surface as the host page's own error. `BundledFontIT` asserts all
three surfaces separately, because this is the regression that looks like nothing at all.

Those two faces use `display: 'swap'`, not the `optional` the dashboard uses. They are added
only after the host page has loaded, and `optional` licences the browser never to paint a
face that missed its block period, which is what happened before the split: the face loaded
and the bar kept the host's font. A swap's repaint stays inside Peekaboot's fixed surfaces.

### What a host page's CSP needs

Fonts are governed by `font-src`, never `style-src`. The files are same-origin, so a host
setting `default-src 'self'` needs nothing extra, and one that names `font-src` explicitly
has to include `'self'`. No `data:` URIs are involved, so no host has to widen its policy
to take them.

The woff2 files are also the one thing under `/peekaboot/ui/**` that does not revalidate.
`PeekabootWebConfig` serves the two of them `max-age=31536000, immutable`, named one by one:
the toolbar rides on every page of the host application, and the upstream version in the file
name is what makes `immutable` honest, since an upgrade changes the URL, not the bytes.

## The icon set

`assets/` holds the icon set, every file derived from one piece of source artwork: the
simplified Peekaboot mark (green hexagon, slate magnifier, green bars). The detailed logo is
deliberately *not* used. Below roughly 96px its interior detail (list rows, line chart,
gloss) turns to noise, and the two places the UI shows a logo are 26px and 18px.

| File | Used by |
|---|---|
| `favicon-16.png`, `favicon-32.png` | `<link rel="icon">` in `dashboard/index.html`. |
| `logo-mark.png` (96px) | `.pk-header__logo` and the toolbar's dashboard link, light theme. |
| `logo-mark-dark.png` (96px) | The same two, dark theme. |

There are two variants because the mark is two-tone. Its slate magnifier (`#263238`)
measures 13.2:1 on white and 1.4:1 on the dark theme's `--pk-bg`, where it disappears, so
`logo-mark-dark.png` is the same artwork with that slate recoloured to a light neutral.
One class, `.pk-logo-mark` in `base.css`, paints it on both surfaces and swaps it with a
doubled-selector `background-image` override, no JavaScript:

```css
.pk-logo-mark { flex: none; background: url('logo-mark.png') center / contain no-repeat; }
[data-theme="dark"] .pk-logo-mark, :host([data-theme="dark"]) .pk-logo-mark { background-image: url('logo-mark-dark.png'); }
```

The `url()` resolves against `base.css`'s own URL, which is why it works from inside a
shadow root without knowing `basePath`, and `ToolbarShell` rewrites it to the served path
when it inlines the sheet. The dashboard header sizes it (`.pk-header__logo`). As a link, the
toolbar's and the error page's dashboard link, `base.css` sizes it (`a.pk-logo-mark`) and gives
it the border forced-colors modes need, since they drop background images.

To regenerate from new source artwork (the masters live outside this repo, alongside it in
`peekaboot-org/assets/`), crop to the bounding box, centre it in a square with ~6% padding,
and resample with Lanczos. The anti-aliasing lives in the alpha channel with full-strength
RGB underneath. A fuzzy colour replacement therefore recolours cleanly, without fringing.

```sh
magick peekaboot-logo-favicon.png -crop 909x1015+173+105 +repage \
       -background none -gravity center -extent 1076x1076 master.png
magick master.png -background none -filter Lanczos -resize 32x32 -strip favicon-32.png
magick master.png -fuzz 20% -fill '#e6edf3' -opaque '#263238' master-dark.png   # dark variant
```

## `shared/` module inventory

| Module | Exports |
|---|---|
| `api.js` | `createClient({basePath})`, a fetch wrapper; a per-path generation counter makes an overtaken request resolve to `null`, whether it answered, failed or sent a body that does not parse, instead of racing a newer one or reporting an error over it. `get(path, {params, headers, dedupeKey})` reads; `post(path, body, {headers})` sends JSON and always gets its own answer, since a later post never replaces an earlier one. A failed answer rejects with an `Error` that carries the HTTP `status` and the body as `problem`, null when it is no JSON. `BASE_PATH`, the default `basePath`, read off this module's own URL (`<context-path>/peekaboot`), so the dashboard and the overlay it opens follow a `server.servlet.context-path` without being told; the toolbar gets the same value from the server in its data blob. |
| `call-type-legend.js` | `callTypeLegend(types, label)`, `callTypeIcon(type, system)`, `showPressed(legend, selected)`, `pressedTypeOf(event)`, `toggled(selected, id)`. The call types as one row of toggle chips, the key to the Spans tab's icons and colours and its filter, and the call-type filter of the Traces list. `callTypeIcon` is a type's icon, titled with the type and the system (`SQL · PostgreSQL`). The caller keeps the selection and hands it back to `showPressed` after each change. |
| `call-type-param.js` | `parseTypes(param, presentIds)`, `formatTypes(selected)`. A call-type selection read from and written to a link: the Spans tab's `type` parameter and the Traces list's `calls`. Written in legend order, whatever order the chips were pressed in. |
| `call-types.js` | `CALL_TYPES`, `callTypeOf(span)`, `isDataStoreCall(span)`, `cssClass(id)`. The seven call types the backend gives every span, in legend order, each with its label and icon shapes. `callTypeOf` reads an unknown or missing value as app code. `cssClass` names a type's `pk-gantt-type--*` class. Free of the DOM, so the Spans tab, its filter, the Traces list and the Node tests share one list. |
| `chart-colors.js` | `LIGHT_FALLBACKS`, `themeToken(name)`, `axisColors()`, `withAlpha(hex, alpha, fallback)`. A design token read from the live document styles, so a chart follows the active theme, with the light value as the fallback when `tokens.css` has not applied. `axisColors()` is the `{axis, grid, font}` every chart's axes take. `SharedModuleIT` pins the fallbacks to `tokens.css`. |
| `chart-axes.js` | `timeLabels`, `fittedTickSpace`, `zonedDate`, `timeAxis(colors, dateOptions)`, `valueAxis(scale, side, colors, format)`. The x axis of a time chart: labels in the dashboard's locale and time zone, tick spacing fitted to their measured width. `valueAxis` is the y axis beside it, in the same styling, labelled by `format(value)`. `colors` is `{axis, grid, font}`; `dateOptions()` returns `{locale, timeZone}`. |
| `components.js` | `badge(text, variant, {title})`, `kvRow`, `disclosure`, `group`, `meter`, `groupList`, `tabStrip`, `table`, `tableHead(columns)`, `cell`, `textCell`, `emptyState`, `loadingBlock`, `loadMoreFooter`, `iconLink`, `countSummary`, `pager`, `cardTable`. The JS builders behind the `.pk-*` primitives, every one a detached element. `disclosure(toggle, region, {expanded})` makes a button open and close a region (`aria-controls`, `aria-expanded`, `hidden`) and returns `{setExpanded, isExpanded}`; `group` is built on it and takes `meta`, an array of elements placed ahead of the count inside `.pk-group__meta` (`meters.js`'s type badge and unit). `groupList(container, groups, {key, header, items, revision})` updates by key (see `keyed.js`): a group that stays keeps its header button, its open state and its list element, so a refresh neither closes a group nor takes focus off its header. `revision` is a string for what the rendering depends on besides the data (query, locale, time zone). `tabStrip`'s `panel` option wires a runtime-built strip to its tabpanel (`aria-controls`, `aria-labelledby`), and the strip calls `onSelect(id, {keyboard})` with `keyboard` true for an Arrow, Home or End move. `textCell(text, className)` titles the cell with its full text, for a column that truncates. `iconLink(href, {label, icon})` is the icon-only link with a real accessible name (see the a11y rules below). `countSummary([[label, n], ...], locale)` is the row of muted count badges above the Loggers and Scheduled Tasks groups. `loadMoreFooter({more, shown, button}, {olderExist, canLoadMore, text, lastItemToFocus})` is the "Showing the N newest ..." footer under the paged Traces and Health lists: it shows `more` while older entries exist, hides the button at the end of depth, and hands focus to `lastItemToFocus()` when the pressed button goes away. `pager(onStep)` is Previous and Next around "Page 1 of 3" for a list the browser holds whole (the Lifecycle tab, SQL Studio's result): `show(page, totalPages, locale)` brings it in line, and a button that goes dead when pressed hands the focus to the other. `cardTable(target, columns, items, {key, row, revision})` shows the `.pk-table--card` table of the Flyway, Liquibase and Lifecycle tabs. It builds the table once and updates its rows by key. |
| `copyable.js` | `copyableId`, `copyableText`, `bindCopyables`. The click-to-copy trace/span id control, and `copyableText(textSource, {label})`, a copy button whose text comes from a callback at click time (the SQL view's copy), both detached elements under one delegated click listener per root (document or shadow root). `bindCopyables(root)` also gives the root its one `role="status"` region, outside every button, which announces a copy's result. |
| `dom.js` | `el(tag, {className, text, title, attrs}, ...children)`, `button(props, ...children)`, `pressedToggle(props, onChange)`, `highlighted(text, query)`, `svgIcon(shapes, {size, strokeWidth, className})`, `setDataAttribute(element, key, value)`. The element builder every surface renders with: text and children become nodes, never parsed markup, so a builder call can carry backend data without escaping it. No `innerHTML` site is left, and ESLint refuses a new one (see *Linting*). `pressedToggle` is the one on/off button: `aria-pressed` starts false, flips on every click and is handed to `onChange` (the log reveal control, the SQL view's Formatted and Substitute toggles). `highlighted` returns a text as child nodes, every match of the query in a `<mark>`. `svgIcon` draws a decorative line icon from `[[tag, attributes], ...]` in the surrounding text colour. `setDataAttribute` writes `element.dataset[key]` only when the value differs, for a caller that runs on every chart draw. |
| `filtered-group-tab.js` | `filteredGroupTab(container, {inputId, listId, select, filterGroup, key, header, items, extraTop, emptyMessage, noMatchMessage, filterState, afterRender, fetchData, loadingMessage, fetchErrorMessage})`. The shell of a dashboard tab that shows a list of collapsible groups (the instance's state, the filter input wired once, URL reconciliation, the groups updated by key, empty states); `loggers.js`, `meters.js` and `scheduled-tasks.js` (no `inputId`, so no filter) are built on it and supply only what differs. The call is one tab instance over `container`, the tab's panel, and returns `{show, update, hide, refresh()}`, so a tab's `create` can return it as it is. `refresh()` writes the filter to the URL and renders again, for a control the tab wires itself (`loggers.js`'s checkbox). `filterState(input)` returns the filter's URL state (see `url-filter.js`) for a tab that keeps more in the URL than one `q`; the default is `textFilterState`. `fetchData(context)` is the hook for a tab whose data comes from its own endpoint instead of the shared payload (`meters.js`); it runs on `self-fetching-tab.js`'s contract, with loading and error states handled by the shell. `propertyGroupTab(container, {inputId, listId, unmaskSlotId, select, extraTop, emptyMessage})` is its property-list case and returns `{show, update, hide}`: the backend's `{name, properties}` groups of `{key, value}` rows matched on either, plus the "Show secrets" control; `config.js` and `environment.js` are the two callers. |
| `fonts.js` | `registerBundledFonts(basePath)`. Adds the bundled Geist faces to the document a shadow-rooted surface renders into, which an `@font-face` rule cannot reach. Idempotent, and a no-op on the dashboard, which declares them in `tokens.css`. See *The bundled webfont* above. |
| `format.js` | `formatDurationMs(ms, {locale})`, `formatTimelineTicks(totalMs, {locale})`, `formatLongDuration`, `formatInterval`, `formatBytes(bytes, {locale})`, `formatHosts`, `formatDateTime`, `formatTimeOfDay`, `formatDateTimeWith(value, options, display)` (the two above are it with a fixed option set; a caller with its own set passes the whole set, never a delta), `instantMs` (a backend `Instant`'s ISO-8601 string as epoch millis, cut at the millisecond in every engine, which every date string the formatters take goes through), `formatNumber(n, {locale, decimals})`, `formatCount(n, singular, {plural, locale})`, `formatPlainValue`, `formatMetricValue(value, unit, {locale})`, `formatMeasurementValue(value, baseUnit, {locale})` (one statistic of a meter: bytes as a size, seconds as `µs`, `ms` or `s` with the sign kept, anything else as a number), `formatTileValue`, `shortTarget` (a dotted Java name cut to its last two segments, `Class.method`, wherever a target is shown), `byKey` (the code-point entry order the overlay sorts headers, parameters and span tags by), and `METRIC_UNITS`/`TILE_FORMATS`, the wire words of the backend's `Unit` and `TileFormat` enums (pinned by `SharedModuleIT`, as is `insights-chart.js`'s `CHART_TYPES`). Every count is grouped in the `locale` a caller passes (the dashboard's setting), or in the browser's own when it is undefined. A duration and a size each sit on one unit ladder (`ms`, `s`, `m`, `h`, `d` and `B` to `TB`) and take the smallest unit in which the rounded figure stays below one of the next, so 999.6 ms is `1.00s`, never `1000ms`. The figure takes the decimal mark of `locale` and is not grouped. |
| `http-status.js` | `statusLabel` (`404` → `"404 Not Found"`), `statusVariant` (the badge tier per response family). |
| `jump.js` | `jumpTo(target)`. Scrolls to a row, moves the focus onto it and marks it with the temporary `.pk-jump-flash` highlight. The trace overlay's cross-links and the findings of a query plan in SQL Studio land through it. |
| `keyed.js` | `keyedChildren(parent, items, {key, build, signature, update})`, `renderIfChanged(element, signature, fill)`. What lets a refresh leave alone what did not change. `keyedChildren` brings a parent's children in line with a list, one child per item: an unchanged child is not touched, a changed one goes to `update` or is replaced by a new build, and a kept child moves only when the items' own order changed. Items that share a key are told apart by their order. `renderIfChanged` fills an element only when its signature changed. Both move focus to the node at the same position when the focused node had to be replaced. Key and signature are kept in a `WeakMap`, never in an attribute. `groupList`, `cardTable`, the Overview tab's datasource cards and the trace list are built on it. |
| `log-entry.js` | `logEntry(log, dateOptions, spanCell)`, `stackTraceParts(folded)`. One captured log and a folded stack trace with its reveal control, as the overlay's Logs tab and a span's panels in the Spans tab both show them. |
| `markup.js` | `highlightParts(text, query)`. A text split at every match of a literal, case-folded query, as `[{text, match}]`. It needs no DOM; `dom.js`'s `highlighted` turns the parts into nodes. |
| `uplot.js` | `ensureUplot()`, `chartWidth(width)`. `ensureUplot()` resolves once the vendored uPlot is on the page, injecting its script and stylesheet on the first call and retrying after a failed load. `chartWidth` is the width a chart is drawn at in a mount that wide, never under 200 px. |
| `unmask-control.js` | `renderUnmaskControl(slot, context)`, the Environment/Config "Show secrets" toggle. Renders nothing into an empty slot unless `context.features.unmaskingEnabled` is true; the frontend does not decide what is sensitive, only whether the reveal control can work at all. |
| `root-actions.js` | `ROOT_ACTION_TYPES`, `rootActionIcon`, `rootActionLabel`. The icon and label map for a trace's root action type (HTTP request, scheduled job, and so on). |
| `self-fetching-tab.js` | `selfFetchingTab({fetch, loading, renderResult, renderError})`. The shell of a dashboard tab whose data comes from its own endpoint instead of the shared payload. `load(container, context)` remembers both, fetches and returns a promise that resolves once the answer is rendered; a tab calls it from `show` and `update`. `stop()` is what the tab's `hide` calls: an answer or a failure still in flight then renders nothing, and `refetch()` does nothing until the next `load`. A `null` from `api.js` renders nothing. A rejection, or a result `renderResult` throws on, goes to `renderError`. `traces.js`, `lifecycle.js`, the Overview tab's tile row and `filteredGroupTab`'s `fetchData` path are built on it. Also exposes `refetch()` for a control the tab wires itself, and the latest load's `container()`/`context()`. |
| `severity.js` | `durationSeverity(ms, features)`, `querySeverity(ms, features)`, `issueSeverity(issues)`, `DURATION_ISSUE_TYPES`, `coloursDuration(issue)`, `severityClass(severity)`, `ISSUE_SEVERITIES`, `LOG_LEVELS`, `logLevelVariant(level)`, `healthSeverity(status)`, `taskStatusVariant(status)`, `migrationStateVariant(state)`, `MIGRATION_STATES`, `changeSetExecTypeVariant(execType)`, `CHANGE_SET_EXEC_TYPES`, `idleLevelVariant(level)`, `IDLE_LEVELS`, `findingSeverityVariant(severity)`, `FINDING_SEVERITIES`. `issueSeverity` reads only the issues `coloursDuration` accepts; `DURATION_ISSUE_TYPES` is the set. The one place a duration, a span's issues, a log level, a health status, a scheduled task's outcome, a migration's state, a Liquibase change set's exec type, a connection pool's idle level or a plan finding's severity is turned into a colour; `severityClass` names the `components.css` class (`.pk-duration--slow`, `--very-slow`) every surface colours a duration with. See *Thresholds and the SLOW badge* below. |
| `sql.js` | `tokenize(sql)`, `renderSql(tokens)`, `substitute(tokens, literals)`, `placeholderCount(tokens)`, `textOf(tokens)`. The trace overlay's SQL tokenizer: keywords, strings, quoted identifiers, numbers, comments, `?` placeholders, operators and punctuation, lossless so the tokens always join back to the captured text. Display only; a dialect construct it misreads costs a colour, never a value. `renderSql` wraps highlighted tokens in `.pk-sql__<type>` spans and leaves identifiers and whitespace as text. |
| `sql-view.js` | `sqlView(statement, {locale, action})`. A captured `SqlStatement` as the trace overlay shows it, used by the Spans tab's query panel and the Queries tab alike: the highlighted SQL in a `.pk-code-block`, a Formatted toggle when `statement.formatted` is set, a Substitute parameters toggle when there is exactly one parameter set and it fits the placeholders of the SQL shown, a `copyableText` control for exactly that SQL, the caller's own `action` element after it, and one numbered list per parameter set, followed by a `.pk-sql__params-omitted` note where the backend capped the batch. Toggles start off, and their state lives as long as the element, which the overlay keeps across a tab switch. |
| `shadow-styles.js` | `attachSharedStyles(shadowRoot, hostElement, basePath, ownSheetHref)`. Links the shared sheets (plus the surface's own) into a shadow root; see below. `SHARED_SHEETS`, that list, which `InlinedStylesheets.SHARED_SHEETS` mirrors for the toolbar and the error page (`SharedModuleIT` pins the two). |
| `storage.js` | `readSetting`, `writeSetting`. Guarded `localStorage` access for per-browser settings; a blocked store reads as `null` and writes are dropped instead of throwing during module evaluation. `readLocaleSetting()`, the stored `LOCALE_STORAGE_KEY` tag kept only if `Intl.NumberFormat.supportedLocalesOf` accepts it, else `undefined`, which `Intl` reads as the browser's own locale. The one place the dashboard's locale setting is validated; the toolbar and the overlay it opens read it too. |
| `theme.js` | `resolveTheme`, `applyTheme`, `storeTheme`, `watchTheme`, `bindTheme(target, onChange)` (resolve, apply and watch in one call, the way every surface starts; returns the unsubscribe). |
| `trace-spans.js` | `traceSpans(trace)`, `spansOf(root)`, `topLevelSpans(trace)`, `findSpan(trace, spanId)`. Walks a served trace's spans, depth first: the root's tree, or for a trace whose root has not arrived, each subtree that has. Free of the DOM, so the trace overlay's tabs and SQL Studio share it and the Node tests import it. |
| `trace-stats.js` | `traceStatParts(summary, {features, locale})`. A trace's stat line, read off the summary's `counts` (span count, query count with total query time, one command count per other data store such as Redis or MongoDB, log count, then error and warning badges) as detached elements; the Traces tab's rows and the dev toolbar's bar both render it, so neither can drift in wording, order or colouring. `durationStat(lead, ms, severity, {locale})`, the `.pk-stat` element behind it, is also the toolbar's own trace-duration stat. `truncatedBadge()`, the one wording for a trace that hit the max-spans cap, shown by the Traces tab and the overlay header. `slowBadge()`, the SLOW pill beside it, which the Queries tab shows for a slow query too. `isSlowTrace(summary)`, whether the summary's `reasons` carry a `SLOW` reason, which the Traces tab, the overlay header and the toolbar all read. |
| `url-state.js` | `parseAppHash`, `buildAppHash`, `pushAppHash`, `replaceAppHash`. The `#<tab>[/<detail>[/<subview>]][?<query>]` hash routing format; structural segments (tab, detail) push a history entry, subview and params replace it, and so does a keyboard move along the tab strip. |
| `url-filter.js` | `urlState({keys, read, apply, params})` returns `{reconcile(context), save(context)}` and is the one place that decides whether the URL or a tab's current state wins. `read(urlParams)` is the state the params name with every default filled in, `apply(state)` sets the tab's state and controls, `params()` is the current state as URL params with every default left out. `reconcile` lets the URL win when it names one of `keys` or the render is URL-authoritative, and then rewrites it from the state that took effect. On a bare URL of a programmatic render the state wins and is written back. `save` writes the state to the URL, for a control that just changed it. `textFilterState(input)` is the one-input, one-`q` case and `filteredGroupTab`'s default (`config.js`, `environment.js`, `meters.js`). `loggers.js` (q and the checkbox), `traces.js` (bucket, type, op, excluded and the linked filter), `insights.js` (level, percentiles, restarts, panels) and `lifecycle.js` (page) each describe their own. |
| `linked-filter.js` | `linkedFilterFromParams(params)` gives the linked filter a hash names (`system`, `failedSystem`, `consumedFrom`, `failedConsumedFrom`, `run`, `route`, `outcome`, empty values dropped, `outcome` only as `ERROR`); `linkedFilterText(filter, {locale, timeZone})` is the chip text. `traces.js` keeps the filter beside its own, shows it as one chip and clears it as a whole. |

## URL state (deep links)

Every dashboard view is addressable: `#<tab>[/<detail>[/<subview>]][?<params>]`
(`shared/url-state.js`). Structural segments (tab, detail) push a history entry. Subview
and params are written with `replaceState`, so a filter keystroke or an overlay tab switch
never adds a Back stop. A move along the tab strip with Arrow, Home or End replaces the
entry too, so a walk past five tabs is not five Back stops. Closing the trace overlay
pushes a bare `#traces`, so Back reopens the trace and a reload does not. Opening a URL
restores the state below; changing that state rewrites the URL in place.
`shared/url-filter.js` holds the "URL vs. current state" direction rule every tab applies:
a tab-strip click's own bare hash push must not clear a filter, a hand-edited bare hash
must.

| View | URL params | Restored / written state |
|---|---|---|
| `#overview` | none | No view state of its own. |
| `#insights` | `level`, `percentiles`, `restarts`, `panels` | The global aggregation level, a configured level index; the first level is the default and stays out of the URL. The Percentiles checkbox (`percentiles=1` only while on) and the Restarts checkbox (`restarts=0` only while off). Per-panel level overrides (`panels=<id>:<level>,…`), only for panels pinned off the global level. |
| `#lifecycle` | `page` | The pager's 1-based page. Page one stays out of the URL; an out-of-range value clamps to the last page and the URL is corrected. |
| `#traces` | `bucket`, `type`, `op` | Bucket (`all`/`errors`/`slow`), comma-separated root action types, root operation. |
| `#traces` | `system`, `failedSystem`, `consumedFrom`, `failedConsumedFrom`, `run`, `route`, `outcome` | The linked filter a Systems tab number opens: the `/api/traces` parameters of the same names, shown as one removable chip. `outcome` is only `ERROR`. |
| `#systems` | `run`, `window` | The run to show, an ISO instant from the run picker, left out for the running app's; the counter window (`15m`, `24h`, `run`), `15m` left out. A value the API would refuse falls back to the default. |
| `#traces/<traceId>` | none | Opens the trace overlay on its Spans tab. |
| `#traces/<traceId>/<subview>` | The overlay tab's own filters | `request`/`spans`/`queries`/`logs`; the Spans tab carries `root` and `span`, the Logs tab `q`, `level`, `span`. |
| `#meters` | `q` | The text filter. |
| `#sql-studio` | `trace`, `span` | The query of that span goes into the editor, read from the trace, and nothing runs. The tab uses the link up: it rewrites the URL to `#sql-studio` at once, so a refresh or a reload leaves the editor alone. A statement never goes into a URL, where a proxy or the browser history would keep it. The last 20 run are in `sessionStorage`. |
| `#environment` | `q` | The text filter. |
| `#flyway` | none | No filter. |
| `#liquibase` | none | No filter. |
| `#loggers` | `q`, `configured` | The text filter and the configured-only checkbox (`configured=1`). |
| `#config` | `q` | The text filter. |
| `#scheduled-tasks` | none | No filter. Group expansion is deliberately not URL state, on any tab. |

Theme, locale and timezone are per-browser settings (`localStorage` keys `peekaboot-theme`,
`peekaboot-locale` and `peekaboot-use-server-tz`), never URL state. A
shared link must not impose the sender's display preferences on the reader. An invalid
param value (unknown bucket, root action type, level, log level, page, checkbox flag or
panel override) falls back to its default instead of reaching the backend or filtering
invisibly, and the URL is rewritten to the state that restored. A lower-case `type` is
folded the way the backend folds it. A tab this instance does not have (`#traces` with
tracing off, `#flyway` without migrations, `#liquibase` without change sets) falls back to
`#overview` the same way, rather than landing on an empty panel. `#traces` with tracing on
but no span source (`features.tracingSpansPossible` false) stays, and shows why no trace can
appear instead of a list.

### Switching tabs in the trace overlay

All overlay tabs scroll in one element. A tab opens at its top the first time. `trace-detail.js`
keeps the nodes and the scroll position of a tab the reader leaves, so the tab comes back with its
panels open and where it was. A tab left with a filter (`narrowedBy` in `TABS`) is rendered anew
instead, unfiltered and at its top.

### Cross-links in the trace overlay

A log row and each Queries entry link back to their span's row in the Spans tab tree
(`trace-detail.js`'s `goToSpan`), through the one control `span-tree-link.js` builds. The Logs tab's span-name button is a second, in-tab link,
filtering the log list to a span. A jump switches the overlay tab the way the strip would
(`replaceState`, params reset), opens any collapsed subtree hiding the target, scrolls to it,
moves keyboard focus onto it and marks it with the temporary `.pk-jump-flash` highlight. The
anchors are `data-span-id` on the gantt rows and on `.pk-query-item` (`QueryInfo.spanId`).
A `#traces/<traceId>/spans?span=<spanId>` link lands the same way when the overlay opens, and
keeps the param in the URL. It does nothing for a span the tab does not hold (a `root` scope
excludes the rest of the trace) or on another overlay tab.

With `features.sqlStudio` on, every SQL statement in the Queries and Spans tabs has an "Open in SQL
Studio" link (`sql-studio-link.js`) that names the trace and the span. It opens in a new tab from
an application page. `dashboard/sql-studio/statement-from-trace.js` puts the bind values into the
statement, only where every supported database reads it the same way, and leaves the `?` where a
value is masked, cut or in any other way uncertain. That includes every `?` in an `ORDER BY`,
`GROUP BY` or `DISTINCT ON`, where a number can name a column, a time with a zone, which only H2
is known to keep, and a time bound with a `Calendar` of another zone, except on H2, MySQL and MariaDB.
On MySQL, on MariaDB and on a database Peekaboot cannot name it also includes every other time, unless
the server says of the data source that its driver keeps the JVM's clock (`keepsJvmClock`). An editor
that holds another statement keeps it until the reader presses "Replace".

The tab selects the data source the span's call target names. Where the span names none, as on every
trace of an earlier run, `capturedStatement` asks `GET /api/sql-studio/data-sources/match` for the
server's match among this run's data sources. On an earlier run's match the note says so, and no time
is filled in on MySQL, MariaDB or a database Peekaboot cannot name, since `keepsJvmClock` describes this
run's driver.

A span's row carries its own query and logs as two more panels, not cross-links: a "1 query"
button opens the statement (`statement-view.js`) and its row count, an "N logs" button opens
that span's own logs as the Logs tab renders them (`log-entry.js`). Both open in place, beside the
attributes panel the span's name/track opens (`trace-detail/tabs/spans.js`). Each panel is
built the first time it opens.

## Thresholds and the SLOW badge

Every number the frontend colours a duration by comes from the backend, once, over
`GET /peekaboot/api/features` (the `Features` record). Three of them: `slowSpanThresholdMs`
and `verySlowSpanThresholdMs` (`peekaboot.tracing.*`, what `IssueDetector` raises SLOW
and VERY_SLOW at) and `slowQueryThresholdMs` (SLOW_QUERY). The dashboard hands its `features` to every tab and to the overlay
it opens (`openTraceDetail(traceId, {locale, timeZone, features})`). The dev toolbar never
fetches `/api/features`; its data blob carries the three span and query thresholds as
`features` under the same names (`ToolbarDataProvider`), with the mask literal, and the bar
hands them to the overlay it opens. The frontend keeps no copy of either.
The Health tab's slow threshold is no backend value: the reader picks 500 ms, 1 s or 5 s in the
tab itself.

The dashboard asks for the features as the first step of every refresh until they have
answered. Until then it loads no payload and honours no hash, and a failed try raises the
`Failed to load data` banner. The first answer replays the hash, so a deep link to a tab or
a trace survives a failed first try.

A module reads a feature key as `features.<key>` (or `features?.<key>`), off an object of
that name. That is the shape `SharedModuleIT` scans the served sources for to hold every key
against the `Features` record, so a key renamed on either side fails there. A key read
through a destructuring or off an object of another name escapes the scan.

Every comparison is at-or-above (`>=`), on both sides of the wire. `IssueDetector` raises
SLOW/VERY_SLOW at `selfMs >= threshold` and SLOW_QUERY at `duration >= threshold`, and
`durationSeverity()`/`querySeverity()` colour with the same comparison. A span with 100 ms of
self time is already SLOW at the default thresholds, a 50 ms query already slow. Where a
span's own issues are in hand, `issueSeverity(span.issues)` reads the backend's verdict, each
issue's `severity`, and colours the gantt duration cells. It reads only SLOW, VERY_SLOW and
SLOW_QUERY (`DURATION_ISSUE_TYPES`, `coloursDuration(issue)`), so a REPEATED_QUERY, which
counts queries, a CLIENT_ERROR, which carries a status, and a CONNECTION_HELD, whose
milliseconds are idle time, leave the cell alone. Every other type, one the frontend has never
heard of included, gets a badge on its row. A gantt cell shows the span's whole duration and is
coloured by the backend's issues, which judge self time for SLOW/VERY_SLOW and the whole
duration for SLOW_QUERY, so a parent that only waited stays uncoloured.
`durationSeverity()` re-derives a severity only for durations no issue describes, meaning a
trace's total query time. The overlay header, the dev toolbar and the Traces tab read the
`SLOW` reason in `summary.reasons`, which follows `peekaboot.tracing.slow-trace-threshold` (1 s by
default) with background work left out. On a whole trace that is the rule the Slow bucket
admits by; an async row is judged on its own subtree's window, while its buckets are the
trace's. A slow
span inside a quick request shows as that span's own SLOW or VERY_SLOW issue in the Spans tab.
A Flyway migration's execution time is not coloured at all: the span
thresholds describe request spans, and a migration that takes seconds is doing its job. The
Queries tab's per-query SLOW pill uses `querySeverity()`, the threshold behind the
backend's SLOW_QUERY issue (`slowQueryThresholdMs`, 50 ms by default), never the span
thresholds.

## How the embedded surfaces consume the shared sheets

The trace-detail overlay renders into its own shadow root
(`element.attachShadow({mode: 'open'})`) and calls:

```js
attachSharedStyles(shadowRoot, hostElement, basePath, ownSheetHref);
```

The toolbar does not. Its shadow root is declarative, written by `DevToolbarFilter` (see
`ToolbarShell`), which carries `tokens.css`, `base.css` and `toolbar.css` inline and links
all four. It has to be self-sufficient: a reader who has put Spring Security in front of
`/peekaboot/**` cannot load a linked sheet from there any more than they can load
`toolbar.js`, and the bar still has to render and say so.

The error page is self-sufficient for the same reason and inlines all four, `components.css`
included (see `PeekabootErrorView`). The toolbar leaves that one linked because it styles
controls `toolbar.js` has yet to inject; the error page's status pill is server-rendered
markup that is already on the page.

`attachSharedStyles` links `tokens.css`, `base.css`, `components.css`, and (if given) the
surface's own sheet into the shadow root as `<link>` elements. Those load asynchronously, so
it holds `hostElement.style.visibility = 'hidden'` until every sheet has settled (`load` or
`error`), then reveals it. That is the FOUC guard: without it the toolbar and overlay would
flash unstyled, or briefly show through, before their CSS arrives. A 1-second timeout races
the `Promise.all`, so one blocked or 404'd stylesheet can never leave the host invisible.

Two caveats that bit during development. `basePath` is concatenated into the sheet URLs
unguarded (`` `${basePath}/ui/assets/${name}` ``), so pass it without a trailing slash or
the URL gets a double slash and 404s. And `attachSharedStyles` must be called exactly once
per shadow root: it does not guard against re-entry, and a second call appends a second set
of `<link>` elements. Its one remaining call site is safe by construction, since
`trace-detail.js`'s `openTraceDetail()` always removes the open overlay's whole host
element before creating a new host and shadow root. A future call site needs the same
discipline.

## Theme resolution

`theme.js` resolves the active theme as the value stored under
`localStorage['peekaboot-theme']` (`'light'` or `'dark'`), falling back to
`prefers-color-scheme: dark` when nothing is stored or storage is unavailable. All three
surfaces are served same-origin, so they share `localStorage` for free: the toolbar and
overlay pick up whatever the dashboard's theme toggle last wrote, with no message passing.
`watchTheme(callback)` keeps a surface in sync afterwards, listening for both the OS
preference and another tab's write, and returns an unsubscribe.

The dashboard stamps `data-theme` once more, before any of this. `assets/theme-boot.js`,
linked from the top of `index.html`'s `<head>`, performs the same resolution before the
stylesheets apply, because `main.js` is a module script and runs after first paint. Without
it a dark-theme reader saw the light palette flash on every load. It is the one piece of
theme logic `theme.js` does not own, and it is a classic, non-deferred script rather than an
inline block: a module would run too late, and an inline block is dropped by a host whose
CSP omits `script-src 'unsafe-inline'`.

`applyTheme(target, theme)` does `target.setAttribute('data-theme', theme)` and nothing
else. The dashboard applies it to `document.documentElement`; the toolbar and overlay apply
it to their shadow host element, since the shadow root itself has no attributes. That is why
the dark-mode selector is written `:host([data-theme="dark"])`, the functional form that
matches a condition on the host from inside its own shadow tree.

Both theme blocks in `tokens.css` also declare `color-scheme`: `light` on `:root, :host`,
`dark` on the dark block. That is what makes native widgets follow the theme. Without it
scrollbars, the `<select>` popup, checkboxes and the caret stay light on a dark page.

## When the shell does not start

No build step means `main.js` is one module script over a graph of forty-odd separate fetches.
Lose any one of them and the graph never evaluates: nothing hides `#loading`, nothing raises
`#error`, and the page sits on the spinner with no way out and nothing in the console but a
failed request. Chromium drops every request in flight, with `net::ERR_NETWORK_CHANGED`,
whenever the host's network configuration changes. A container taking a veth interface up or
down is enough, and so is a VPN connecting, so a page open on a working machine meets this
with nothing broken.

`dashboard/boot-recovery.js` is the one thing that can see it, being outside the graph it
watches. A classic script in `index.html`'s `<head>`, for the same reasons `theme-boot.js` is
one: a module would share the failure, and an inline block is dropped by a strict CSP. It
listens for the single `error` event the browser fires at the module script element for the
whole graph, in the capture phase, since resource errors do not bubble.

The network change is an instant, not a state, so the first response is one reload: it fetches
the whole graph again and gets it. One reload per failure episode. A `sessionStorage` marker is
read and cleared on every load, so the reload finds itself marked and raises `#error` instead of
reloading again, while a load that works leaves the next one a retry of its own. The marker
carries the time it was written and counts only for 30 seconds, because it is written before the
reload commits. One that never navigated (the tab went offline, or was closed in between)
would otherwise spend the next episode's retry. Storage that throws takes the banner straight
away rather than looping on a marker that was never written.

The reload waits for `load` first, since one started during the navigation replaces it, which
anything waiting on that navigation reads as an interrupted one. That wait is bounded at five
seconds: a half-connected network that loses a module usually leaves another request hanging
too, and the document then sits at `readyState` "interactive" for good, so `load` never comes. A
reload the browser fails or cancels leaves this document in place, so one still alive ten seconds
after the reload started raises `#error` itself.

It acts only while `#loading` is still showing, which is what keeps it the boot's recovery. The
one remedy it has is a reload, and a dashboard that is up has an open overlay, filters and a
scroll position to lose, so a module script injected at runtime is left to whatever injected it.

The banner is the same `#error` element `main.js` raises, unhidden before its message is
written, since a `role="alert"` populated while it is still `display: none` is not reliably
announced. `boot-recovery.js` binds the close button too, because `main.js`, which normally
binds it, is exactly what did not run. All of its log lines name the module script whose graph
failed: the browser fires one error for the whole graph and never says which fetch under it
broke, so that is as precise as a field report can be.

## Accessibility invariants

Each of these has been broken at least once and caught only in review. Keep them true.

### Colour tokens

`tokens.css` gives each colour two roles, tuned against different grounds:

| Role | Tokens | Drawn on |
|---|---|---|
| Fill | `--pk-primary`, `--pk-success`, `--pk-warning`, `--pk-info`, `--pk-danger`, `--pk-purple`, `--pk-danger-soft` | Backgrounds: badge fills, buttons, banners. Each carries its own `--pk-on-*` ink on top. |
| Graphic fill | `--pk-pink` | Small-area fills only: the span tree's data store fill: legend icon, row icon, bar and details panel border (`components.css`). Never carries ink and is never drawn as text, so it has no `--pk-on-*` or `-text` variant. |
| Text | `--pk-primary-text`, `--pk-success-text`, `--pk-warning-text`, `--pk-info-text` | The page background (`--pk-bg`, `--pk-bg-alt`, `--pk-bg-hover`): text, focus rings, borders, the selected-tab underline. |

**Change a colour's whole trio together: the fill token, its `--pk-on-*` ink, and its
`-text` variant.** Change only the fill and every fill keeps ink tuned for the old colour
while every text usage keeps rendering in the old colour. It is the accessibility
regression that survives review, because it looks right everywhere the colour is a
background and is silently unreadable everywhere it is text. `--pk-mark-bg`/`--pk-on-mark`
is the same kind of pair. `tokens.css` records the ratio behind every pairing as a trailing
comment; re-measure and update those comments when a value moves.

**Never use `--pk-warning`, `--pk-success`, `--pk-primary` or `--pk-info` as text on the
page background.** In light mode the brand green `--pk-primary` (`#66b327`) is a
mid-lightness fill. White on it is 2.6:1, well under AA, and contrast is symmetric, so the
green is equally unreadable as text on white.

That is why `--pk-primary-text` (`#447718`, 5.39:1 on `--pk-bg`) exists as a separate,
darker green, and why it also carries focus rings and the selected-tab underline, which
clear 1.4.11's 3:1 for non-text UI.

`--pk-info`, `--pk-warning` and `--pk-success` pass by the numbers (9.36:1, 4.83:1 and
5.02:1) because their light fills sit in the deep tier, but they are ladder-tuned and may
move again, so text still goes through the `-text` token.

`--pk-danger` and `--pk-purple` are the two dark enough to serve both roles (5.31:1 and
5.70:1, down to 4.73:1 for danger on `--pk-bg-hover`, still AA), which is why neither has a
`-text` variant.

`--pk-pink` has no `-text` variant for the opposite reason: it never carries text at all, so
1.4.3's 4.5:1 does not apply, only 1.4.11's 3:1 for the small graphic it fills. It clears
that with room in every theme and ground it is measured against (`tokens.css`), tightest at
4.10:1 on light `--pk-bg-hover`.

`--pk-sql-*` colour the SQL view's tokens on the code block's `--pk-bg`. Each is a reference
to a text-tuned token (`--pk-purple`, `--pk-success-text`, `--pk-info-text`,
`--pk-warning-text`, `--pk-text-muted`), so they follow the theme without a dark block of
their own. `ComponentPrimitiveIT` measures every one at 4.5:1 or better in both themes.

**Never put `--pk-text-strong` or a literal `white`/`#fff` on a saturated fill.** Each fill
has an `--pk-on-*` counterpart that clears 4.5:1 in both themes by construction;
`white`/`--pk-text-strong` measure 2.53:1 and, in another spot, ~2.3:1 in dark mode.

The inks do not follow one rule. In light mode `--pk-warning`, `--pk-danger`, `--pk-info`,
`--pk-purple` and `--pk-success` sit deep enough to carry white (4.83:1, 5.31:1, 9.36:1,
5.70:1, 5.02:1) while the brand green `--pk-primary` takes dark ink (7.25:1). In dark mode
every saturated fill takes dark ink.

`--pk-on-danger-soft` inverts in both directions, because that fill recedes rather than
lightens so the softer 4xx tier cannot out-glow the full-error pill.

**`--pk-info` is not an alias for `--pk-primary`.** It was, while `--pk-primary` was a blue.
With a green brand, an INFO pill filled with `--pk-primary` sits beside a green
`--pk-success` UP pill and reads as the same state, so `--pk-info` is held ~69° (light) /
~65° (dark) off `--pk-success` in hue.

**`--pk-info` must stay apart from `--pk-pink` for colour-blind readers.** The two fill the
SQL and data store span call types side by side. Light `--pk-info` is a deep blue rather than
the dark theme's cyan, because a cyan dark enough to carry white ink collapses onto
`--pk-pink` under protanopia. `ComponentPrimitiveIT` holds the pair at CIEDE2000 12 or more
under simulated protanopia, deuteranopia and tritanopia (Machado 2009, in linear sRGB) in
both themes.

### Controls and markup

- **Interactive elements are real controls with `:focus-visible`**, not `div`/`role`
  approximations. The ring itself is one rule in `base.css`
  (`:is(button, a, select, input, [tabindex]):focus-visible`), so a new control gets it
  without asking; a component overrides only the offset (`-2px` where the control sits
  inside a bordered box) or, on a saturated fill, the colour. A control that resets the
  ring to `none` needs another visible focus indicator. The overlay's jump targets show the
  shape: `.pk-jump-flash` marks one while it lasts, and a `:focus-visible` rule of their own
  keeps a ring once it is gone, which is the state a keyboard jump leaves them in.
  In particular a `role="button"` container must not wrap a focusable child
  such as a link: ARIA defines a button's children as presentational, so assistive tech can
  prune the nested control right out of the accessibility tree while nothing looks wrong
  visually. The fix is always the same shape. The container stays a plain element, a real
  `<button>` carries the primary action, and the other interactive element becomes the
  button's sibling rather than its descendant. The toolbar's open button needed it, and the
  traces tab's row twice: once for its scheduler link, once for the traceId's copy control,
  which is why the row's button covers its main line alone. The rest of the row reaches that
  button through a pointer shortcut (`forwardRowClicks` in `traces.js`), never by wrapping it.
  Watch for it in any "make this row clickable" change.

  The trace-detail overlay's small controls are all `<button>`s with the browser's button
  chrome reset away (`.pk-unbutton`, plus `.pk-icon-btn` for the 24px glyph box), so each
  is reachable by keyboard. That covers the gantt expand/collapse toggle, the span name
  that opens a span's details, the logs toggle, the gantt event markers, the "show logs for
  all spans" link, the log span-filter cell and the span-filter clear. A new control that
  needs `cursor: pointer` is the smell; make it a `<button>` first. The two exceptions are
  pointer shortcuts to a button that keeps the keyboard path: the gantt track opens the span
  name's button, and a trace row in the Traces tab opens its own open button. The row's
  shortcut skips a click on another control inside it and the click that ends a text
  selection.

- **A control whose only content is an icon needs an explicit `aria-label`, and the icon
  needs `aria-hidden="true"`.** `title` does *not* rescue it: text content outranks title
  in the accessible-name algorithm, so a bare glyph button is announced as "↻" or "×".
  When the control is stateful (pause/resume, theme, timezone), the label is updated in
  `main.js` next to the icon swap. A label that lies about state is worse than none. A
  toggle carrying `aria-pressed` or `aria-expanded` is the other way round: one fixed label,
  and the attribute alone says the state (`sql-view.js`'s Formatted toggle), so it is
  announced once.

- **Decorative emoji get `aria-hidden="true"`.** The dashboard's card icons would otherwise
  be read as part of the heading: "package Build", "seedling Spring".

- **Motion respects `prefers-reduced-motion`.** `base.css` cancels animations and collapses
  transitions under that preference. The health dot's pulse and the toolbar's animated
  ellipsis are *infinite*, running as long as the surface is open. Nothing animated is
  load-bearing: the spinner is always paired with "Loading data..." text, so cancelling
  motion removes no meaning.

- **A modal needs `inert` on its siblings, not just `aria-modal`.** `aria-modal="true"`
  hides the rest of the page from assistive tech but leaves Tab free to walk out of the
  dialog for a sighted keyboard user. `trace-detail.js` sets `inert` on every other
  `document.body` child on open (which also covers the dev toolbar, a sibling host) and
  releases it on close *before* restoring focus to the invoker, since `focus()` on an inert
  element does nothing.

- **Escape closes the overlay only from inside it or from the body**, where focus falls when
  a focused control is removed or the invoker turns inert. It then stops there. An Escape a
  control inside already handled (`preventDefault()`) or one aimed at a live element outside
  is left alone. `TraceOverlayEscapeIT` pins each case.

- **Interactive targets are at least 24x24 CSS px** (WCAG 2.2 §2.5.8). Measured, not
  computed from the CSS: `.pk-btn--small` looked like 24px on paper and rendered at 20.

## Ids the test suite depends on

Renaming any of these breaks Playwright test classes under `peekaboot-testing-app`, and
breaks them silently. Grep `peekaboot-testing-app/src/test` before you do.

| Id / selector | Why it matters |
|---|---|
| `#loading` | `PlaywrightTestBase.openDashboard()` waits for this to become hidden as the app's readiness signal (set only after `fetchData()` → `renderData()` completes). |
| `#build-info` | Same helper then waits for `#build-info > *, #error:not(.hidden)`, positive proof of a real render, since `#loading` also hides on the failure path. |
| `#error` and its `.message` | `openDashboard()` checks `#error` visibility and reads `.message`'s text to fail fast with the actual error instead of hanging on a later selector wait. |
| the literal `hidden` class | Used throughout (`.hidden { display: none !important; }` in `dashboard.css`) as the state class Playwright's visibility waits key off. |
| `#machine-info` | `OverviewMachineIT` waits on and asserts the Machine card's rows here, and checks that `#jvm-defaults-info` carries no second processor-count row. |
| `#machine-net-tabs`, `#machine-net-ipv4[-btn]`, `#machine-net-ipv6[-btn]` and `.pk-machine-net__addr` | The Machine card's IPv4/IPv6 tab strip and its per-family address rows; `OverviewMachineIT` drives selection, keyboard navigation and the refresh-survival of the open family through these ids. |
| `#jvm-defaults-card`, `#datasource-cards` and `data-datasource` | `OverviewMachineIT` asserts the first datasource card (marked `data-datasource` by `data-source-card.js`) is the first child of `#datasource-cards`, which directly follows the JVM Defaults card and takes no box of its own (`.pk-contents`), so the card is the Overview grid's next item. |
| `#traces-bucket` and `data-bucket` | The All/Errors/Slow bucket filter buttons; tests select and click by `[data-bucket="..."]`. |
| `#traces-unavailable` | The Traces tab's explanation when no span source exists; `TracesTabWithoutSpanSourceIT` waits on it. |
| `#traces-more`, `#traces-shown`, `#traces-load-more` | The row under the trace list while older rows exist: the count of rows shown and the Load more button. `TracesTabIT` reads the text, clicks the button and checks that the row hides. |
| `#health-threshold`, `#health-filter` | The Health tab's two `<select>`s: the slow threshold in ms (`500`, `1000`, `5000`) and the filter (`all`, `problems`, `slow`). `HealthTabIT` picks options by these values. |
| `#health-calls tbody[data-call-id]`, `.pk-health-toggle`, `tr.pk-health-detail` | One `<tbody>` per call, keyed by the call's id, with the toggle in its first cell and the detail row it opens. `Dashboard`'s ready selector for the tab, with `#no-health-calls:not([hidden])`, and `HealthTabIT` find rows, toggles and details by these. |
| `.pk-health-component[data-component]`, `.pk-health-component--slow` | A component in an open call's detail, named by `data-component`, and the slow-leaf mark. `HealthTabIT` reads both. |
| `#health-more`, `#health-shown`, `#health-load-more` | As the Traces tab's three, under the calls table. `HealthTabIT` reads the text, clicks the button and checks that the row hides. |
| `#health-chart`, `data-threshold-y`, `data-marks` | The Health tab's chart mount, between its controls and the calls table. `health-chart.js` writes on it what it drew: the threshold line's y and one `<id>:<class>:<x>:<y>` per point, in CSS px inside `.u-over`. `HealthTabIT` reads both and clicks a point at its `x:y`. |
| `#systems-run`, `#systems-window`, `#systems-refresh`, `#systems-incoming`, `#systems-outgoing`, `#systems-ended-note` | The Systems tab's run and window `<select>`s, its refresh button, its two tables and the note an ended run shows. Option values are the API's (`run` instants, `15m`/`24h`/`run`). `SystemsTabIT` and `Dashboard`'s ready selector read them. |
| `#sql-studio-*`, `.pk-sql-summary`, `.pk-sql-failure`, `.pk-sql-raw-plan`, `.pk-plan-findings`, `.pk-plan__step[data-step]`, `.pk-plan-legend`, `.pk-sql-unread-plan` | The SQL Studio tab's controls, its pool tiles, the result's summary line, the box of an error, and a query plan: its text, its findings, its steps by the server's id, what its figures cover and why it has no steps. `SqlStudioPage` names them for every test class of the tab. |
| `#<tabId>-tab` panel convention | Each dashboard tab's content lives in a `<section id="<id>-tab">`; `main.js`'s `showTab()` and `runHook()` look it up by this exact id, and tests wait on `#<tabId>-tab.active`. |
| `.pk-tab-failure` | The note `main.js` leaves at the top of a tab's panel when one of its hooks failed. `TabLifecycleIT` waits for it inside `#environment-tab` and reads its text. |
| `data-tab` | The tab-strip button attribute (`.pk-tab[data-tab="<id>"]`) that `tabStrip()` and `main.js` both key off for selection state. |
| `#pk-logs-empty` | The overlay's Logs tab's "No logs match the filters" message, directly after `#pk-logs-list`. `LogsTabIT` checks it shows only while the filters leave no row. |
| `#peekaboot-trace-overlay[data-trace-id]` | The overlay host, stamped with the trace it shows. `trace-detail.js` sets it only for the UI tests, which wait on it to tell one open from the next (`TraceOverlay.awaitTrace`). |
| `.pk-error`, `.pk-stack-trace__frame`, `.pk-stack-trace__frame--app` | The error page's root, its trace lines and the ones in the application's own packages. `PeekabootErrorView` and `StackTraceHtml` write them and the UI tests assert the page is Peekaboot's and that the marked frames are the application's. |

## The collapsed bar's trace fetch schedule

`toolbar.js` does not poll until the trace looks complete. It makes four fixed attempts, at
250ms, 500ms, 1s and 3s after the previous one, fetching `/api/traces/{traceId}`
each time. All four always run, rather than stopping the first time a trace looks finished,
so a span that ends after the root still reaches the bar: an `@Async` continuation, or a
streamed body. The last attempt lands 4.75s after the response finished. With
`peekaboot-dev-toolbar-defaults.yml`'s 200ms span export delay (see `docs/ARCHITECTURE.md`,
*Default Properties*), a trace still absent by then is not coming, and the bar falls back to
a pending placeholder ("? spans", "? queries", "? logs", the stat line's own words) rather than
leaving a spinner up forever. A response that brought no complete trace (a 404, or
`complete: false`) leaves the previous render standing. A complete trace renders even when the
span cap evicted its root.

`ToolbarLateSpanIT` pins this: it releases a late span only after the first attempt has
rendered, and needs a later attempt to pick it up. A ladder that stops after its first
successful read fails it.

## `application-test.yml`: the export delay

`peekaboot-testing-app/src/test/resources/application-test.yml` sets
`management.opentelemetry.tracing.export.schedule-delay: 50ms`, lower even than
`peekaboot-dev-toolbar-defaults.yml`'s 200ms default, which would otherwise apply here since
this profile sets `peekaboot.dev-toolbar.enabled: true` explicitly. Playwright tests open the trace
overlay immediately after page load, well inside either window. Without the override the
overlay's spans, queries and logs tabs would assert against a trace that had not reached the
`TraceStore` yet.

## How to add a dashboard tab

1. Create `dashboard/tabs/<id>.js` exporting `id` and `create(container)`. `create` gets
   the tab's `#<id>-tab` section the first time the tab is used and returns the tab
   instance `{show(data, context), update(data, context), hide()}`. State lives in
   `create`'s closure, never at module level. `flyway.js` is the shape:

   ```js
   export const id = 'flyway';

   export function create(container) {
       function render(data, {locale, timeZone}) {
           // fills container.querySelector('#flyway-timeline')
       }
       return {show: render, update: render};
   }
   ```

   `main.js` calls the hooks of the tab on screen and of no other:
   - `show` when the tab comes on screen: on the first payload, on a tab-strip selection
     and on a hash change, one that stays on the tab included. No hook runs before the
     first payload has arrived.
   - `update` for every later payload and for a timezone switch while the tab shows. A
     hidden tab gets no call, so it renders nothing and fetches nothing.
   - `hide`, which is optional, when the reader leaves the tab, before the next tab's
     `show`.

   A tab that keeps state in the URL reconciles it in `show` and in `update`
   (`shared/url-filter.js`), since the next `update` is what writes a filter back into the
   bare hash a closing overlay leaves.

   A hook that throws, or whose promise rejects, leaves `This tab could not be shown:
   <message>` in a `.pk-tab-failure` at the top of the tab's own panel, and the next hook
   of that tab that succeeds removes it. The other tabs keep working. The page banner stays
   for a payload that failed to load.

   `context` comes from `main.js`'s `currentContext()` and carries `{client, locale,
   timeZone, openTrace, features, unmaskRequested, toggleUnmask, urlParams,
   urlIsAuthoritative, setUrlParams}`. `features` is always an object. The four that need
   explaining:
   - `unmaskRequested` / `toggleUnmask()`: whether the current payload was fetched with
     real values instead of `"******"`, and the shared flip that re-fetches (see
     `shared/unmask-control.js`). One state for every tab, never persisted.
   - `urlIsAuthoritative`: true only for a render triggered by a genuine hash change (deep
     link, Back/Forward, a hand-edited hash), not a programmatic tab switch. A tab's
     reconcile logic uses it to tell "the user asked for exactly this URL, including a bare
     one" apart from a tab-strip click's own bare hash push.
   - `setUrlParams(params)`: replaces the active tab's own query params. A no-op while a
     detail segment (the trace overlay) is open, since the params slot then belongs to the
     overlay (see `shared/url-filter.js` and `traces.js`'s `reconcileWithUrl`).
   - `openTrace(traceId)`: opens the trace overlay the way a `#traces/<id>` deep link does
     (hash push, URL sync of the overlay's own tabs and filters, hash cleanup on close), so
     a tab's click-to-open path cannot drift from the deep-link one.

   One optional export: `isAvailable(data, features)` gates whether the tab's strip button
   is shown at all (`meters.js`, `traces.js`, `insights.js`, `lifecycle.js`, `health.js`
   and `sql-studio.js` gate on a feature flag). A tab links into
   another tab with a plain `<a href>` built by `buildAppHash(...)` (`shared/components.js`'s
   `iconLink` for the icon-only ones); the hash router restores the target's filters from
   the URL like any deep link, so there is no hand-off channel to wire (`scheduled-tasks.js`
   and `traces.js` link each other this way). A tab that is a list of collapsible groups
   builds on `shared/filtered-group-tab.js` rather than hand-rolling the shell:
   `scheduled-tasks.js` is the smallest example (no filter), `loggers.js` one with a
   second control, and `config.js`/`environment.js` sit on its `propertyGroupTab` case.

   `filteredGroupTab(container, {...})` and `propertyGroupTab(container, {...})` take the
   panel first and return a tab instance, so `create` returns the call (`config.js`). A tab
   with its own endpoint keeps a `selfFetchingTab({...})` in `create`, calls its
   `load(container, context)` from `show` and `update` and hands its `stop` out as `hide`
   (`lifecycle.js`). `insights.js` has the other kind of `hide`, which pauses its event
   stream until `show` resumes it.
2. In `dashboard/main.js`, `import * as <name> from './tabs/<id>.js';` and add `<name>` to
   the `TABS` array. `main.js` never renders domain data itself; it only shows, updates and
   hides the tab on screen, so this is the only wiring the file needs.
3. In `dashboard/index.html`, add the strip button and the content panel by hand. `TABS`
   drives *rendering*; this markup is static:
   - `<button type="button" class="pk-tab" role="tab" id="<id>-tab-btn" data-tab="<id>" aria-controls="<id>-tab" aria-selected="false">Display Name</button>`
     inside `#main-tabs` (add `hidden` to the class list if the tab is meant to start
     hidden pending `isAvailable`).
   - `<section class="pk-tab-panel" id="<id>-tab" role="tabpanel" aria-labelledby="<id>-tab-btn">...</section>`
     inside `<main>`, with whatever container elements `create()` and the hooks expect to
     find via `container.querySelector(...)`.

   `tabStrip()` looks up the button by `.pk-tab[data-tab="<id>"]`, and `showTab()` and
   `runHook()` the panel by `#<id>-tab`. Without the button the strip builds one that has
   no label. Without the panel nothing shows and the tab's first hook fails with a
   `TypeError` in the console.

# Peekaboot Testing App

A small Spring Boot application that uses `peekaboot-spring-boot-starter` exactly as a
consumer would. It is where you see Peekaboot working, and it hosts the project's
Playwright UI suite and the screenshot tool that feeds the website.

## Running the app (`src/main`)

```bash
cd peekaboot-testing-app && mvn spring-boot:run
```

Starts on <http://localhost:8093> with the dashboard at
<http://localhost:8093/peekaboot/> and the dev toolbar injected into every page. Two
DataSources start with it. Orders live in PostgreSQL through JPA and Flyway, in a container
Spring Boot's Docker Compose support wires up (pool `orders-db`). The inventory lives in MySQL
through plain `JdbcClient` and Liquibase (pool `inventory-db`,
`InventoryDataSourceConfiguration`). Compose cannot hand a service to a second DataSource, so
MySQL publishes the fixed port `127.0.0.1:33307` and carries the `org.springframework.boot.ignore`
label; `application.yml` points `app.datasource.inventory.url` at it. Docker needs to be
running. Flyway, Liquibase and a `@Scheduled` job give the Flyway, Liquibase and Scheduled
Tasks tabs real data to show.
Product lookups are cached in Redis (`@Cacheable("products")`, 30 s TTL, unknown SKUs not
cached, written synchronously), a third compose service on a random port that Boot wires up itself.
A fourth compose service, go-httpbin, publishes the fixed port `127.0.0.1:18093` with the
`org.springframework.boot.ignore` label, and `app.profile-service.url` points `ProfileClient` at it.
`app.payment-service.url` points the checkout's `PaymentClient` at its `/delay/0.8`, a full address.
`app.shipping-service.url` points the cart's `ShippingRates` at its `/status/503`, a full address too.
Kafka (`apache/kafka-native`) and Mailpit carry the same label: Boot's compose support wires
neither. Kafka publishes `127.0.0.1:19092` for `spring.kafka.bootstrap-servers`; Mailpit takes SMTP
on `127.0.0.1:1029` for `app.messaging.mail-url` and shows what it received at
<http://127.0.0.1:18025>.

`/` is the scenario hub: every demo scenario as a card, grouped by theme, rendered from
`ScenarioCatalogue`. Place order comes first and links its trace at the Kafka consumer, past the
response. The Messaging and mail cards are listed only where `app.messaging.enabled` is on, since
their endpoints exist only there. Every page the app renders opens with a banner from the same catalogue: the
scenario's title and description, a link back to the hub and a link to the page's own trace;
`app.showcase.banner=false` hides it. The
place-order and restock forms are on the orders page. All pages share one inline stylesheet
(`templates/fragments/styles.html`) with a palette of their own, so Peekaboot's toolbar stands out
against it; light or dark follows the OS.

`peekaboot.unmasking.enabled` is on, so the Environment and Config tabs offer "Show secrets".
`src/main/resources/peekaboot-insights.yml` switches on the six opt-in Insights panels and adds
an "Orders placed" panel and Overview tile over the `testingapp.orders.placed` counter.

### Demo endpoints

A small order domain (`CustomerOrder`/`OrderLine` and a `CartLine` cart, seeded by `V3` to `V6`,
priced from the inventory's `product` table), the parcel `tracking_event` table of `V7`, the
`return_request` table of `V8` and the `goods_receipt` table of `V9` exist purely
to give Peekaboot's trace view something worth looking at.

| Endpoint | What it demonstrates |
| --- | --- |
| `GET /orders` | A deliberate N+1: one query for all orders, then three more per order and one inventory lookup per product on the second DataSource; Redis answers them for 30 s after, plus an outbound HTTP call per page load. On a first load its Queries tab shows both pools, `POSTGRESQL · orders-db` and `MYSQL · inventory-db`. The Traces tab lists it with all of those counted in the row's query stat. |
| `GET /api/orders/{id}/report` | Three artificially slow, individually `@Observed` stages (`load-lines`, `price-lines`, `apply-discounts`), so the Slow bucket has a trace whose span tree shows where the time went. |
| `POST /api/orders` | Looks the SKU up in the inventory (unknown SKU: 400), reserves its stock with one conditional `UPDATE` (not enough: 409), then writes the order and its line in one transaction, so the trace shows a single `orders-db` connection for both writes. The reservation is outside that transaction: a failed order insert keeps the stock reserved. Three listeners react to the `OrderPlacedEvent`. `OrderPlacedListener` is `@Observed`, so its span is the application's own `order.placed` and Peekaboot adds none. `OrderConfirmationListener` runs inside the request and its transaction; Peekaboot's span `OrderConfirmationListener#onOrderPlaced` holds its `order_line` count. `StockLevelListener` is `@Async @TransactionalEventListener`: after the commit it reads the remaining stock from MySQL on a task executor, so `StockLevelListener#onOrderPlaced` sits inside the request's `async task` span. That needs `spring.task.execution.propagate-context`, which `application.yml` sets. A second order for the same SKU within 30 s reads the product from Redis, so its trace has Redis's `get` but no inventory `SELECT`. The first order's `get` misses and is followed by the `SELECT` and the `set` that caches the product. |
| `GET /cart` | Customer 1's cart with a shipping line. The shipping service is asked four times, 300 ms apart, inside the request; when all four fail the page answers 200 with the flat rate of 9.90, one `WARN` is logged and the trace, with four failed CLIENT spans, is filed under Errors. With `app.shipping-service.url` blank no call is made. Links to `/checkout`, which charges the cart without shipping. |
| `GET /tracking/{parcelNumber}` | A parcel's events in order, from `tracking_event`, which has no index on `parcel_number` on purpose; an unknown number answers 404. The seed holds six events of `PB-4711-2093`, which profile `large-data` surrounds with seven million others, see [below](#profile-large-data). |
| `GET /checkout`, `POST /checkout` | Customer 1's cart, priced from the inventory. Paying reserves the stock, writes the order, charges it at the payment service and marks it `PAID`, all in one transaction, then redirects to `/checkout/{reference}?via=<traceId>`. The payment call sits inside the transaction, so the trace shows its CLIENT span within the `orders-db` and `inventory-db` connection spans. The order announces itself as a placed order does: one event, one message and one mail, whatever its lines. A cart the stock cannot fill answers 409 and reserves nothing. A failing payment service answers 500 and leaves no order, but the stock stays reserved, since it is outside that transaction. Every outbound call gives up after 1 s of connecting or 3 s without an answer (`spring.http.clients`), so a payment service that hangs ends the same way and frees both connections. `/checkout/{reference}` answers 404 for an order that is not `PAID`. With `app.payment-service.url` blank no call is made. The order limit applies (409). |
| `POST /api/checkout` | The same payment without a redirect: answers 201 with `{"reference": "..."}`, so the hub reads this request's own trace from its `Server-Timing` header. |
| `orders.placed` (Kafka) | After the commit, `OrderPublisher` sends each placed order to the topic as JSON keyed by its reference and waits for the broker. `FulfilmentListener` (group `fulfilment`) reads the order back from PostgreSQL and mails the confirmation through Mailpit with the `@Observed` `ConfirmationMailer`, since Boot gives a mail send no span. Template and listener observation are on, so the order's trace runs on past the response: `orders.placed send` (PRODUCER), `orders.placed process` (CONSUMER) and `order.confirmation.mail` under it. Mailpit shows the mail, and the health walk lists the mail server. All five topics keep an hour and 50 MiB at most, in 1 MiB segments, since the demo's broker has no volume. |
| `POST /api/messages/partner` | A message from a partner system without tracing. `PartnerSystem` sends `{"sku":"WIDGET-3","quantity":2}` to `partner.orders` through a template of its own with observation off, so the record carries no trace headers. `PartnerIntake` (group `partner-intake`) reads the SKU's stock in a trace of its own, rooted in its CONSUMER span and listed as Messaging. The record's key is a fresh run key, and the answer waits up to `app.messaging.partner-reply-timeout` (5 s) for that consumer to report its trace: `{"traceId": "..."}`, or 504 when nobody consumed it in time. A record whose key is no run key or whose SKU is malformed is turned away with a `WARN`. |
| `POST /api/messages/poison` | Publishes an `OrderPlaced` for order 0, which no row backs, on the request thread and answers 202. `FulfilmentListener` fails on it with `UnknownOrderException`; the error handler retries it twice more, 200 ms apart, then logs `dead-lettering orders.placed message PK-POISON` at `ERROR` and publishes it to `orders.placed-dlt`. All three attempts and the dead-letter publish sit in the request's own trace, which lands in Errors with the stack trace in Logs. One poison is worked off at a time: until the error handler gives up on it, or for 30 s should it never arrive, the next answers 429 with a problem detail. |
| `GET /returns/new?order=PK-1003`, `POST /returns` | A return of an order. The form stores a `return_request` as `REQUESTED` and redirects to `/returns/{id}?via=<traceId>`, which confirms it; an unknown order number or a reason over 200 characters is shown on the form. After the commit the return goes to `returns.requested`, where `RefundListener` (group `refunds`) marks it `REFUNDED`. Order `PK-1003` was never paid, so its refund throws `MissingPaymentReferenceException` on all three attempts and the message goes to `returns.requested-dlt` with one `ERROR` line, all in the trace of the `POST`, which lands in Errors. With messaging off the return is stored and stays `REQUESTED`. |
| `GET /goods-receipts`, `POST /goods-receipts` | A delivery booked into stock. The page lists each product's stock and the latest 10 receipts. Booking raises the stock on the inventory database with one `UPDATE`, then inserts a `goods_receipt` row on `orders-db`, and no transaction spans the two. Nothing checks the delivery note's length, so one over 40 characters answers 500 on Peekaboot's error page, with the stock already raised; its trace, in Errors, shows the successful `UPDATE` before the failed `INSERT`, and every further try raises the stock again. A quantity outside 1 to 1,000 or an unknown product is shown on the form. A booking redirects to `/goods-receipts?via=<traceId>`. |
| `GET /persons` | The person lookup behind the page is `@Observed`, so it is a span of its own rather than an anonymous gap above the JDBC spans it triggers, and it logs its result inside that span. Add `?error=true` and the handler logs an `ERROR` of its own. That gives one trace whose logs sit on two different spans, which is what the trace overlay's per-span "N logs" navigation is there to show. |
| `GET /persons/{id}`, `GET /persons/{id}/edit` | One person, through an `@Observed` lookup by id, so the trace carries a query with one bind parameter under a span of its own. The list's View and Edit buttons lead here; an unknown id answers 404. The detail page calls the profile service and shows the echoed method, URL, `email` argument and the `traceparent` header the server received, whose trace id matches the toolbar's. `?profile=slow` calls `/delay/1.2` and lands the page in the Slow bucket. `?profile=unavailable` calls `/status/503`, so the CLIENT span fails, `ProfileClient` logs a WARN and the section reads "unreachable". Any other value answers 400, and with no URL configured the section reads "not configured". |
| `PUT /persons/{id}` | The edit form's save, sent as a POST with a hidden `_method=put` (`spring.mvc.hiddenmethod.filter.enabled`). Hibernate flushes one `UPDATE` with four bind parameters when a value changed and none when nothing did, then the page redirects to the detail page with `?via=<traceId>`, naming the save's own trace. |
| `GET /api/person/all` | The same `@Observed` lookup over JSON. A `@RestController` renders no view, so the span tree has no view-render span under the handler. |
| `GET /api/person/{id}` | A single-row lookup that is *not* `@Observed`. Its JDBC span hangs straight off the handler span, which is what the observed lookup above avoids. An unknown id answers 404, not 200 with an empty body. |
| `GET /orders/stats` | Order counts per status from one query that waits 80 ms in `pg_sleep`, past the 50 ms `SLOW_QUERY` threshold. The test profile backs `pg_sleep` with an H2 alias (`H2Functions`, `h2-functions.sql`). |
| `GET /orders/enrich` | Hands `EnrichmentService.enrich` to a task executor and answers at once, so the trace shows an `async task` span that outlives the request. `?fail=true` makes the task throw. Its `async task` span fails and the trace lands in Errors, while `SimpleAsyncUncaughtExceptionHandler` still logs the exception at ERROR. `?notify=true` has the task hand `CustomerNotifier.notifyEnriched` to a task of its own, which runs longer than the task that dispatched it. The Traces tab lists one Async Task row whose duration reaches the nested task's end. |
| `GET /people` | A forward to `/persons`, so the trace holds a nested dispatch. |
| `POST /orders` | The orders page's place-order form. The same `OrderService.placeOrder` as `POST /api/orders`, form-encoded, then a redirect to `/orders?via=<traceId>`, where `via` names this POST's own trace. An unknown SKU answers 400 and too large a quantity 409, both on Peekaboot's error page. Every placed order counts on `testingapp.orders.placed`. |
| `POST /inventory/restock` | Redirects to `/orders?via=<traceId>`, naming its own trace. Resets all seven `stock` rows to their seeded quantities in one `JdbcTemplate.batchUpdate`, so the Queries tab shows one statement with seven parameter sets. |
| `POST /api/inventory/restock` | The same restock without a redirect: answers 204, so a script reads this request's own trace from its `Server-Timing` header. |
| `GET /orders/import` | Imports a partner feed that fails the same two ways every time and answers 200 regardless. A row without a quantity is skipped and logged at `WARN` with the parse failure as its cause; the read then breaks off and the feed fails to close, so the `ERROR` it logs carries a suppressed exception with a cause of its own. One trace with two stack traces, for the Logs tab's folding to prove itself against. |
| `GET /boom` | Always throws. Gives the Errors bucket and the error badge something real to render. The throw is served by the error dispatch, which renders Peekaboot's error page carrying the bar for this failed request. |
| `OrderReconciler.reconcileOrders()` (`@Scheduled`, every 2 minutes) | Logs a `WARN` per still-`PLACED` order. Fired by Spring's scheduler, its scheduled-task observation wraps the call and becomes the root span (named `task orderReconciler.reconcileOrders`), carrying the `code.function`/`code.namespace` tags that classify the trace `SCHEDULED_JOB`. A direct call, as some integration tests make, skips that observation: the method's own `@Observed` span becomes the root instead and classifies `UNKNOWN`. |
| `Scheduler` jobs | `fixedRate` (hourly) logs an ERROR without failing, `fixedDelay` (every 5 minutes) throws, and three empty cron jobs give the Scheduled Tasks tab schedules to render. |

`OrderTraceCaptureIT` asserts what Peekaboot actually captured from these endpoints, not
just what they returned; `EventListenerTraceCaptureIT` does the same for the order listeners.

### What the dashboard makes of Redis spans

Observed on 2026-10-02 against the compose run (Lettuce 7.5.2, Boot's
`LettuceObservationAutoConfiguration`). Peekaboot has no Redis support of its own; this records
what it does with Lettuce's spans today, for a decision on whether it should.

- Spans: one CLIENT span per command, named after it in lower case (`get`, `set`, `hello`,
  `client`, `info`), tagged `db.system=redis`, `db.operation=<COMMAND>`, `peer.service=Redis`
  and `net.sock.peer.*`. No `db.statement` or `db.query.text`. The cache lookup's `get` and
  the cache write after a miss (`set`) sit in the request's trace. Lettuce's other commands
  (`hello`, `client`, `info`) arrive without a parent, and each becomes a one-span trace of
  its own. `hello` and `client` are the connection handshake; `info` is Boot's reactive Redis
  health indicator, which runs whenever the dashboard reads health.
- Synchronous writes: Spring Data Redis writes the cache with a reactive `SET` on Lettuce by
  default. A reactive command takes its parent span only from the Reactor context, so that
  `set` arrives without a parent. `ProductCacheConfiguration` switches the writer to
  immediate writes, and `RedisTraceIT` pins the `set` inside the request's trace.
- Query count: every Redis span counts as a query. The first order for a SKU counts 6
  (`get`, the product `SELECT`, `set`, the stock `UPDATE`, two inserts), the second 4 (`get`
  in place of the `SELECT` and `set`). `GET /orders` counts its PostgreSQL, MySQL and Redis
  queries alike.
- Queries tab: each Redis entry is labelled `REDIS`, without a pool name, and reads the
  command (`GET`), since there is no statement to show. `RedisTraceIT` pins the tag it reads.
- Issues: none on a Redis span; the slowest took 20 ms against the 50 ms `SLOW_QUERY`
  threshold. A slower one would be flagged with no statement to show for it.
- Trace category: the cached order stays `HTTP_REQUEST`; its Traces-tab row reads
  `http post /api/orders 44ms ... 11 spans | 4 queries 19ms | 5 logs`. The detached
  handshake and health-check traces are categorised `MAINTENANCE` and hidden by default, as
  pool maintenance is; unticking the Excluded checkbox under the Traces filters lists them.
  `RedisTraceIT` pins both. A detached Redis command of the application's own, such as a
  reactive `set`, stays `DATABASE` and listed.

A span counts as a query when it is a CLIENT span with any `db.*` or `jdbc.query*` tag:
`isQuery` in `peekaboot-backend/src/main/java/org/peekaboot/backend/analysis/DbSpans.java`.

### Demo profile (`application-demo.yml`)

The `demo` profile runs the app as the anonymous public demo on a container host, with
PostgreSQL, MySQL, Redis, go-httpbin, Kafka and Mailpit as sidecars and a proxy in front. Peekaboot's guard
and unmasking are off, host details are hidden (`peekaboot.insights.host-details.enabled`), storage
is off, the trace store keeps 200 traces and the database at
most 200 orders. Tomcat applies the proxy's `X-Forwarded-*` headers. Docker Compose is off.

| Expects | What |
| --- | --- |
| `DEMO_POSTGRES_ADDRESS`, `DEMO_MYSQL_ADDRESS`, `DEMO_REDIS_ADDRESS`, `DEMO_HTTPBIN_ADDRESS` | Each sidecar's `host:port`. go-httpbin serves the profile, the payment and the shipping service. PostgreSQL serves database `sample_app_db` to user `sample_app_db_user`; MySQL serves database `inventory` to user `inventory`. |
| `DEMO_KAFKA_ADDRESS` | The Kafka broker's `host:port`, which must also be the listener it advertises. The app creates its topics at start and gives up on them within seconds, so start it once the broker answers. |
| `DEMO_MAIL_ADDRESS` | The SMTP server's `host:port` (Mailpit in the demo), where order confirmations go. |
| `/run/secrets/spring.datasource.password`, `/run/secrets/app.datasource.inventory.password` | The two database passwords, one file each. Without them both passwords are empty and the connections fail. |
| `/data/logs/` | Writable. The log goes to `peekaboot-testing-app.log` there, SQL statements included. It rolls every hour and at 10 MB, keeps the current and the previous hour, and is capped at 300 MB in all. |

The health probes (`/livez`, `/readyz`) are left to the host to switch on; readiness covers
both databases and Redis.

Kafka and Mailpit are best effort. The app starts without either, and readiness leaves both out.
With the broker down an order still succeeds: its publish fails, logged at `ERROR` on the
order's trace. The first order after a restart then takes about 5 s, since the template first
waits out its cluster-id lookup, later ones about 2 s. With the mail server down the consumer
logs the failed mail at `ERROR` on the order's trace and moves on. The partner card answers 500
while the broker is down.

With go-httpbin dead, the checkout answers 500 and keeps the stock it reserved, the cart shows the flat rate of 9.90
and the person page's profile section reads "unreachable".

The hub leaves the tracking card out (`app.showcase.tracking=false`), since the demo never loads profile `large-data`.
The page itself still answers.

## Profile `large-data`

```bash
cd peekaboot-testing-app && mvn spring-boot:run -Dspring-boot.run.profiles=large-data
```

Adds `db/large-data` to Flyway's locations. Its repeatable migration fills `tracking_event` with seven million rows,
1,166,667 parcels mixed as they travelled (the `parcels` placeholder in `application-large-data.yml`), and runs
`ANALYZE`. That takes the first start about 14 s longer and about 700 MB of the PostgreSQL container's disk; later
starts find it applied. The tracking page's query then scans the whole table, over the 50 ms slow-query threshold, so
its Queries tab marks it as slow and SQL Studio's plan flags "Scan discards most rows". With an index on
`parcel_number` it takes a few milliseconds at most:

```sql
CREATE INDEX tracking_event_parcel ON tracking_event (parcel_number);
```

The rows and the index stay while the container does, also for a run without the profile; `docker compose down -v`
removes them, with every other row the containers hold. The test profile and the demo never load them.

## The automated UI suite (`src/test`)

The Playwright tests and every test that boots a Spring context live here, all in `*IT`
classes, so they run under failsafe at `verify`. `mvn test` runs nine plain unit test classes
here. `ColourVisionTest` checks the contrast arithmetic `ComponentPrimitiveIT` measures with.
`RefusedPortTest` checks the refused port that tests of an unreachable service connect to.
`ComposeImagesTest`: every image in `compose.yml` must carry a tag past its major version. The
ITs read their images from that file (`integration/TestImages`). `ScenarioCatalogueTest` checks
the hub's catalogue, `ConfirmationMailerTest` a mail send without a mail server, `PoisonGateTest`
the poison message's gate, `DemoProfileSecretsTest` and `DemoLogFileTest` the demo profile's
passwords and log rolling, and `PetClinicPlaywrightVersionTest` that the PetClinic demo pins the
same Playwright version.
The ITs activate the `test` profile, which swaps PostgreSQL for in-memory H2 and disables
Docker Compose, so the suite needs neither Docker nor network access, except in sixteen classes.
It also sets `app.messaging.enabled=false`, so no Kafka or mail bean exists and the hub leaves
the messaging cards out.
`MultiDataSourceTraceIT` and `RedisTraceIT` start MySQL and Redis through Testcontainers and
need Docker. `SqlStudioDatabasesIT` starts PostgreSQL and MySQL without the app, `SqlStudioPlansIT`
with it and its dashboard, and `CalendarBoundTimesIT` a PostgreSQL without the app.
`ProfileLookupTraceIT`, `ProfileBannerIT` and `ScenarioWalkIT` start go-httpbin the same way.
`CheckoutTraceIT` starts go-httpbin as the payment service, with Kafka and Mailpit, and
`CartTraceIT` starts it as a shipping service that refuses.
`ReturnRefundIT` starts Kafka and Mailpit.
`GoodsReceiptIT` starts PostgreSQL and MySQL and runs the app on both.
`LargeDataIT` starts PostgreSQL and runs the app on it with profile `large-data`, seeding 20,000 parcels.
`MessagingIT`, `MessagingHubIT`, `CheckoutTraceIT` and `ReturnRefundIT` switch messaging on against Kafka and Mailpit,
which they share through `integration/MessagingSidecars`. `DemoProfileIT` runs the `demo` profile against all six
sidecars. The test profile leaves
`app.profile-service.url` blank, so no other test makes an outbound profile call. The
Playwright browser is described below. Under the test profiles the inventory is a second H2 in
`MODE=MySQL`, migrated by the same Liquibase changelog.

```bash
mvn -pl peekaboot-testing-app -am verify                       # the whole suite
mvn -pl peekaboot-testing-app verify -Dit.test=<Class>         # one *IT class
```

The integration tests under `integration/` that run on the shared context extend
`TestingAppITBase`. It carries `@TestingAppTest` (the `test` profile on a random port) and hands
each test `api`, the `PeekabootApi` over that port, and `traces`, the `TraceApiClient` beside
it. A class that needs a context of its own redeclares `@SpringBootTest` over the base.

This module is not published to Maven Central (`maven.deploy.skip`).

### Page objects and helpers (`ui/`)

`PlaywrightTestBase` binds three page objects to each test's page: `toolbar` (the dev
toolbar's shadow root: `traceId`, `awaitTraceTracked`, `awaitMetrics`, `awaitStatus`,
`openOverlay`), `overlay` (the trace-detail overlay: `awaitOpened`, `awaitTrace(id)`,
`awaitLoaded`, `openTab`, `awaitClosed`) and `dashboard` (the tab strip: `openTab(id)` waits
for the tab's own data, `openTracesTab`, `awaitListedTrace(id)`, `openListedTrace(id)`,
`selectedTab`, and `kvValue`/`awaitKvValue` for a `.pk-kv` row found by its key). Every
shadow-root lookup goes through them; a test never spells
`document.getElementById(...).shadowRoot` itself. The base also offers
`openDashboard(hash, readySelector)`, `dashboardUrl(hash)` for a test that navigates there
itself, `openTraceDeepLink(traceId)`, `awaitTrace(traceId, jsPredicate)` and
`awaitListedTrace(query, jsPredicate)` (see `docs/TESTING.md`, *Isolation in shared Spring
contexts*), `seedAnHttpTrace()` and `openTracesTabWithATrace()` for a test that needs a trace of
its own, `openPageThatLogsAnError()` for the persons page that logs an ERROR (`/persons?error=true`)
once its trace carries the log, `importModule(path, expression)` to evaluate an
expression over an ES module imported into the blank fixture page, `serveWithCsp(urlGlob,
policy)`, `parkFirst(urlGlob)` and `loseFirst(urlGlob)` to hold back or abort the first request
for a route, and `emulateOsColorScheme(scheme)`.

Geometry assertions sit behind the bundled webfont. `Fonts.awaitReady(page)` is awaited by
`openDashboard`, `openPersonsPage` and `overlay.awaitLoaded()`, the three points a surface
first becomes measurable, so a measurement never lands on the system fallback while the face
is still loading and passes anyway.

The trace store is shared with every class in the suite, so a test pins its own trace: it
triggers a request, takes the id from the toolbar (or from `TraceApiClient.get(path)` under
`integration/`, which reads the `Server-Timing` header) and waits for that id, never for
whichever trace happens to be listed first.

### Playwright browser (UI tests under `ui/`)

The `PlaywrightTestBase`-derived tests drive a real headless browser: Chromium, unless
`-Dpeekaboot.it.browser` names `firefox` or `webkit`. The first time `Playwright.create()`
runs on a machine, the Playwright Java driver downloads the build it needs into
`~/.cache/ms-playwright`. No manual step is required as long as the machine has network
access. A first
`mvn -pl peekaboot-testing-app verify -Dit.test=DashboardShellIT` on a clean machine
downloads the browser on its own and then runs the tests.

If the automatic download does not happen (`PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD` is set, say,
or the cache was wiped), install the browser explicitly with Playwright's own CLI, run
through the `exec-maven-plugin`:

```bash
mvn -pl peekaboot-testing-app exec:java \
  -Dexec.mainClass=com.microsoft.playwright.CLI \
  -Dexec.classpathScope=test \
  -Dexec.args="install chromium"
```

`-Dexec.classpathScope=test` is required. The `playwright` dependency is test-scoped, and
without this flag `exec:java` cannot find `com.microsoft.playwright.CLI` on its default
(compile/runtime) classpath. Name `firefox` or `webkit` in `exec.args` for the other
engines; they can be listed together.

Do not add `--with-deps` to `exec.args` unless you can `sudo` without a password. It tries
to `apt-get install` OS-level shared libraries for every Playwright-supported browser and
fails outright in a sandboxed or non-root shell. Plain `install chromium` only downloads
the browser binary and does not need root. On a fresh machine missing an OS library
(`libwoff2dec.so.1.0.2` was the one observed here), Playwright prints a non-fatal "Host
validation warning" at the start of the test run. It does not affect headless Chromium
runs. WebKit is the engine that does need those libraries on Linux, which is why the
nightly cross-browser workflow installs with `--with-deps`.

CI (`.github/workflows/build-on-push.yml`) caches `~/.cache/ms-playwright` keyed on the
`playwright.version` property in this module's pom, on the runner's OS release and on the
engines it installs, so the download only happens when Playwright or the runner image's
Ubuntu release changes. The release is in the key because Playwright ships a separate WebKit
build per Ubuntu release under the same directory name.
`.github/workflows/cross-browser.yml` runs the suite on all three engines, nightly and before
every release, and does
install with `--with-deps`: GitHub-hosted Ubuntu runners have passwordless `sudo`, and
WebKit does not start without those libraries.
The nightly skips a night when nothing outside `peekaboot-petclinic/`, the `spring-petclinic`
pin, `docs/` and top-level `*.md` changed since its last run that ran the engines; a manual
dispatch always runs.

## Screenshot capture (`ScreenshotCapture`)

`src/test/java/.../ui/ScreenshotCapture.java` photographs every dashboard tab, the
trace-detail overlay, the dev toolbar and Peekaboot's error page, in both light and dark
themes, for the peekaboot.org website. It is a tool, not a test (its one assertion is that
a file was written for each of the canonical names below), and is deliberately not named
`*Test`, so surefire's default includes never pick it up and a normal `mvn test` never
runs it or touches Docker. It is Maven-only. The Gradle build has no task that includes
it, because Gradle's `--tests` filter cannot widen the `*Test`/`*IT` includes the way
surefire's `-Dtest` does.

```bash
mvn -pl peekaboot-testing-app -am test -Dtest=ScreenshotCapture \
    -Dsurefire.failIfNoSpecifiedTests=false \
    -Dpeekaboot.screenshots.out=/absolute/path/to/output/dir
```

`-am` builds the other reactor modules rather than resolving them from the local
repository, which may hold an older install and would then photograph that code.
`-Dtest` applies to every module `-am` pulls in, and only this one has the class, hence
the second flag.

It runs under the `screenshots` profile (`application-screenshots.yml`), which points at
the real PostgreSQL container from `compose.yml` with Flyway on. The inventory DataSource
keeps `application.yml`'s MySQL from the same file, which Liquibase migrates. So the Flyway,
Liquibase, Config, Environment and Traces tabs all show genuine content instead of an empty
in-memory H2 state. Docker must be running. The profile is declared `inheritProfiles = false` because
`PlaywrightTestBase` carries `@TestingAppTest` and with it `@ActiveProfiles("test")`, whose H2 settings would otherwise
win. The Lifecycle tab is photographed against a seeded run history
(`LifecycleHistoryFixture`, shared with `LifecycleTabIT`), since a JUnit launch has storage
off and would otherwise show the application's own run as the tab's only row. Insights is
captured last, once its ring holds a dozen level-0 samples, about two minutes at the
default 10s interval, so a chart shows a real line instead of a first point. Expect a run
to take a few minutes.

SQL Studio has a test method of its own after the others. It adds 4,992 orders so that the plan
has a finding, and removes them when its images are taken. Orders that a killed run left behind
are removed before the first image. `-Dtest='ScreenshotCapture#captureSqlStudio'` takes these
images alone.

The output directory is required (the tool refuses to guess) and is created if missing. A
successful run writes every surface in light and dark: one shot per dashboard tab, the plan of a
query in SQL Studio, the trace-detail overlay's Spans and Queries views, the Spans view of a
request that hands work to an `@Async` task, the collapsed toolbar, the error page for `/boom`,
and a revealed counterpart of the Environment and Config tab shots. The revealed pair shows the
`spring.datasource.password` fixture after the "Show secrets" control is clicked. See
`ScreenshotCapture.MASKED_GROUP_HEADER_SELECTOR`'s doc comment for exactly which group that
is and is not, and why.

Widening that scope is a security decision, not a cosmetic one. The one revealed value is
safe to publish because it is a placeholder already plaintext in this repository
(`compose.yml`, `application-screenshots.yml`). That reasoning covers no other group, and
never `systemEnvironment` or `systemProperties`, which are read from whatever machine runs
the capture and can carry real usernames, paths, hostnames or credentials. Before revealing
another group, confirm that every value in it, not only the one being added, originates in
a file already committed here. When in doubt, don't click it.

The Overview tab has the same problem without a click. It renders the OS user with its uid
and gid, the pid, the whole parent-process chain and every non-local IP address with its
reverse-resolved hostname, all read from the capture machine. `ScreenshotIdentityScrub`
replaces those rows with placeholders before the Overview shot, and
`ScreenshotIdentityScrubIT` pins its selectors against the real DOM. The failure it guards
against is silent: a renamed row would leave the capture green and the real value in the
published image. Anything else that starts photographing the host belongs in that scrub,
not in a note asking the next person to remember.

The tool's file names are canonical and follow the dashboard's own tab ids:
`dashboard-<tab>-<theme>.png` (`overview`, `insights`, `lifecycle`, `traces`, `meters`,
`sql-studio`, `environment`, `flyway`, `liquibase`, `loggers`, `config`, `scheduled-tasks`),
`dashboard-sql-studio-plan-<theme>.png` (the tab scrolled to the plan of a query),
`dashboard-<environment|config>-revealed-<theme>.png`, `trace-detail-<theme>.png`,
`trace-detail-queries-<theme>.png`, `trace-detail-sql-<theme>.png` (the Spans tab with one
query opened, formatted and with its parameters substituted), `trace-detail-async-<theme>.png`,
`toolbar-collapsed-<theme>.png`, `toolbar-bar-<theme>.png` (a 2x close-up of the bar's request
and metrics, cut off after its last stat) and `error-page-<theme>.png`. The toolbar pair
is captured from one page load, so the close-up's numbers are the collapsed shot's; copy
the two to the website together. The website's
`assets/img/screenshots/` carries these names verbatim. When a tab id changes here, the
site's files and `<img>` references are renamed to match, never the other way around.

`docs/images/dashboard.png` at the product repo root is a byte-identical copy of this
tool's `dashboard-overview-light.png` output, checked into the website repo's
`assets/img/screenshots/`. Regenerate both together when re-running this capture.

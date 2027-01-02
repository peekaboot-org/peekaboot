## 1.8.0

### Upgrading from 1.7.0

- **A local run has a SQL Studio tab that can change data.** On a local run of a servlet application
  with a `DataSource`, the dashboard can now run any SQL statement on the application's own
  connection pool. Results are not masked. The dashboard asks for no password on a local run by
  default, so every program and every user on the machine can read and change the data. Set
  `peekaboot.sql-studio.enabled=false` to turn it off. It is off on a test and on a deployment
  unless that property is `true`.
- **Query counts and `SLOW_QUERY` cover SQL alone.** Both included every call to Redis, MongoDB or
  any other store that is not SQL, so a request that read the cache reported queries it never ran.
  `summary.counts.queries.count` is now the SQL count, and the new `commandCounts` beside it maps
  each other store's name, such as `Redis`, to its commands. The toolbar and the Traces list show
  them apart, as in `12 queries 31ms` and `4 Redis commands`. A slow store command no longer raises
  `SLOW_QUERY`, while one that a span repeats still raises `REPEATED_QUERY`. A client or an alert
  that relied on the old count must add the two.
- **JDBC statements are served under their connection.** datasource-micrometer records a statement,
  its result set and its generated keys beside the connection span they ran on. The span tree in
  `/peekaboot/api/traces/{id}` and the Spans tab now put them under that connection. A span that
  fits no connection, or more than one, stays where it was recorded. Self times and query counts are
  unchanged. A client that looks for statements beside the connection must look among its
  `children`.
- **Spans, hotspots and trace summaries have new keys.** A span in `/peekaboot/api/traces/{id}`
  carries `callType`, `call`, `label`, `target` and `dataSource`, and its `statement` carries
  `incomplete`, `true` where part of the statement's text is missing. A trace summary carries
  `rootLabel`, and a hotspot `label` and `target`. `name` and `rootOperation` are unchanged. A
  client that rejects unknown keys must accept them.
- **Traces can carry a new issue type, `CONNECTION_HELD`.** It marks a connection the application
  held for at least `100ms` without using it, so an unchanged application can show new warnings. It
  appears in a span's `issues`, with `dataSource`, `heldMs`, `unusedMs` and `callSpanIds`, and as a
  key of `issueCounts` in `/peekaboot/api/routes`. A client that rejects unknown issue types must
  accept it. `TraceIssue` is sealed and permits the new `ConnectionHeldIssue`, so an exhaustive
  `switch` over it must handle the new case. Raise `peekaboot.tracing.held-connection-threshold` to
  see fewer.
- **A trace records the address of a caller on a private network.** `data.httpExchange.request` in
  `/peekaboot/api/traces/{id}` has a `peerAddress`, the address of the connection where that is
  loopback or private, and `null` otherwise. Its `forwardedFor` holds the addresses of the
  `X-Forwarded-For` chain, public ones included, and stays empty while that header is on
  `peekaboot.masking.request-headers`. Peekaboot looks up the callers' names in DNS for the new
  Systems tab. Set `peekaboot.reverse-dns.enabled=false` to turn every lookup off. A client that
  rejects unknown keys must accept both.
- **The machine's addresses carry every DNS name and no longer wait for them.** Each entry of
  `runtime.machine.networkAddresses` in `/peekaboot/api/actuator/all/insights` has `names`, every
  name DNS gives the address, and `shared`, `true` for an address with more than ten names, which is
  served without them. `hostname` is the first name. The names arrive in the background, so an early
  answer has none, where 1.7.0 waited up to a second. A client that needs them must ask again, and
  one that rejects unknown keys must accept both.
- **Health answers and `/api/features` have new keys.** Each component in `/peekaboot/api/health`
  has `timedOut`, `true` for a check still running at `peekaboot.health.timeout` and for a composite
  with such a child. Each data source's `connection` has a `poolName`, `null` where the name is
  unknown or HikariCP generated it. `/peekaboot/api/features` has `health` and `sqlStudio`, `true`
  where the dashboard has the tab. A client that rejects unknown keys must accept them.
- **A bind value without a literal form says so.** The trace view and `parameters` show an array, a
  LOB, a stream or a driver's own object as its class's text in quotes. That text now ends with `/*
  not a literal */`. A client that compares such values must expect the comment.
- **The dashboard's access check covers the application's own handler mappings.** An application
  that declares a `RequestMappingHandlerMapping` of its own, or a controller that extends one of
  Peekaboot's, serves Peekaboot's API through it too, for example under a path prefix. Those answers
  came without the guard's sign-in on a deployment, and to other machines on a local run. They now
  need the sign-in, or get a `403` on a local run, so a client that read the API there must sign in.
  The bean `peekabootDashboardAccessConfigurer` is now `peekabootDashboardAccessInterceptor`, a
  `MappedInterceptor`. An application that overrides it must use the new name and type.
- **JDBC objects get a plain JDK proxy, which costs less per query.** While Peekaboot is on in a
  servlet application, it sets `jdbc.datasource-proxy.type` to `PROXY`, where datasource-micrometer
  built a Spring AOP proxy for every JDBC object. Spring AOP can then no longer unwrap the
  DataSource. An application that needs this, such as Spring Cloud's refresh of a Hikari DataSource
  ([datasource-micrometer#99](https://github.com/jdbc-observations/datasource-micrometer/issues/99)),
  sets `jdbc.datasource-proxy.type=SPRING_PROXY`. A non-servlet application keeps `SPRING_PROXY`.
- **Trace records take more arguments.** `SpanNode` gains `callType`, `call`, `label` and `target`
  after `asyncEntry`, `TraceSummary` gains `rootLabel` after `rootOperation`, and
  `TraceSummary.Hotspot` gains `label` and `target` after `name`. `TraceSummary.QueryCounts` gains
  `commandCounts` after `count`, `SqlStatement` gains `incomplete` as its last component,
  `TraceTree` gains `truncated` after `interrupted`, and `TraceData` gains `runEnded` after `run`.
  `RequestCompletedEvent` and `HttpRequest` gain `peerAddress` and `forwardedFor` at the end. An
  application that creates any of these itself must change its call. `DbSpans.isQuery` is gone,
  replaced by `isDatabaseCall` for every call to a database, `isSqlQuery` for SQL and
  `isStoreCommand` for the rest.
- **Trace services take more arguments.** `TraceResources` and `TraceInsightsService` take a
  `CallTargets` and then a `SystemCatalogues` at the end, and `TraceStoreEventListener` a
  `TrafficFeed`. An application that creates any of these itself must pass the starter's
  `CallTargets`, `SystemCatalogues` and `LiveTraffic` beans. `CallTargets.NONE`,
  `SystemCatalogues.NONE` and `TrafficFeed.NONE` stand for none, and the Systems tab then has no
  live numbers. `TraceListParameters` gains `callType` after `rootActionType`, then `system`,
  `failedSystem`, `consumedFrom`, `failedConsumedFrom` and `run`. `LogSearchParameters` gains
  `traced` after `traceId`.
- **Health and runtime types take more arguments.** `HealthReportService` takes a
  `HealthCallHistory` last, `HealthController` a `HealthHistoryService` second, and
  `HealthReport.Component` and `HealthResponse.ComponentDescriptor` gain `timedOut` after
  `durationMs`. `DataSourceConnection` gains `poolName` after `dataSource`, and
  `DataSourceConnections` takes the function that names a pool third. `Features` gains `health` and
  `sqlStudio` after `lifecycle`, and `ToolbarDataProvider` takes `boolean sqlStudio` last.
  `NetworkAddress` gains `names` and `shared` at the end, and `RuntimeMapper`,
  `ActuatorInsightsMapper` and `ActuatorInsightsService` take a `ReverseDns` last. An application
  that creates any of these itself must change its call and pass the starter's beans. Without the
  context's `HealthCallHistory` bean the Health tab stays empty.

### New

- **A Systems tab shows what the application talks to.** One table lists what comes in: the HTTP
  requests with their busiest routes and callers, the brokers it consumes from and its scheduled
  tasks. The other lists every system it is configured for or called, such as databases, Redis,
  Kafka and HTTP services. Each row has its calls, errors and p95, and every number links to the
  traces behind it. A configured system without a call reads `idle`, and a mail server reads `no
  traced calls`, since Spring Boot traces no mail. A run picker shows an earlier run, whose numbers
  come from its stored traces alone.
- **`GET /peekaboot/api/systems` serves the same view.** `window` picks `15m`, the default, `24h` or
  `run`, the whole time since the application started. `run` takes the start of an earlier run
  instead, as `TraceSummary.run` names it. Each row carries the `/peekaboot/api/traces` query that
  lists its traces. An HTTP service read from a configuration key shows the key and the URL's
  scheme, host and port, without the path, which can hold a token. Calls made while answering a
  request Peekaboot never records, such as a health probe on `/actuator/health`, are not counted.
- **The Systems tab names the callers.** A caller is the first address of the `X-Forwarded-For`
  chain where that header is unmasked, and the address of the connection where that is loopback or
  private. Every other caller counts as an external client. Behind a forward-headers strategy, the
  end user's address is not recorded in place of the connection's. The names come from DNS in the
  background and fill in as they arrive.
- **The trace list filters by system, run and call type.** `GET /peekaboot/api/traces` takes
  `system` for the traces that hold a call to it, `failedSystem` for a failed one, `consumedFrom`
  and `failedConsumedFrom` for messages received from a broker, and `run` for one run.
  `callType=SQL,DATA_STORE` lists the traces with a span of either type. The filters combine by AND.
  A malformed `run` and an unknown call type are refused with a `400`. The Traces tab has a chip for
  each call type, and its link keeps the choice.
- **The Spans tab says what each span did and which system it called.** Each span is an incoming
  request, an outgoing call, SQL, a data store call, a message, background work or app code, with a
  colour and an icon of its own in place of the colour by span kind. A row names the system beside
  its label, as in `SELECT customer_order` beside `orders-db` or `http GET` beside
  `profile-service`, and drops the name where it does not fit. Pressing a type in the legend shows
  only its spans and the ones leading to them. The link keeps that choice.
- **A span's details name its call target.** "Peekaboot's reading" shows the URL, path and query of
  an outgoing call, the host, database and data source of a query, or the destination of a message.
  Secret values in a URL are masked. A value that comes from the application's configuration instead
  of the span says so. What the span itself recorded is listed apart from it. In the API this is
  `call`, where each value has an `origin` of `SPAN` or `CONFIGURATION`.
- **A connection held while nothing uses it is flagged as `CONNECTION_HELD`.** The warning sits on
  the connection's span when it was unused for `peekaboot.tracing.held-connection-threshold` at a
  stretch, `100ms` by default. Only the longest stretch counts, so many short gaps raise nothing.
  Typical causes are a call to another service inside `@Transactional`, slow work in a transaction,
  and `spring.jpa.open-in-view=true`, Boot's default, which keeps the connection until the request
  ends. The issue links to the calls made in that stretch.
- **SQL Studio runs SQL on the application's data sources.** It runs one statement at a time per
  data source and shows up to 1,000 rows. Each statement runs in a transaction of its own and is
  rolled back unless "Commit changes" is ticked. A change to a table without transactions, such as a
  MyISAM table, stays, and the tab says so. `peekaboot.sql-studio.timeout`, `30s` by default,
  cancels a statement that takes longer.
- **SQL Studio explains a statement.** "Explain" shows the plan on PostgreSQL and on MySQL from 8.3
  as a tree with findings, such as a scan that discards most rows. Older MySQL versions, MariaDB and
  H2 show the database's own text. "Explain with real timings" runs a query on PostgreSQL or MySQL
  from 8.3 and adds the measured rows and times. MySQL explains no statement that changes rows.
- **A captured query opens in SQL Studio.** "Open in SQL Studio" on a trace's query puts the
  statement and its bind values into the editor, selects the data source it ran on and runs nothing.
  A value that is masked, cut or not certain stays a `?`. The values need
  `peekaboot.tracing.bind-parameters.enabled`, the default on a local run.
- **A Health tab charts the calls to `/peekaboot/api/health`.** It plots every call of the last 24
  hours by its duration and lists them with their status, HTTP code and the checks that ran slow.
  "Slow from" sets the threshold to 500 ms, 1 s or 5 s, and "Show" keeps all calls, the problems or
  the slow ones. Opening a row shows every component with its details. The history is kept in memory
  and starts empty after a restart.
- **`GET /peekaboot/api/health/history` lists those calls.** It answers the calls of the last 24
  hours, at most 10,000, newest first, and takes `since`, `until`, `limit` (default `100`) and
  `cursor`. `/peekaboot/api/health/history/{id}` returns one call with every component and its
  masked details. It answers `404` for a call that is no longer kept.
- **The Overview tab lists every DNS name of the machine's addresses.** An address with several
  names shows them all, as in `10.0.0.5 (app.example, app.internal)`. Where DNS knows no name, the
  one the hosts file gives shows.
- **The log search can keep or leave out the lines inside a trace.** `GET /peekaboot/api/logs` takes
  `traced`: `true` lists only lines inside a trace and `false` only those outside any. Together with
  `traceId` it answers `400`.

### Fixed

- **Masking covers a very long name.** When a parameter or header name was longer than 4096
  characters and its sensitive word, `password` for one, came after the point where Peekaboot cuts
  it, the value could show unmasked under the shortened name. This affected query and form
  parameters and the request and response headers. The value is now masked by the whole name.
- **A date or time bound with a `Calendar` shows in the `Calendar`'s time zone.** A query's bind
  parameters showed it in the JVM's. Where the two offsets differ, the value names its own, as in
  `'2026-09-29T09:00' /* UTC+00:00 */`. Hibernate binds this way when `hibernate.jdbc.time_zone` is
  set. A `java.sql.Time` now also shows its milliseconds.
- **A search with LIKE shows its whole statement.** Spring Data ends each LIKE of a derived query
  such as `findByNameContaining` with `escape '\'`. In plain JDBC mode, and where the OpenTelemetry
  instrumentation could not parse the statement, everything from the first such backslash on showed
  as one `?`. The statement now shows to its end, and it counts toward a `REPEATED_QUERY` issue.
- **The Queries tab names a Redis command.** A Redis call without a recorded statement was listed as
  "Unknown query". It now shows the command, such as `GET` or `SET`. A Redis statement no longer
  offers the SQL controls such as "Copy SQL".
- **Async work keeps the trace's time scale unless it runs outside it.** The Spans tab drew every
  background task's rows on the task's own scale, so a 5ms query under a 5ms task read 100%. Rows
  now use the trace's scale and percentages. A task that runs past the trace's chart is still drawn
  on its own window, and its rows say `scaled to async work`.
- **The Insights rate and average of a meter stay in step.** Each was read at its own instant, so a
  call that landed between the two reached the average one sample before the rate. The next sample
  then showed a rate without an average. Both now come from one reading.
- **A tab of the trace view opens at its top.** Opening another tab kept the scroll position of the
  one before, so Queries could open in the middle of its list. A tab now starts at its top and comes
  back where you left it.
- **The dashboard's tab bar scrolls to the open tab.** In a window too narrow for all tabs, a link
  to one further right, or moving there with the keyboard, could leave its name outside the bar or
  cut off.

### Performance

- **A configured dashboard password no longer slows startup.** Peekaboot hashed
  `peekaboot.security.password` while the application started. It now does so on the first sign-in,
  which takes that much longer.
- **Masking and stack traces take less work.** Peekaboot masks each query parameter once per request
  where it did so repeatedly, and checks names and values against its rules in fewer passes. The
  Traces list folds each stack trace once per row.

## 1.7.0 - 2026-12-19

### Upgrading from 1.6.0

- **A deployment with the guard on needs `peekaboot.security.password`.** On a deployment,
  where Peekaboot's guard is on by default, startup now stops with a failure analysis when the
  password is not set. 1.6.0 generated one and printed it to the application log. A password
  stored by an earlier run no longer counts, and a container or a Testcontainers run with
  `peekaboot.enabled=true` is a deployment too. Set `peekaboot.security.password`, for example
  from `PEEKABOOT_SECURITY_PASSWORD`, or set `peekaboot.security.enabled=false` and protect the
  dashboard with your own security.
- **A password that contains `${` stops startup.** With the guard on, such a value is refused on
  every launch, local runs and tests included. Peekaboot cannot tell a real password from the
  text Spring Boot leaves of a placeholder whose variable is not set. Change a password that
  contains `${`, and make sure a placeholder such as `${PEEKABOOT_PASSWORD}` resolves.
- **The tracing thresholds are durations under new keys.**
  `peekaboot.tracing.slow-trace-threshold-ms`, `slow-span-threshold-ms`,
  `very-slow-span-threshold-ms` and `slow-query-threshold-ms` are now
  `peekaboot.tracing.slow-trace-threshold`, `slow-span-threshold`, `very-slow-span-threshold` and
  `slow-query-threshold`. The old keys are ignored without a message, so the defaults apply until
  you rename them. A bare number still reads as milliseconds, and `1s` works. Rename the keys.
- **The tracing thresholds are validated.** Each value must be at least `1ms`, where `0` and
  negative values were accepted, and a very-slow span threshold below the slow one stops startup.
  The Config tab and `configprops` show a threshold as an ISO duration such as `PT1S`, while
  `/api/features` keeps milliseconds. Correct any value that is now refused.
- **The async and event-listener switches take `.enabled`.** `peekaboot.tracing.async` is now
  `peekaboot.tracing.async.enabled`, and `peekaboot.tracing.event-listeners` is now
  `peekaboot.tracing.event-listeners.enabled`. An old plain value stops startup with Spring Boot's
  binding report, in a property file and in the environment variables `PEEKABOOT_TRACING_ASYNC`,
  `PEEKABOOT_TRACING_EVENTLISTENERS` and `PEEKABOOT_TRACING_EVENT_LISTENERS`. A blank
  `PEEKABOOT_TRACING_ASYNC=` is ignored, and so is an old value next to the new key. Rename the
  keys.
- **The Insights persistence settings moved under `storage`.**
  `peekaboot.insights.persistence.interval` and `peekaboot.insights.persistence.max-age` are now
  `peekaboot.storage.insights.interval` and `peekaboot.storage.insights.max-age`. The old keys are
  ignored without a message, so the defaults apply. Rename them if you set either.
- **`peekaboot.remote-access.enabled` is removed.** The key is ignored, so a local run that used
  it to open the dashboard to other machines answers them with a `403` again. Set
  `peekaboot.security.enabled=true` to let other machines in behind a sign-in. A local run whose
  own Spring Security reads the `Authorization` header, such as HTTP Basic or a bearer token,
  conflicts with Peekaboot's guard, and another machine reaches it only through an SSH tunnel.
- **A Dev Container or Codespaces run counts as a local run.** An application started from VS
  Code inside a Dev Container (`REMOTE_CONTAINERS=true`) or in a Codespace (`CODESPACES=true`)
  now gets the local defaults, with no guard and a dashboard that answers only `localhost`.
  Whoever opened it through a published port, a `-p` mapping or a `*.app.github.dev` address
  with a guard password now gets a `403`. Set `peekaboot.security.enabled=true` and a password
  to let them in. An application that the container's entrypoint or `docker compose up` starts,
  that a `docker exec` shell starts, or that runs as a packaged jar in a devcontainer stays a
  deployment.
- **SQL bind values are off on a deployment.** `peekaboot.tracing.bind-parameters.enabled` is on
  for a local run and a test and off on a deployment, so a statement shows without its values
  there, and an application that exports its traces no longer sends them. The database product
  tag stays. A value you set wins on every launch: set `true` to record bind values on a
  deployment again, or `false` to keep them off a local run.
- **The error page withholds exception detail behind Peekaboot's guard.** With the guard on, on
  a deployment or a local run, the error page shows a visitor the status and the path only,
  where 1.6.0 showed the exception, its message and its stack trace to anyone. The armed
  banner's error-page line is now INFO, where it was a WARN, so an alert on that WARN stops
  firing. With your own `DashboardAccess` in front the WARN stays and your rule decides the
  detail. Read the exception in the request's trace in the dashboard.
- **A browser signs in at the dashboard root only.** With the guard on, a page load of any dashboard
  path but `/peekaboot/` itself is sent to `/peekaboot/?to=<path>` and returns to its page, hash
  included, after the sign-in. `to` takes only a path under the dashboard, and any other value opens
  the dashboard. Bare `/peekaboot` redirects to `/peekaboot/` without a challenge. A script or API
  call the browser makes gets a `401` without `WWW-Authenticate`, so an application page with the
  dev toolbar raises no sign-in dialog; a request without `Sec-Fetch-Mode`, such as curl's, is
  challenged as before. Open `/peekaboot/` to sign in.
- **`DashboardAuthenticationFilter`, `CredentialsAccess` and `InsightsService` take another
  argument.** The first two take a `PeekabootPaths` as their last argument, and `InsightsService`
  takes a `PeekabootProperties.Storage.Insights`. `SecurityPosture.armed` takes seven arguments
  where it took six: its fifth `boolean` now means that error detail is withheld, and a new sixth,
  `tracingOn`, comes before the zone. `DashboardAccess` gains a default method,
  `permitsExceptionDetail`, which follows `permitsDebugDetail` unless a rule answers it. An
  application that creates any of these itself must change its call and pass the beans of the
  starter.
- **The properties classes lost the old accessors.** The four `get*ThresholdMs` and
  `set*ThresholdMs` pairs of `PeekabootTracingProperties` are now `getSlowTraceThreshold` and its
  three siblings, with setters, all of type `Duration`. `isAsync` and `isEventListeners` are
  `getAsync` and `getEventListeners`, which return `Async` and `EventListeners`.
  `PeekabootProperties.RemoteAccess`, `getRemoteAccess`, `setRemoteAccess`,
  `InsightsProperties.Persistence`, `getPersistence`, `setPersistence`, `resolvePersistenceMaxAge`
  and `SecurityPosture.remoteAccessOnALocalRun` are gone. Code that reads or sets them must use the
  new members.
- **`ToolbarDataProvider` takes a `MaskingEngine`.** Its public constructor gained it as the
  second argument, with no overload. An application that creates it itself must change its call
  and pass the `peekabootMaskingEngine` bean, so the toolbar masks the path like every other
  surface.
- **A JDBC connection span's self time is its pool wait plus the time after its last commit or
  rollback.** A `connection` span counted the whole time it was held as its own, and hid the work of
  the span that held it. Its self time is now the wait for the pool, up to its `acquired` event,
  plus the tail after the last commit or rollback; the time inside the transaction, apart from its
  statements, counts for the span that held the connection. `selfMs`, `summary.hotspots` and
  SLOW/VERY_SLOW move from `connection` spans to the code that ran the transaction, and the Slow
  bucket is unchanged. A client that reads hotspots must look at the span that held the connection.
- **A repeated query is read from the span that ran it, past its connection span.**
  datasource-micrometer can record a statement under its `connection` span. REPEATED_QUERY sat on
  that `connection` span and now sits on the span that ran the statements, so a loop that opens a
  connection for each query now raises it. Before, each connection held a single query and none
  reached the threshold. A client that read the issue from a `connection` span finds it on the
  parent.
- **A synchronous request that fails with an exception shows the server's own ERROR line.** The
  line `Servlet.service() for servlet [...] threw exception` was kept as an untraced log. It now
  belongs to the failed request's trace, so `counts.logs.errorCount` and the `ERROR_LOG` reason
  appear on those traces and the untraced log count drops. The trace's `cause` and the Errors
  bucket are unchanged, and `/api/errors` still counts each failure once.
- **`RequestCaptureFilter` and `PeekabootLogbackAppender` take a `FailedRequestThrowables`.**
  Their public constructors gained it as the last argument, with no overload. An application
  that creates either itself must change its call and pass the `peekabootFailedRequestThrowables`
  bean, so the filter and the appender share it.
- **The API has a new issue type, severity and unit.** Issues can be of type
  `VALIDATION_FAILED`, with severity `info` and unit `errors`, and each row of `/api/routes` has a
  `VALIDATION_FAILED` key in `issueCounts`. A client that rejects unknown enum values or keys must
  accept them. The handler span's `peekaboot.validation.*` tags reach the application's own
  OpenTelemetry exporters.
- **A static asset that loads leaves no trace.** A request Spring's static resource handler
  answers below 400, a `304 Not Modified` included, is no longer recorded: no spans, no request,
  no log lines and no `Server-Timing` header. Swagger UI's assets are among them. A missing
  asset's 404, or any other failure, is still recorded, and so is a controller request that
  forwards to a static file. The application's own OpenTelemetry exporters still receive the
  server span of every static-resource request, tagged `peekaboot.static-resource`. A client that
  counted asset requests in Peekaboot must read them from its own exporter.
- **Static-resource routes lose their successful requests.** `/api/routes` no longer counts the
  successful requests of routes such as `/**`. Read static-resource traffic from the server span
  your own OpenTelemetry exporter receives, tagged `peekaboot.static-resource`.
- **A static HTML page gets the dev toolbar's idle bar.** It follows the page's `fetch` calls, as it
  does on Swagger UI. Set `peekaboot.dev-toolbar.enabled=false` to remove the toolbar from every
  page.
- **A statement the JDBC instrumentation cannot parse shows its SQL, literals masked.** Under the
  OpenTelemetry convention, a plain (non-prepared) statement the instrumentation cannot parse,
  such as `TRUNCATE … RESTART IDENTITY`, showed no statement, and its span was named after the
  database. Every stored-procedure call showed none either, since the convention records no text
  for it. Both now show their SQL with every string, number, hex and dollar-quoted literal
  replaced by `?`, and their `statement` in the API is no longer `null`. A script that
  expected no statement on these spans must accept one.
- **An unparsed statement's span is named after its first keyword where the instrumentation named
  none.** The keyword also becomes `db.operation.name`, and the span carries the masked text as
  `peekaboot.db.query.text`, which the application's own OpenTelemetry exporters send on. A
  stored-procedure call keeps the name the instrumentation gave it, such as `CALL pk_note`. Where a
  literal's end is unclear, such as at a backslash inside a quoted string, the rest of the statement
  shows as one `?`, tagged `peekaboot.db.query.masked-to-the-end`, and a statement over 16,000
  characters ends in one `?` within that length. A statement tagged that way never counts toward a
  REPEATED_QUERY issue. Match on the keyword where you matched a span named after the database.
- **Plain JDBC mode masks SQL literals too.** Without `datasource-micrometer-opentelemetry`, a
  statement's `jdbc.query[N]` tags showed its literals as written, on the dashboard, in the API and
  to your exporters. Every string, number, hex and dollar-quoted literal now reads `?`, as under the
  OpenTelemetry convention. Where a literal's end is unclear, the rest of the statement reads as one
  `?`, and a statement over 16,000 characters ends in one `?` within that length, where your
  exporters received it whole. Either way the span carries `peekaboot.db.query.masked-to-the-end`
  and never counts toward a REPEATED_QUERY issue. Bind values, where
  `peekaboot.tracing.bind-parameters.enabled` records them, still show, so a script that read values
  from the statement text must read a prepared statement's bind parameters instead.
- **The classes that serve host facts take the host-details switch.** The public constructors of
  `ActuatorInsightsService`, `ApplicationReadyListener`, `MetricsService`, `HealthComponents`,
  `ActuatorInsightsMapper`, `EnvironmentMapper` and `HealthMapper` gained a `boolean` as the last
  argument, with no overload. `RuntimeMapper` takes that `boolean` alone where it took none, and
  the `RuntimeInfo` record gained a last component, `hostDetailsHidden`. An application that
  creates any of these itself must change its call and pass
  `InsightsProperties.getHostDetails().isEnabled()`, or the inverse for `hostDetailsHidden`.

### New

- **`RecordedTraces.clear()` forgets every recorded trace.** Peekaboot offers a bean of that type
  beside its own trace store. `clear()` drops every stored trace with its spans, logs and request
  details, the log lines written outside a trace and the error digest, and the Insights stay. It
  throws an `IllegalStateException` while `peekaboot.storage.enabled` is `true`, since the trace
  journal would restore them at the next start. A span stored while `clear()` runs can put its
  trace back as it stood before, and spans still on their way to the store, such as those of a
  request that ended moments before, are stored after the clear.
- **A dashboard link can open a trace on one span.** `#traces/<traceId>/spans?span=<spanId>`
  opens the trace on its Spans tab, expands the rows above that span, scrolls to it and
  highlights it. It combines with `root`. A span the trace does not hold opens the trace as before.
- **A form that fails validation shows on its trace.** A Spring MVC handler that renders a form
  again with its binding or validation errors, without an exception, gets a `VALIDATION_FAILED`
  issue of severity `info` on its handler span. The span's `peekaboot.validation.*` tags name the
  objects, the error count, the fields and the error codes, never the rejected values or messages.
  The trace's outcome and buckets stay as they were.
- **A trace row under a catch-all route shows the requested path.** Requests no controller
  matched share a route such as `/**`, so their row on the Traces tab shows the path beside it.
- **An application can hide its host details.** With `peekaboot.insights.host-details.enabled=false`,
  the Overview, the startup banner and `/peekaboot/api/actuator/all/insights` leave out the OS
  version and architecture, the CPU model and topology, the network addresses with their hostnames,
  the process user, uid, gid, pid and parent processes, and the disk path and sizes. The
  `diskSpace` health component keeps its status without details, in `/peekaboot/api/health` too.
  The Meters and Insights tabs, `/peekaboot/api/metrics` and `/peekaboot/api/insights` leave out
  the `disk.*` meters, and the application's own registry and exporters keep them. The Environment
  tab masks `HOSTNAME`, `HOST`, `USER`, `USERNAME`, `LOGNAME`, `HOME`, `PWD`, `OLDPWD`,
  `COMPUTERNAME`, `USERPROFILE`, `USERDOMAIN`, `user.name`, `user.home`, `user.dir`, `os.version`,
  `os.arch` and `PID` like a secret, which `?unmask=true` reveals where
  `peekaboot.unmasking.enabled` allows it. The default, `true`, shows everything as before, and
  with `false` the API serves `runtime.process` as `null` and `runtime.hostDetailsHidden` as `true`.

### Fixed

- **Peekaboot's `Server-Timing` entry joins the application's own.** A `Server-Timing` header
  the application set could replace Peekaboot's trace entry, or be replaced by it. A response
  now carries both.
- **A session id is masked in URLs, in the error page and under run-together names.** A session
  id Tomcat writes into a URL (`;jsessionid=...`, or `;<name>=...` under a configured session
  cookie name) now shows as `******` in paths, headers, tags, the dev toolbar and the error
  page's path, and a percent-encoded path parameter is caught too. A key named `sid` or
  `session`, or holding `sessionid` as a word, such as `app.sessionid`, is masked, which covers a
  `SESSION` cookie. `ORACLE_SID` and `server.servlet.session.timeout` stay readable.
- **The dev toolbar stays compact from a phone up to a desktop window.** On a screen 480 px wide
  or narrower the bar shows the status, method, path and duration on one line, instead of
  covering a third of the page. Tap it for the rest. Between 481 px and 600 px the bar leaves the
  trace id out, and up to 800 px it cuts the id to 16 characters, so the bar no longer grows to
  several rows in a narrow window. A wider window shows the whole id. The id stays in the trace
  overlay and copies in full.
- **The IDE shows no default for the switches the launch decides.** `peekaboot.enabled`,
  `peekaboot.dev-toolbar.enabled`, `peekaboot.storage.enabled`, `peekaboot.error-page.enabled` and
  `peekaboot.security.enabled` showed a default of `false` in the configuration metadata. They now
  show none, and the description says the launch decides.

## 1.6.0 - 2026-12-08

### Upgrading from 1.5.1

- **Client-address request headers are masked.** `X-Forwarded-For`, `X-Real-IP`, `Forwarded`,
  `CF-Connecting-IP`, `True-Client-IP` and the other headers in the default of
  `peekaboot.masking.request-headers` now show as `******` on the Request tab, in the toolbar and
  in the API, where they showed the client's address. To see one again, set the property to the
  headers still to mask, or to an empty value to mask none.
- **The Process line of the CPU panel reads the process's CPU time.** It read `process.cpu.usage`
  and now reads `process.cpu.time`, or `jvm.cpu.time` under OpenTelemetry conventions. The line
  stays within 0-100% on macOS, where the old figure could read above 100% and raise a false CPU
  problem. Its first sample after a start is a gap. History recorded by 1.5.x keeps its old
  values until they age out. In a container with a fractional CPU limit the line reads below the
  share of that limit, so a limit of 1.5 CPUs at full use reads 75%. A panel file that replaces
  the `cpu` panel keeps the old meter. Set its Process series to `meter: process.cpu.time`,
  `stat: utilization`, with the alternative `jvm.cpu.time`.

### New

- **`peekaboot.masking.request-headers` masks request headers by name.** It lists the request
  headers whose whole value is masked, matched by exact name in any case. A list you set replaces
  the default, which holds the common client-address headers. Headers masked for their name, such
  as `Authorization` or `Cookie`, stay masked whatever it says.
- **Panel files can chart a CPU-time counter as a share of the processors.** The new `utilization`
  stat turns a counter that reports CPU time, such as `process.cpu.time`, into the share of the
  JVM's processors it used since the previous sample, from 0 to 1. Use it with `unit: percent`.
  The first sample after a start is a gap. The counter needs a time base unit (ns, us, ms or s).
  Without one the line stays empty.

### Fixed

- **An upgrade no longer leaves the dashboard on its old styles and scripts.** The UI's files
  were revalidated by their date alone, and every build gives them the same date, so a browser
  or proxy that had cached one kept the old copy. They now carry an `ETag` of their content
  and no `Last-Modified`, so a changed file is fetched again on the next load.
- **Dashboard layout.** The tab strip no longer shows a vertical scrollbar on macOS, and the
  selected tab's underline shows in full. The close buttons of the trace overlay and of the
  error banner sit on the left, where they were at the far right of a wide screen. Two or more
  datasource cards on the Overview start a row of their own, side by side; a single one still
  sits beside JVM Defaults.

## 1.5.1 - 2026-11-29

### Upgrading from 1.5.0

- **Peekaboot's poms declare Spring Boot 4.1.2, where 1.5.0 declared 4.2.0.** The Spring Boot
  version you run still comes from your own parent or BOM. A Gradle build on Boot 4.1 that
  imports Boot's BOM with a plain `platform(...)` was lifted to 4.2.0 by 1.5.0. From 4.1.2 up it
  now keeps its own version, so `enforcedPlatform(...)` is no longer needed for Peekaboot. An
  application on Spring Boot 4.1.0 or 4.1.1 is still lifted, to 4.1.2, and still fails the
  enforcer rule described under Fixed. Update it to 4.1.2 or newer.
- **The `db.client.operation.duration` timer loses its `db.query.text` tag.** datasource-micrometer
  records this timer for every query while Peekaboot is enabled, or once you set
  `jdbc.datasource-proxy.enabled=true`. From 2.3.1 it no longer tags the timer with the query
  text and no longer publishes a percentile histogram for it, as the OpenTelemetry conventions
  ask. A dashboard or alert that groups this timer by `db.query.text` goes empty. Set
  `jdbc.opentelemetry.metrics.include-query-text=true` to get the tag back.

### Fixed

- **Maven builds on Spring Boot 4.1 pass `requireUpperBoundDeps` again.** With 1.5.0,
  maven-enforcer's `requireUpperBoundDeps` rule failed the build of an application on Boot 4.1,
  because Peekaboot's poms asked for Spring Boot 4.2.0, Micrometer 1.18.0, Micrometer Tracing
  1.8.0 and Jackson 3.1.8. They now ask for the versions Spring Boot 4.1.2 manages. Remove the
  excludes the 1.5.0 notes suggested.

### Dependency upgrades

- **datasource-micrometer 2.3.1, from 2.3.0.** It brings datasource-proxy 1.11.1, from 1.11.0,
  and the timer change under Upgrading from 1.5.0.

## 1.5.0 - 2026-11-29

### Known issue

- **Maven builds on Spring Boot 4.1 fail `requireUpperBoundDeps`.** The poms of 1.5.0 name
  Spring Boot 4.2.0 artifacts, and maven-enforcer's `requireUpperBoundDeps` rule rejects an
  application on Boot 4.1. Fixed in 1.5.1.

### Upgrading from 1.4.1

- **Gradle builds on Spring Boot 4.1 have to enforce Boot's BOM.** Peekaboot's poms now manage
  Spring Boot 4.2.0. A Gradle build on 4.1 that imports Boot's BOM with a plain `platform(...)`
  lets them lift Spring Boot to 4.2.0. Maven builds that take Boot's parent or BOM keep their
  version. To stay on 4.1, import Boot's BOM through the `io.spring.dependency-management` plugin
  or `enforcedPlatform(...)`.
- **Peekaboot turns Boot's active long-task timers on.** While Peekaboot is enabled in a servlet
  application it sets `management.metrics.observations.include-active-long-task-timer: true`.
  Spring Boot 4.2 defaults it to `false`, which left the "HTTP in flight" Insights panel empty.
  Every observation now registers an `<observation>.active` long-task timer, such as
  `http.server.requests.active`, in your `MeterRegistry`, and your metrics exporters send it.
  Boot 4.1 always registers them and ignores the property. To drop them, set the property to
  `false`; your value wins, and "HTTP in flight" stays empty.
- **An Insights override that rewrites a bundled series gets no OpenTelemetry meter.** A panel in
  your `peekaboot-insights.yml` that repeats a bundled id with a `title` replaces the bundled panel
  whole, so its series lack the `alternatives` the bundled ones now carry (see New). Under
  `management.observations.conventions=open-telemetry` such a series stays empty and logs a WARN
  like `Peekaboot insights: series 'heap.used': meter 'jvm.memory.used' did not resolve to any
  meter across 3 ticks`. An entry without a `title`, which only switches or moves a bundled panel,
  is unaffected. Copy the bundled series' `alternatives` from `peekaboot-insights-defaults.yml`
  into your override.
- **The Queries tab names each query's database by its JDBC URL.** A query's label and its
  `dbSystem` in `GET /peekaboot/api/traces/{traceId}` now hold the product the DataSource's JDBC
  URL names, such as `H2`, `POSTGRESQL` or `MYSQL`, as the Overview DataSource card and the
  health endpoint's `product` do. 1.4.1 served `postgresql`, `mysql`, `mariadb` and
  `microsoft.sql_server`, `other_sql` for H2 and every other database, and without
  `datasource-micrometer-opentelemetry` the pool name or the connection's catalog. A URL that
  names no product Peekaboot knows keeps the old value. While Peekaboot is enabled, the query
  spans your app exports also carry the product as `peekaboot.db.product`, a key your `jdbc.query`
  timer does not get. Nothing to do unless something you run parses `dbSystem`.
- **`/peekaboot/api/health` answers within `peekaboot.health.timeout`, default `10s`.** Every
  health check now runs at once. One still running at the deadline reads `DOWN` with
  `error: "Timed out after 10s"`, so the report answers `503`. The check is not interrupted:
  Peekaboot logs a WARN when it misses the deadline and another with its answer and duration when
  it ends. The Health section of the dashboard reads the same. A monitor with a shorter timeout
  than `10s` should get a lower `peekaboot.health.timeout`.
- **Health checks no longer run on the request thread.** 1.4.1 ran them one after another on the
  request thread. Now they run at the same time, each on its own virtual thread. A custom
  `HealthIndicator` no longer sees that thread's `SecurityContext`, MDC or request-scoped beans,
  and several database checks can hold pool connections at once. A check that relies on either
  throws, or reads differently, in Peekaboot's report than it does in `/actuator/health`. Inject
  what the check needs as beans, and size the pool for the checks that run together.
- **A health check that throws reads `DOWN` with an `error` detail.** 1.4.1 failed the whole
  report.
- **A replaced `HealthEndpoint` bean no longer answers for Peekaboot's health report.** In 1.4.1
  an application that declared its own `HealthEndpoint` bean saw that bean's answer on the
  dashboard and at `/peekaboot/api/health`. Both now list the checks Boot registered, answered
  within `peekaboot.health.timeout`. The replacement is read only where Boot's health registry
  or groups bean is missing, and then without a deadline. Declare a check of your own as a
  `HealthIndicator` bean to have it in the report.
- **Peekaboot's endpoints and schemas are gone from your OpenAPI document.** In an application with
  springdoc, `/v3/api-docs` no longer lists Peekaboot's own endpoints or the schemas only they use,
  while Peekaboot is enabled. A client generated from that document loses them. Your own
  controllers are unaffected.

### New

- **Every health component carries `durationMs`.** Each component of `/peekaboot/api/health`
  reports how long its check took, in milliseconds. A composite reports its slowest child's time.
- **Spring Boot 4.2.** Peekaboot runs on Spring Boot 4.1 and 4.2, where 1.4.1 supported 4.1 only.
- **OpenTelemetry semantic conventions.** With `management.observations.conventions=open-telemetry`
  on Boot 4.2, traces keep each HTTP request's route and status. HTTP throughput, HTTP latency,
  HTTP in flight, Heap memory and Non-heap memory in Insights fill from the OpenTelemetry meters,
  and so do the Process series of CPU usage, the CPU cores series of System load and, when
  switched on, Thread states. 1.4.1 left them empty under these conventions.
- **Renamed MDC keys keep logs linked.** On Boot 4.2 Peekaboot reads
  `management.tracing.mdc.trace-id-key` and `management.tracing.mdc.span-id-key`, so a log line
  stays linked to its trace when your app renames the keys. 1.4.1 read only `traceId` and
  `spanId` and listed such lines as untraced. On Boot 4.1 the keys stay `traceId` and `spanId`.
- **An Insights series can name `alternatives`.** In `peekaboot-insights.yml` a series may list
  meters to read when its own is absent, each a `meter` with optional `tags`, as in
  `alternatives: [{ meter: jvm.memory.used, tags: { jvm.memory.type: heap } }]`. Each tick the
  series reads the first of its `meter` and its alternatives that the registry has a meter for,
  with that candidate's tag keys. `stat`, `unit` and `subtract-meter` apply to whichever is read.

### Fixed

- **Screen reader names match what the control shows.** Speech-input users could not activate
  two controls by the text on them. The dev toolbar's button now reads its request summary
  before `Open request trace details`. A span button on the Logs tab is named by its span name,
  where 1.4.1 read out the span id.

### Dependency upgrades

- **Spring Boot 4.2.0, from 4.1.1.** Peekaboot's poms manage it. The Spring Boot version you run
  still comes from your own parent or BOM, apart from the Gradle case under Upgrading from 1.4.1.

## 1.4.1 - 2026-11-26

### Fixed

- **Masking of DB2 URLs.** DB2 writes a JDBC URL's first property after a `:`, as in
  `jdbc:db2://db:50000/shop:password=…;`. On the Environment and Config tabs 1.4.0 showed that
  property's value in clear where its name held a secret word. It is now masked like the
  properties after `;`.
- **An Oracle user name no longer shows as the DataSource host.** ojdbc drops whitespace from a
  host, so in `jdbc:oracle:thin:dbadmin/pw@db admin:1521/svc` it connects to `dbadmin`. 1.4.0
  accepted that name because the user name spells it, and showed the user name as the host in the
  health report, on the DataSource card and in the startup banner. Such a URL now gets
  `connection: null`, and the card and banner hide its target, as for any host name the URL does
  not write out.

### Dependency upgrades

- **jdbc-url-parser 0.2.1, from 0.2.0.** A parse failure no longer carries a cause whose message
  repeats text from the URL. Peekaboot never logged that cause; your own code may have.

## 1.4.0 - 2026-11-24

### Behaviour changes

These need no action unless you relied on the old behaviour.

- **The Insights history is saved every minute again.** `peekaboot.insights.persistence.interval`
  defaults to `1m`, where 1.3.0 had `5m`. Each write appends only what changed, to
  `insights.journal` beside `insights.snapshot` in the storage directory. The snapshot is
  rewritten whole only from time to time and at shutdown. A crash or a kill loses up to one
  interval of history, and history saved by 1.3.0 is restored. Stop the application cleanly
  before going back to 1.3.0, which reads only the snapshot and would lose what the journal holds.
- **The DataSource card and the startup banner hide a target that could hold a credential.**
  They follow the rules of the health report's `connection` (see New). Where those refuse the
  JDBC URL, the Overview tab's DataSource card shows `-` for the database, `unknown` for the host
  and no connection params, and the banner prints `-` and an empty host list. That covers, for
  example, a URL with a `user=` or `password=` property. To see the target again, move the user
  and password into `spring.datasource.username` and `spring.datasource.password`.
- **The DataSource card and the banner read a URL as its driver does.** A host without a port
  shows the driver's default port, such as `5432` for PostgreSQL. Connection params split on the
  separator the driver uses, so `jdbc:postgresql://db/shop?a=1;b=2` lists one param `a` with the
  value `1;b=2`. HSQLDB names of `mem:` and single-segment server URLs show in lowercase. An
  Oracle descriptor's entries, such as `SERVICE_NAME`, are no longer listed among the params.
- **Connection params are masked by any secret word in their name.** On the DataSource card and
  in the banner, a param whose name holds `pass`, `pwd`, `secret`, `token`, `key` or `credential`
  anywhere reads `******`. That catches run-together names such as `sslpassword`, `PWD` and
  `keyVaultProviderClientKey`, which 1.3.0 showed in clear. Harmless params such as
  `keyStoreLocation` are masked too. A URL inside a property value on the Environment and Config
  tabs is judged the same way, so the `sslpassword` in a `spring.datasource.url` masks there as
  well. Property names keep whole-word matching, so `passwordless` and `server.ssl.key-store`
  stay readable.
- **Masking reads keys and values more closely.** Accents, control characters and invisible
  joining characters in a key are ignored, so `pássword`, `paſſword` and a `password` with a
  zero-width space inside it read `******` on every surface. A URL param value now ends at its
  own separator. A `;` property, as SQL Server and H2 write them, may hold `&`, a query value may
  hold `;`, and a SQL Server value in `{…}` is masked to its closing brace. 1.3.0 showed the part
  of such a value after a `&` or `;` in clear. A param after whitespace, as in
  `;\tpassword=`, is masked too.

### New

- **A health report for uptime monitors.** `GET /peekaboot/api/health` answers the application's
  health in the nesting `/actuator/health` uses. Each DataSource, Redis and mail component carries
  a `connection` with its hosts, ports and database, read from configuration, so it is there
  while the target is down. The report adds the current Insights problems, the Errors and Slow
  trace counts and up to ten recent failures, over level 0's window, which is 15 minutes with the
  default levels. The status code follows `/actuator/health`'s mapping, including
  `management.endpoint.health.status.http-mapping`, so `DOWN` and `OUT_OF_SERVICE` answer `503`.
  Set `peekaboot.health.fail-on-problems=true` to answer `503` also while a problem of severity
  `error` (`POOL_WAITING` or `SERVER_ERRORS`) is current. The endpoint is guarded like the rest of
  `/peekaboot/api`, and component details are masked.
- **The health report names a DataSource only where its URL holds no credential.** Only Hikari
  pools are described. A user and password before the first host, which Connector/J and ojdbc
  accept there, are left out. A DataSource gets `connection: null` where its JDBC URL could hide a
  credential: a property whose name contains `user`, `uid`, `pwd`, `pass`, `secret` or `token`, a
  `%` or `{`, a character outside ASCII, an `&` in a SQL Server URL, or a host, database or
  instance that is no plain name, or a URL its driver rejects, such as a PostgreSQL URL with a
  user before the host. Put the user and password in `spring.datasource.username` and
  `spring.datasource.password`. `/peekaboot/api/openapi.json` lists every rule.

### Fixed

- **DataSource credentials.** A user and password written before the host of a MySQL URL, as in
  `jdbc:mysql://user:pw@db/shop`, showed as part of the host on the Overview tab's DataSource card
  and in the startup banner. They are no longer shown there or among the connection params. A JDBC
  URL the parser could not read was logged whole, password included, in the WARN
  `Failed to extract metadata from DataSource '<name>': …`. That line now names the problem only.

### Dependency upgrades

- **jdbc-url-parser 0.2.0, from 0.1.3.** Peekaboot puts it on your classpath. It reads each URL
  as the product's driver does: a host without a port gets the driver's default, properties split
  on the driver's separator, a user and password before the host come back as `AUTHORITY`
  properties, and a URL the driver rejects throws. If your own code calls it, read its 0.2.0
  release notes before upgrading.

## 1.3.0 - 2026-11-16

### Needs action

These changes from 1.2.0 can break or alter a setup that changes nothing.

- **A local run answers only its own machine.** On a local run the dashboard and the API answer
  every request from elsewhere with a `403`. That covers a browser on another machine, a tunnel
  service, a reverse proxy, and a browser on the same machine that uses its network name or LAN
  address. A page served to such a client carries no dev toolbar, and the error page shows it the
  status and the path without the exception. Nothing changes with the guard on
  (`peekaboot.security.enabled=true`), on a deployment or in a test. To reach a local run from
  elsewhere, open an SSH tunnel to the machine's own `localhost`, or set
  `peekaboot.security.enabled=true` to put the login in front, or set
  `peekaboot.remote-access.enabled=true`. The last lets anyone who can reach the port read
  `/peekaboot/**` without signing in and logs a WARN at startup. With
  `server.forward-headers-strategy=native` another machine can pass the check, because the
  server replaces the client address with the one `X-Forwarded-For` claims. On a local run leave
  that strategy out, bind with `server.address=127.0.0.1`, or turn the guard on.
  `server.forward-headers-strategy=framework` is covered.
- **A generated password may sit in the trace files.** The `Peekaboot Security` block stays in
  the application log and no longer appears in the Logs tab, in `/peekaboot/api/logs` or in the
  trace files. If 1.2.0 ran with the guard on and `peekaboot.storage.enabled=true` and
  generated a password, `traces.journal.jsonl` and `traces.snapshot.jsonl` in the storage
  directory may still hold it in plain text. Delete the two files, which drops the stored
  traces, or delete the credentials file so that Peekaboot generates a new password on the next
  start.
- **`/actuator/info` is yours again.** Peekaboot no longer sets `management.info.env.enabled`,
  `management.info.java.enabled`, `management.info.os.enabled` or
  `management.info.process.enabled`. Where Peekaboot is on, your `/actuator/info` is back to
  what Spring Boot serves, so `java`, `os`, `process` and your `info.*` properties drop out of
  it. Set the four properties yourself if you relied on that content. The Overview is
  unchanged.
- **DataSources stay unwrapped while Peekaboot is off.** `jdbc.datasource-proxy.enabled` now
  defaults to `false` while `peekaboot.enabled` is `false`, which is the default on a
  deployment and in a test. If you use datasource-micrometer there for your own query spans or
  metrics, set `jdbc.datasource-proxy.enabled=true`. A value you set always wins.
- **A second instance on one storage directory keeps its history in memory.** An instance that
  starts on a storage directory a running instance holds no longer reads or writes there. It
  logs one WARN, `Peekaboot: another running instance writes to <dir>; this instance keeps its
  history in memory. Give each instance its own peekaboot.storage.dir.` It starts without
  history, does not take over when the first instance stops, and where the guard generates the
  password it generates one of its own. The default directory is per application, so this
  reaches two instances of one application on one machine or on a shared volume. Give each its
  own `peekaboot.storage.dir`. The directory now holds a `.lock` file and is created at startup.
- **A custom `TraceStore` has to be restorable while trace storage is on.** The four replay
  methods (`beginRun`, `restoreRemnant`, `holdAll`, `restoreBucket`) moved from `TraceStore` to
  `RestorableTraceStore`. Trace storage is on by default on a local run. Add
  `implements RestorableTraceStore` and declare the bean method's return type as
  `RestorableTraceStore` or as your class. Otherwise the context can stop with `No qualifying
  bean of type 'org.peekaboot.backend.tracing.store.RestorableTraceStore'` on
  `peekabootTraceJournal`. A store that implements `TraceStore` alone works with
  `peekaboot.storage.traces.enabled=false`.
- **A credentials file others can read is not used.** Peekaboot logs `The Peekaboot
  credentials file <file> is accessible to its group or to others; generating a new password`
  at WARN and generates a new password. This reaches a file that was copied, written by hand or
  mounted from a volume that sets its own modes, and a file whose hash was written with another
  iteration count. `chmod 600` the file before upgrading to keep the password. Where the volume
  fixes the modes, the password would change on every restart, so set
  `peekaboot.security.password` there. A file system without POSIX permissions is not checked.
- **Local-run detection is stricter.** Some launches that 1.2.0 took for a local run now count
  as a deployment, for example a launch on Jetty's `WebAppClassLoader` and a container whose
  environment or mounts show it. On such a launch Peekaboot, the dev toolbar, storage and the
  error page are off by default, and once Peekaboot is on the guard asks for a login. Set
  `peekaboot.enabled=true` and the other switches yourself there.

### Behaviour changes

These need no action unless you relied on the old behaviour.

- **The Insights history is saved every five minutes.** `peekaboot.insights.persistence.interval`
  defaults to `5m`, where it was `1m`. A crash or a kill loses up to five minutes of history. Set
  `1m` for the old bound.
- **The request path of a trace is masked.** `summary.request.path` and
  `data.httpExchange.request.path` are masked by value shape, for stored traces too. The `path`
  filter of `GET /peekaboot/api/traces` matches the masked path, so a prefix that runs into a
  masked part has to spell it `******`.
- **Masking covers more.** Values under keys such as `app.pass`, `db.pw`, `sentry.dsn`,
  `encrypt.key` and `jwt` now read `******` on every surface, and so does a harmless
  `app.pass-through.enabled`. `passwordless` and `dsname` stay readable. A quoted
  `name="value"` option with a sensitive name, such as `password="…"` in `sasl.jaas.config`, and
  URL credentials whose password holds `:`, `/` or `@` are masked too. The error page masks its
  message and stack trace. To read a masked value in the Environment or Config tab, set
  `peekaboot.unmasking.enabled=true` and use "Show secrets".
- **Form parameters are listed only when your code read them.** The Request tab lists them when
  the application, or a filter after Peekaboot's capture filter, read them through the servlet
  parameter API. A form post whose body your code reads as a stream shows none. A key sent in
  both the query string and the form lists its query values only.
- **Long captured values are cut.** Each cut value ends in `... N characters omitted`. The
  limits are fixed: 4,096 characters for a header or parameter name or value, 16,000 for a span
  tag value, an exception message, a log message, a statement's bind values or a SQL statement.
- **The dashboard cannot be framed.** `/peekaboot/ui/**` is served with a
  `Content-Security-Policy` that includes `frame-ancestors 'none'`, plus `X-Frame-Options: DENY`
  and `X-Content-Type-Options: nosniff`. A header your application has already set is kept.
- **Insights medians and percentiles change at coarser levels.** With the default levels the
  values change in the `1h` windows and in every summary above `10s`. That moves `median` and
  `p95` in `/peekaboot/api/insights/data`, and the `SLOW_HTTP`, `CPU_HIGH` and `GC_OVERHEAD`
  problems read from them. `min`, `avg` and `max` are unchanged. A history restored from 1.2.0
  mixes old and new windows until the old ones age out.
- **Fewer spans are merged.** Only a datasource span recorded twice is merged into its parent,
  and only when both failed or both succeeded. Other nested spans with the same name and tags
  now show separately, so a trace can reach `peekaboot.tracing.max-spans-per-trace` sooner.
- **DataSource metadata is read after startup.** The startup summary waits up to 2 s for it and
  prints `no connection yet` for a DataSource that has not answered. The dashboard shows the
  metadata once a connection succeeds. A pool that connects lazily is still opened by Peekaboot,
  at application ready.
- **More startup lines among the untraced logs.** Lines that beans log while the application
  context is being built now appear among the untraced lines of the Logs tab and
  `/peekaboot/api/logs`, and count against `peekaboot.tracing.max-untraced-logs`.

### New

- **The Traces tab loads older traces on request.** It says how many rows it shows and has a
  "Load more" button that lists 50 more, up to the most one listing answer serves.
- **`GET /peekaboot/api/metrics` takes `name`.** It keeps the meters whose name starts with the
  value, as written. Without it, or blank, every meter is listed as before.
- **Scheduled tasks on a custom trigger are listed.** They showed nowhere before. They now
  appear in the Scheduled Tasks tab with the trigger's own description, and the response carries
  a `custom` list and a count.

### Fixed

- **Guard.** A path prefix, a case-insensitive matcher or a second `DispatcherServlet` could
  serve the API and the UI outside `/peekaboot/**`, past the guard. A flood of wrong passwords
  no longer costs one key derivation each on the request threads.
- **Dev toolbar.** A handler that sets a `WriteListener` no longer hangs until the async timeout,
  and `reset()` on the response works. A `206` answer to a `Range` request gets no toolbar. A
  page in ISO-8859-1 no longer shows question marks. An error in the toolbar no longer rejects
  the page's own `fetch`.
- **Startup.** A servlet application without `spring-webmvc` failed to start. A malformed
  unicode escape in `git.properties` failed the read. A missing
  `peekaboot.insights.config-location` now stops startup with a message that names the
  property. `peekaboot.tracing.max-traces` and `max-spans-per-trace` below 1, and
  `max-error-traces` and `max-slow-traces` below 0, are refused at binding.
- **Capture.** An application listener for every event no longer hears each captured log line,
  span and request. A failure while capturing a request no longer replaces the handler's own
  exception. A request with a `traceparent` header to an excluded path no longer leaves a trace.
  One span that fails to store no longer drops the rest of its batch. A trace nested past about
  250 spans is served, where it failed to serialise.
- **Trace storage.** A journal line the store refuses is skipped on replay. Two processes that
  replace one file no longer move each other's unfinished write into place.
- **Insights.** A meter whose read throws costs only its own series. A tag combination that
  appears or leaves no longer reads as a reset or a spike. A roll-up covers only the ticks
  before its boundary. A dropped event stream ends on Tomcat too. Two series that spell one id
  are refused at startup.
- **Lifecycle.** A context that closes before it was ready records no stop. A start left by a
  killed process ends without a stop. A file with a byte that is not UTF-8 is read line by line
  and no longer erased by the next event, and a file past 4 MiB is read from its newest end.
- **Dashboard refresh.** A refresh keeps focus, open groups, a text selection and open connection
  parameters. A tab that fails shows its error in its own panel. A failed `/api/features`
  request is retried on every refresh.
- **Dashboard values.** `999.6 ms` no longer reads `1000ms`, and durations reach hours and days.
  Decimals follow the dashboard language. A text health detail named `total`, `free` or
  `threshold` is shown as sent. A repeatable Flyway migration is labelled `Repeatable`.
- **Dashboard keyboard and themes.** The Insights chart selection shows in the dark theme, and
  restart markers can be reached with the arrow keys. Arrow, Home and End moves between tabs no
  longer add Back stops. Reopening a trace keeps the URL hash.
- **API.** A route that does not start with `/` is a `400` on `GET /peekaboot/api/traces` and
  `/errors`, not an empty list. An ill-formed `locale` is a `400`. A `limit` above 100 with
  `view=full` is a `400`. An infinite meter or insights value is served as `null`, not as the
  string `"Infinity"`. A scheduled job matches `rootOperation` on its own target, not on any
  suffix of a dotted value. A scheduled task without a target sorts. A span without tags is no
  HTTP request.
- **Jars.** Every jar carries `LICENSE` and `NOTICE` under `META-INF/`.

### Performance

- **Trace listings and routes are cheaper to build.** `GET /peekaboot/api/routes` and the trace
  summary rows do less work per trace.
- **A log search reads the newest 10,000 lines.** `next` says where the search stopped, so a
  page can come short.

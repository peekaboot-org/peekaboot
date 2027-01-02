# peekaboot-benchmarks

Benchmarks that measure what Peekaboot costs a host application. The module builds with the
rest of the reactor in Maven and Gradle and is never published.

It holds two things:

- JMH micro-benchmarks in `src/jmh/java` (`org.peekaboot.benchmarks.jmh`).
- The overhead report tool in `src/main/java` (`org.peekaboot.benchmarks.report`).

The container-based overhead benchmark itself sits in `overhead/`. Its `app/pom.xml` is not a
module and stays out of both builds.

[Methodology](#methodology) describes how the figures are taken, and [Results](#results) lists
the published sessions. The site's [Production use](https://www.peekaboot.org/docs/in-production/#measured-overhead)
page shows the figures to users.

## Build

```bash
./mvnw -pl peekaboot-benchmarks -am verify          # writes target/peekaboot-benchmarks.jar
./gradlew :peekaboot-benchmarks:build :peekaboot-benchmarks:jmhJar
```

Both builds read the JMH version from `jmh.version` in this module's `pom.xml`.

## Run

```bash
java -jar peekaboot-benchmarks/target/peekaboot-benchmarks.jar        # Maven jar
java -jar peekaboot-benchmarks/build/libs/peekaboot-benchmarks-*-jmh.jar   # Gradle jar
```

JMH never runs in CI. Run it on an idle machine.

The micro-benchmarks time each hook Peekaboot runs, at default settings:

- `RequestCaptureBenchmark`: the request capture filter on a browser GET with 12 headers and
  2 query parameters. The filter's cost is `withFilter` minus `chainOnly`.
- `LogCaptureBenchmark`: the log appender per line, plain and with a 60-frame exception. It is
  an upper bound, because every line opens a new trace, which costs about twice a line that
  joins one.
- `QueryMaskingBenchmark`: masking the literals of one SQL statement. It covers the statement
  masking only.
- `SpanExportBenchmark`: storing one exported span, and a trace of 20. This runs on the span
  processor's thread, so it costs CPU, not request latency.

Every request, line and exported trace starts a new trace, and the store is full, as in an
application that has been running a while. `HotPathBenchmarksTest` checks that each benchmark
leaves what the hook leaves in a real application.

## Report

`overhead/bench.sh` writes a session directory. The report tool turns it into `summary.csv` and
`report.md`:

```bash
java -cp peekaboot-benchmarks/target/peekaboot-benchmarks.jar \
    org.peekaboot.benchmarks.report.OverheadReport <sessionDir> <outDir>
```

The medians leave out invalid runs, and `n` counts the valid repeats. A figure from fewer than 3
valid repeats is marked `incomplete`. A p99 or CPU figure whose repeats spread more than 10% is
marked `noisy`. Each table compares V1, V3 and V4 with V0, and V3 with V2. A figure the session
did not record shows as `-`. A run directory that lacks a result file, as an aborted run leaves
it, is listed as incomplete and left out of every table.

Two figures come from JFR samples. The allocation rate is a lower bound, and the thread count is
the highest sample, not the true peak.

## Running a session on a remote host

`overhead/bench.sh` runs on the host it measures. Its header lists every setting and its
default. On rootless podman, cpuset must be delegated to the user; preflight checks it.

1. Copy the whole `overhead/` directory with its layout and the JMH jar to the host. Build the
   images with `overhead/app/build-images.sh` here, then `docker save` them and `podman load`
   them there. The images compile PetClinic from the `spring-petclinic` submodule, so a fresh
   checkout or worktree needs `git submodule update --init spring-petclinic` first.
2. Set the session up in the login shell that starts it:

   ```bash
   export BENCH_CLI=podman BENCH_OUT=$HOME/bench/<date> BENCH_COMMIT=<app commit>
   export BENCH_JMH_JAR=$HOME/bench/peekaboot-benchmarks.jar
   mkdir -p "$BENCH_OUT"
   ```

   `preflight`, `run`, `startup` and `jmh` refuse to start without `BENCH_COMMIT`.
3. Start each step detached, so it outlives the login, or run it in tmux:

   ```bash
   nohup overhead/bench.sh preflight >"$BENCH_OUT/preflight.log" 2>&1 </dev/null &
   echo $! >"$BENCH_OUT/bench.pid"
   ```

   Then `run`, `startup` and `jmh` the same way, one after the other. `startup` interleaves the
   variants, so each round starts every variant once.
4. A detached script may have INT ignored, so Ctrl-C and `kill -INT` do nothing. Abort with
   `kill -TERM "$(cat "$BENCH_OUT/bench.pid")"`, or run
   `BENCH_CLI=podman overhead/bench.sh cleanup` from a second login. Cleanup removes the bench
   containers, and the session ends at its next step. Every command from another shell needs
   `BENCH_CLI=podman`, because `bench.sh` has no default CLI and aborts without one.
5. End the session with these three commands, each with the settings of step 2, since a new
   shell has none of them:

   ```bash
   BENCH_CLI=podman BENCH_OUT=$HOME/bench/<date> overhead/bench.sh cleanup
   BENCH_CLI=podman BENCH_OUT=$HOME/bench/<date> overhead/bench.sh purge-images
   BENCH_CLI=podman BENCH_OUT=$HOME/bench/<date> overhead/bench.sh verify
   ```

   Preflight pulls only the images the host does not have, and `purge-images` removes the
   `peekaboot-bench-app` images and those pulled ones. `verify` compares the host's containers,
   networks, volumes and images with the snapshot preflight took and exits 1 with a diff on any
   difference. A production deploy during the session shows up there too, so read the diff
   before acting on it.

Every setting is checked before preflight touches the host. The three cpusets must name online
CPUs and leave at least one CPU outside them for the noise samples.

Preflight aborts when the CPUs outside the three bench cpusets are more than `BENCH_NOISE_MAX`
(25) percent busy on average over 60 s, or when the CLI's storage or the session directory has
less than `BENCH_DISK_MIN` (5g) free. Every run, every startup round and JMH first take one
10 s sample and abort above the same limit.

To split a session over several nights, keep `BENCH_OUT` and split `BENCH_RATES`, for example
`BENCH_RATES=50` on the first night and `BENCH_RATES="200 500"` on the second. Run preflight on
the first night only, and purge and verify after the last. `run` replaces a run directory it
runs again, so a rerun with narrowed `BENCH_VARIANTS` and `BENCH_RATES` replaces every repeat
of those variants and rates and leaves the other runs alone.

## Methodology

The benchmark answers one question: what does a production application pay for Peekaboot at
its default settings? "Default settings" on a deployment means `peekaboot.enabled=true` and a
guard password, nothing else. Without them Peekaboot stays off.

### Variants

All five variants run the same Spring PetClinic classes and the same upstream
`application.properties`. They differ only by the jars on the classpath and the environment.

| Id | Classpath | Settings |
| --- | --- | --- |
| V0 | upstream PetClinic | none |
| V1 | + `peekaboot-spring-boot-starter` | none, so Peekaboot stays off |
| V2 | + `spring-boot-starter-opentelemetry` | sampling 1.0, OTLP export of traces, metrics and logs off |
| V3 | + `peekaboot-spring-boot-starter` | `PEEKABOOT_ENABLED=true`, `PEEKABOOT_SECURITY_PASSWORD=<generated>` |
| V4 | + `peekaboot-spring-boot-starter` | V3 plus `management.tracing.sampling.probability=0.1` |

V3 against V0 is the headline. V1 is the cost of the starter while Peekaboot is off. V2 is
Spring Boot's own tracing at full sampling, so V3 against V2 is what Peekaboot adds beyond it.
V4 shows what a lower sampling rate changes.

`overhead/app/pom.xml` builds the jars from the `spring-petclinic` submodule (Spring Boot 4.2.0),
one Maven profile per extra dependency. Every variant runs as a fat jar, so Peekaboot detects a
deployment. All images share the base `eclipse-temurin:25-jdk` and the JVM flags
`-Xmx1g -XX:+UseG1GC`. G1 is pinned because the JVM picks Serial below 2 CPUs or 1792 MB.

### Workload

The database is PostgreSQL 19.0 with default settings, created fresh for every run. The runner
checks that it holds PetClinic's 10 seed owners, then adds 5,000 owners with one pet each as
visit targets (`overhead/k6/visit-targets.sql`), so the POSTs never grow a page the mix reads.

k6 (`overhead/k6/petclinic-mix.js`) offers a constant arrival rate, an open model, so a slow
response does not hold back the next request. The mix:

| Share | Request |
| --- | --- |
| 30% | find owners by last name |
| 30% | owner details |
| 15% | vets list |
| 10% | add a visit (POST) |
| 9% | home page, and one static image |
| 5% | create an owner (POST) |
| 1% | `/oups`, PetClinic's intentional 500 |

k6 sends few request headers. A browser sends more, and Peekaboot's cost per request grows with
them; `RequestCaptureBenchmark` times a browser-like request with 12 headers.

Rates are 50, 200 and 500 requests per second. A rate is kept only if V3 stays below 70% busy
on its app CPUs, so no run saturates the app. At 500 req/s V3 used at most 0.48 of its 4 CPUs.

### Isolation

Each container is pinned with `--cpuset-cpus` and limited with `--memory`: the app on 4 CPUs (2
cores with their SMT siblings) and 2 GiB, Postgres on 2 CPUs and 1 GiB, k6 on 4 CPUs and 2 GiB.
All bench containers share one network and publish no ports.

The host's other work runs on the CPUs outside the three sets. Preflight aborts the session when
those CPUs are more than 25% busy over 60 s. Every run, startup round and JMH first takes a
10 s sample and aborts above the same limit.

Nobody opens the dashboard or calls `/peekaboot/api` during a measured run. The runner probes
`/peekaboot/api/health` once before the warm-up, to check the variant is in the right mode: 404
for V0 to V2, 401 for V3 and V4.

### One run

1. Start Postgres and the app, wait for `/` to answer 200, probe the health URL, count owners.
2. Warm up for 5 minutes at the run's rate.
3. Start a JFR recording (default profile), read the app's cgroup `cpu.stat`.
4. Measure for 10 minutes at the same rate.
5. Read `cpu.stat`, `memory.current` and `memory.stat` the moment k6 ends, then stop JFR.
6. Force a full GC with `jcmd GC.run` and record `GC.heap_info`.

A run is invalid when the app log shows an exporter or connection error, when k6 sees a failure
other than the 500s from `/oups`, or when k6 drops an iteration because it could not hold the
rate. Each variant and rate is run 3 times. The order is repeat, then rate, then variant, so host
drift spreads over all variants.

What each figure is:

- Latency: k6's percentiles over the 10 measured minutes, all requests of the mix together.
- CPU: CPU seconds of the app's cgroup divided by the wall time between the two samples. The
  unit is CPUs, hardware threads: 1.0 is one thread fully busy, and the app has 4. The report's
  columns call it "CPU cores".
- Memory: the app cgroup's `memory.current` at the end of the measured window, and its
  anonymous memory from `memory.stat`.
- Live heap: heap used after the forced full GC.
- GC pause, GC count, allocation rate and threads: from the JFR recording, with the limits
  [Report](#report) names.

### Startup

Startup is 20 rounds, each starting V0 to V4 once, against a fresh database. `wall_ms` runs from
the moment the app container is created to the first 200 on `/`, polled every 50 ms from a
container on the bench network. `boot_s` is Spring Boot's own "Started ... in" figure. The report
shows the median and p90 of the 20 starts.

### JMH

The micro-benchmarks run in the app image, on the app's CPUs, with no network: 2 forks, 5
warm-up and 5 measured iterations of 1 s each, one thread, average time per operation. The error
is JMH's 99.9% confidence interval.

### Reporting rules

The report gives the median of the 3 repeats, every repeat, and the spread, (max - min) /
median. A cell whose p99 or CPU repeats spread more than 10% should be rerun once. If it is still
noisy, it stays flagged `noisy` in the report and off the site.

## Results

| Date | Directory | Snapshot | Source commit |
| --- | --- | --- | --- |
| 2026-12-26 | `results/2026-12-26/` | 1.7.1-20261225.141627-18 | `e4fba98d` |

The directory holds `report.md` and `summary.csv` from the report tool, and `manifest.txt`, the
session manifest without the list of the host's other containers. Raw k6 output, JFR recordings
and logs stay out of git.

The results come from one session on a dedicated host, an AMD Ryzen 7 PRO 8700GE with 8 cores and 16
threads, so every figure comes from one code state. The session ran in two parts. The first,
on 2026-12-26 from 08:44 to 12:55, did the 500 req/s runs, the startup rounds and JMH. The
second, from 2026-12-26 18:30 to 2026-12-27 02:12, did the 50 and 200 req/s runs. All 45 load
runs are valid, k6 dropped no iteration, and the host's noise samples stayed between 3.0% and
8.1% busy, under the 25% limit.

No cell is `noisy`. The largest spread over the repeats is 9.0% (V4's p99 at 200 req/s), and
the next are V4's CPU at every rate (8.3% to 8.5%). Because no cell needed a rerun, none is
left off the site.

Memory varies between repeats more than the other figures: V3's three repeats at 500 req/s sat
at 761, 802 and 804 MiB, V3's at 200 req/s at 647 to 706 MiB, and V4's at 50 req/s at 523 to
611 MiB.

## What the variants separate

At 500 req/s, V3 against V0 adds 0.33 ms at p50 and 0.14 CPUs, and allocates about 140 KB more
per request. The variants split that as follows (medians, 500 req/s):

| Step | p50 | CPU | Allocation per request | Memory |
| --- | --- | --- | --- | --- |
| V0 to V2, Spring Boot tracing at sampling 1.0 | +0.03 ms | +0.02 CPUs | +9 KB | -1 MiB |
| V2 to V3, what Peekaboot adds beyond it | +0.29 ms | +0.12 CPUs | +130 KB | +189 MiB |
| V0 to V1, the starter while off | +0.04 ms | +0.03 CPUs | +10 KB | +4 MiB |

So Boot's tracing at full sampling, without export, is a small part of the cost. Most of it is
Peekaboot's own work: request, log and span capture, masking, and the JDBC observation the
starter brings, which V2 does not have.

V1 is not free either. The starter brings OpenTelemetry tracing at Spring Boot's
default sampling and datasource-micrometer even while Peekaboot is off. PetClinic already has
Actuator, so V0 and V1 both carry it, and the figures leave out what Actuator costs an
application without it. V1's CPU is 0.004, 0.01 and 0.03 CPUs above V0's at 50, 200 and 500
req/s. At 200 and 500 req/s its repeats (0.169 to
0.176 and 0.362 to 0.369 CPUs) do not overlap V0's (0.158 to 0.162 and 0.333 to 0.341). Its
memory is 16, 23 and 4 MiB above V0's, and its startup 320 ms.

V4 does not lower the cost. Its p50 and p90 match V3 at every rate, and its p99 at
500 req/s is 0.18 ms higher. At 200 req/s the p99 repeats of V3 and V4 overlap. Its CPU matches V3's at 50 req/s (0.08), is 0.03
CPUs higher at 200 (0.23 against 0.20, with no overlap between the repeats) and about the same at
500 (0.49 against 0.48, with overlapping repeats). It uses 54 to 79 MiB less memory than V3.
Its GC counts vary far more than V3's, for example 516 to 839 at 200 req/s against 340 to 357.

## JFR findings

From the recordings of the 2026-12-26 load runs (`report.md`, Resources tables):

- V3 allocates 86 to 88% more than V0 at every rate, about 140 KB more per request.
- Memory grows far more than the live heap. At 500 req/s the container takes 188 MiB more and
  the live heap after a full GC 25 MiB more. The runs record no breakdown of the rest (no NMT).
- G1 sizes the heap differently per run, and GC count, memory and CPU move together. V3 ran
  fewer collections than V0 at every rate (131 against 233 at 50 req/s, 347 against 678 at 200,
  911 against 1,119 at 500), with a larger container. V4 ran more collections than V3 and a
  smaller container, with GC counts that differ widely between its repeats. Read GC figures as
  ranges.
- V3 has 64 more threads than V0 at 500 req/s, 5 more at 200 and 9 more at 50. The count is the
  highest JFR sample in the window.

The execution samples of one recording each, V3 and V0 at 500 req/s (`V3-500-1` and `V0-500-1`),
show where the extra CPU goes. V3 has 63% more samples. Counted by the first frame that is not
JDK code, the largest increases are, in order:

1. Masking: `MaskingEngine` and the `MaskingRules` prefilter.
2. Micrometer's observation and tag handling (`KeyValues`, `Tags`, `Observation$Context`).
3. datasource-micrometer's proxy and observation listener, which wrap every JDBC call.
4. The request wrappers and Logback's MDC adapter.
5. The trace store and the conversion of spans to OpenTelemetry's data.

This is a single recording per variant, so read the order as a hint.

The earlier dry-run profile of V3 ranked the same areas, before the request-path fixes. It named
a Spring AOP proxy for every JDBC object as the largest cost, and the measured code no longer
builds one (`jdbc.datasource-proxy.type=PROXY`, until datasource-micrometer#136 is released).
No percentages from it are kept here.

## Rerunning the measurement

1. Build the snapshot to measure on `dev`, and note its version and commit.
2. Build the three app images with `overhead/app/build-images.sh docker <peekaboot.version>`, and
   the JMH jar with `./mvnw -pl peekaboot-benchmarks -am verify`.
3. Run `preflight`, `run`, `startup` and `jmh` on the host, then `cleanup`, `purge-images` and
   `verify`, as [Running a session on a remote host](#running-a-session-on-a-remote-host)
   describes. A full session takes about 12 hours; split it over nights by rate.
4. Copy the session directory back, run the report tool on it, and commit `summary.csv`,
   `report.md` and `manifest.txt` under `results/<date>/`.
5. Update the measured commit in [Before a release](#before-a-release) and the Results table.
6. Update the site's figures from the new `report.md`.

## Before a release

The site publishes the figures with each release, so they must still describe the released code.
Before a release, diff the code that runs for every request against the measured commit,
`e4fba98d`:

```bash
git diff --stat e4fba98d HEAD -- \
    peekaboot-backend/src/main/java/org/peekaboot/backend/tracing \
    peekaboot-backend/src/main/java/org/peekaboot/backend/masking \
    peekaboot-backend/src/main/java/org/peekaboot/backend/security/DashboardAccessInterceptor.java \
    peekaboot-backend/src/main/java/org/peekaboot/backend/security/DashboardAccess.java \
    peekaboot-backend/src/main/java/org/peekaboot/backend/config/PeekabootHandlers.java \
    peekaboot-backend/src/main/java/org/peekaboot/backend/analysis/ConnectionHeld.java \
    peekaboot-backend/src/main/java/org/peekaboot/backend/analysis/DbSpans.java \
    peekaboot-backend/src/main/java/org/peekaboot/backend/analysis/CallTypes.java \
    peekaboot-backend/src/main/java/org/peekaboot/backend/analysis/SystemNames.java \
    peekaboot-backend/src/main/java/org/peekaboot/backend/config/ContainerRequests.java \
    peekaboot-backend/src/main/java/org/peekaboot/backend/systems \
    peekaboot-spring-boot-autoconfigure/src/main/java/org/peekaboot/autoconfigure/DashboardAccessConfiguration.java \
    peekaboot-spring-boot-autoconfigure/src/main/resources/peekaboot-defaults.yml
```

The paths cover:

- everything under `tracing`: the request capture filter, the log appender, the SQL literal
  masker and the rest of the JDBC observation, the handler interceptor and the span exporter's
  conversion;
- masking (`masking`, which holds `MaskingEngine`);
- the dashboard guard's access check on every handler mapping (`DashboardAccessInterceptor`,
  `DashboardAccess`, `PeekabootHandlers` and `DashboardAccessConfiguration`);
- the CONNECTION_HELD detection and the pool lookup it shares with the JDBC spans
  (`ConnectionHeld`, `DbSpans`);
- the connected systems' live counting (`systems`, and `CallTypes` and `SystemNames`, which name a
  span's system) and the caller's address the capture filter reads (`ContainerRequests`);
- the defaults file (`peekaboot-defaults.yml`), which sets what Peekaboot does out of the box.

With no output, the published figures hold for the release, and the site may name it. Any output
means they may no longer hold. Read the diff. Rerun the measurement, or say on the site which
release the figures describe.

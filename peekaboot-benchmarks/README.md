# peekaboot-benchmarks

Benchmarks that measure what Peekaboot costs a host application. The module builds with the
rest of the reactor in Maven and Gradle and is never published.

It holds two things:

- JMH micro-benchmarks in `src/jmh/java` (`org.peekaboot.benchmarks.jmh`).
- The overhead report tool in `src/main/java` (`org.peekaboot.benchmarks.report`).

The container-based overhead benchmark itself sits in `overhead/`. Its `app/pom.xml` is not a
module and stays out of both builds.

Methodology and results are written up here once the first session is done.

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

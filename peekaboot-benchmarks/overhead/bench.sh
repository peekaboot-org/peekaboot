#!/usr/bin/env bash
# Session runner for the production-overhead benchmark.
#
# Usage: bench.sh <preflight|run|startup|cleanup|purge-images|verify>
#        bench.sh jmh [JMH options, e.g. -f 1 -wi 1 -i 1 for a smoke run]
#
# It touches only containers and the network named peekaboot-bench*, labelled peekaboot-bench=1,
# and publishes no ports. Two sessions cannot share a host, because cleanup removes every labelled
# resource. Preflight snapshots the host's containers, networks, volumes and images into
# <session>/snapshot before it pulls. It pulls only the images the host lacks, because a pull can
# move a tag that a production container uses. purge-images removes the peekaboot-bench-app images
# and the pulled images the snapshot did not have. verify cleans up and exits 1 if the host differs
# from the snapshot.
#
# Settings (environment):
#   BENCH_CLI          podman or docker (required, no default)
#   BENCH_OUT          session directory (default ./bench-out/<timestamp>)
#   BENCH_CPUS_APP     cpuset of the app (default 2-3), BENCH_CPUS_DB (4-5), BENCH_CPUS_LOAD (6-7)
#   BENCH_MEM_APP      memory limit of the app and of JMH (default 2g), BENCH_XMX (default 1g)
#   BENCH_MEM_DB       memory limit of Postgres (default 1g), BENCH_MEM_LOAD of k6 (default 2g)
#   BENCH_VARIANTS     default "V0 V1 V2 V3 V4"
#   BENCH_RATES        requests per second (default "50 200 500")
#   BENCH_REPEATS      default 3
#   BENCH_WARMUP       default 5m, BENCH_MEASURE default 10m
#   BENCH_STARTS       cold starts per variant (default 20)
#   BENCH_NOISE_MAX    busy % of the CPUs outside the three cpusets that aborts (default 25)
#   BENCH_COMMIT       app commit, for the manifest (required by preflight, run, startup and jmh)
#   BENCH_DISK_MIN     free space preflight needs in the CLI's storage and the session dir (default 5g)
#   BENCH_JMH_JAR      default <module>/target/peekaboot-benchmarks.jar
#   BENCH_CGROUP_CONTROLLERS  file the podman cpuset check reads (default: the user@ service's)
#   BENCH_K6_IMAGE     default docker.io/grafana/k6:2.4.0
#
# CPU window of a measured run. Each run dir holds cpu-before.stat and cpu-after.stat (the app
# container's cgroup cpu.stat) with cpu-before.time and cpu-after.time next to them. A .time file
# is one line, the first field of /proc/uptime in seconds (CLOCK_BOOTTIME, 10 ms resolution),
# read inside the app container in the same exec as the stat. The after sample is taken as soon
# as the measure k6 run ends, before the summary copy and before JFR.stop. CPU seconds divided by
# the difference of the two times is the load of the window.
#
# Noise. A sample is the busy share of the CPUs outside BENCH_CPUS_APP/DB/LOAD between two reads of
# /proc/stat 10 s apart. Busy is user, nice, system, irq, softirq and steal time. It counts every
# process on the host, root's containers and services too. Preflight takes six samples and aborts on
# their mean; run, startup and jmh take one before each run, variant and JMH, and abort on it.
#
# App images are the local peekaboot-bench-app:<tag>. The first of localhost/..., docker.io/library/...
# (what podman load of a docker save gives) and the bare name that the CLI knows is used.
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

CLI=${BENCH_CLI:-}
OUT=${BENCH_OUT:-$PWD/bench-out/$(date +%Y%m%d-%H%M%S)}
CPUS_APP=${BENCH_CPUS_APP:-2-3}
CPUS_DB=${BENCH_CPUS_DB:-4-5}
CPUS_LOAD=${BENCH_CPUS_LOAD:-6-7}
MEM_APP=${BENCH_MEM_APP:-2g}
MEM_DB=${BENCH_MEM_DB:-1g}
MEM_LOAD=${BENCH_MEM_LOAD:-2g}
XMX=${BENCH_XMX:-1g}
# G1 pinned, because the JVM picks Serial below 2 CPUs or 1792 MB.
JAVA_OPTS="-Xmx$XMX -XX:+UseG1GC"
VARIANTS=${BENCH_VARIANTS:-V0 V1 V2 V3 V4}
RATES=${BENCH_RATES:-50 200 500}
REPEATS=${BENCH_REPEATS:-3}
WARMUP=${BENCH_WARMUP:-5m}
MEASURE=${BENCH_MEASURE:-10m}
STARTS=${BENCH_STARTS:-20}
NOISE_MAX=${BENCH_NOISE_MAX:-25}
NOISE_WINDOW=10
COMMIT=${BENCH_COMMIT:-}
DISK_MIN=${BENCH_DISK_MIN:-5g}
JMH_JAR=${BENCH_JMH_JAR:-$here/../target/peekaboot-benchmarks.jar}
UID_NUM=$(id -u)
CGROUP_CONTROLLERS=${BENCH_CGROUP_CONTROLLERS:-/sys/fs/cgroup/user.slice/user-$UID_NUM.slice/user@$UID_NUM.service/cgroup.controllers}

# Fully qualified, because podman on Rocky enforces short-name resolution.
PG_IMAGE=docker.io/library/postgres:19.0
CURL_IMAGE=docker.io/curlimages/curl:8.22.0
K6_IMAGE=${BENCH_K6_IMAGE:-docker.io/grafana/k6:2.4.0}

NETWORK=peekaboot-bench
APP=peekaboot-bench-app
DB=peekaboot-bench-db
K6=peekaboot-bench-k6
JMH=peekaboot-bench-jmh
PROBE=peekaboot-bench-probe
LABEL=(--label peekaboot-bench=1)
BASE_URL=http://$APP:8080

DB_USER=petclinic
DB_NAME=petclinic

# Needs bash to see signals while a child runs, so every long wait goes through this.
wait_for() {
  local pid=$1
  local rc=0
  wait "$pid" || rc=$?
  return "$rc"
}

pause() {
  sleep "$1" &
  wait_for $!
}

log() {
  echo "[bench $(date +%H:%M:%S)] $*" >&2
}

die() {
  log "ABORT: $*"
  exit 1
}

cleanup() {
  trap '' INT TERM
  # The dispatch below has already died on a missing CLI; this is the exit trap of that abort.
  { [ -n "$CLI" ] && command -v "$CLI" >/dev/null 2>&1; } || return 0
  local names
  names=$("$CLI" ps -a --filter label=peekaboot-bench=1 --format '{{.Names}}' 2>/dev/null || true)
  for name in $names; do
    case $name in
      peekaboot-bench-*) "$CLI" rm -f -v "$name" >/dev/null 2>&1 || true ;;
    esac
  done
  if bench_network_exists; then
    "$CLI" network rm "$NETWORK" >/dev/null 2>&1 || true
  fi
  # Cleanup also runs at the start of a session, which must stay interruptible.
  trap 'exit 130' INT
  trap 'exit 143' TERM
}

# A missing CLI must end every subcommand loudly, because cleanup swallows CLI errors.
require_cli() {
  [ -n "$CLI" ] || die "BENCH_CLI is not set, set BENCH_CLI=podman or docker to the CLI the session used"
  command -v "$CLI" >/dev/null 2>&1 ||
    die "BENCH_CLI=$CLI is not on PATH, set BENCH_CLI=podman or docker to the CLI the session used"
}

trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

bench_network_exists() {
  "$CLI" network ls --filter label=peekaboot-bench=1 --format '{{.Name}}' | grep -x "$NETWORK" >/dev/null
}

ensure_network() {
  if bench_network_exists; then
    return 0
  fi
  if "$CLI" network inspect "$NETWORK" >/dev/null 2>&1; then
    die "network $NETWORK exists without the label peekaboot-bench=1, so it is not ours"
  fi
  "$CLI" network create "${LABEL[@]}" "$NETWORK" >/dev/null
}

# Sets TAG, VENV (extra -e arguments) and HEALTH (expected status of the Peekaboot health URL).
select_variant() {
  VENV=()
  HEALTH=404
  case $1 in
    V0) TAG=baseline ;;
    V1) TAG=peekaboot ;;
    V2)
      TAG=otel
      VENV=(
        -e MANAGEMENT_TRACING_SAMPLING_PROBABILITY=1.0
        -e MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED=false
        -e MANAGEMENT_OTLP_METRICS_EXPORT_ENABLED=false
        -e MANAGEMENT_LOGGING_EXPORT_OTLP_ENABLED=false
      )
      ;;
    V3)
      TAG=peekaboot
      VENV=(-e PEEKABOOT_ENABLED=true -e "PEEKABOOT_SECURITY_PASSWORD=$PASSWORD")
      HEALTH=401
      ;;
    V4)
      TAG=peekaboot
      VENV=(-e PEEKABOOT_ENABLED=true -e "PEEKABOOT_SECURITY_PASSWORD=$PASSWORD"
        -e MANAGEMENT_TRACING_SAMPLING_PROBABILITY=0.1)
      HEALTH=401
      ;;
    *) die "unknown variant $1" ;;
  esac
}

# "2-3,6" -> "2,3,6", so cpuset spellings compare equal.
normalize_cpuset() {
  echo "$1" | tr ',' '\n' | awk -F- 'NF == 2 { for (i = $1; i <= $2; i++) print i; next } { print $1 }' |
    sort -n | paste -sd, -
}

# docker and podman read k, m and g as powers of 1024.
to_bytes() {
  awk -v v="$1" 'BEGIN {
    n = v + 0; u = tolower(substr(v, length(v)))
    if (u == "k") n *= 1024; else if (u == "m") n *= 1024 ^ 2; else if (u == "g") n *= 1024 ^ 3
    printf "%d\n", n }'
}

# A host that ignores --cpuset-cpus or --memory makes every number meaningless, so a mismatch ends the session.
# Usage: assert_limits <container> <cpuset> [memory]
assert_limits() {
  local container=$1 want_cpus want_mem got
  want_cpus=$(normalize_cpuset "$2")
  got=$("$CLI" exec "$container" cat /sys/fs/cgroup/cpuset.cpus.effective) ||
    die "$container: cannot read cpuset.cpus.effective"
  [ "$(normalize_cpuset "$got")" = "$want_cpus" ] ||
    die "$container runs on cpus $got, expected $2: the host ignores --cpuset-cpus"
  if [ -n "${3:-}" ]; then
    want_mem=$(to_bytes "$3")
    got=$("$CLI" exec "$container" cat /sys/fs/cgroup/memory.max) ||
      die "$container: cannot read memory.max"
    [ "$got" = "$want_mem" ] ||
      die "$container memory.max is $got, expected $want_mem ($3): the host ignores --memory"
  fi
}

# Echoes the name under which the CLI knows our local image.
app_image() {
  local name
  for name in "localhost/peekaboot-bench-app:$1" "docker.io/library/peekaboot-bench-app:$1" "peekaboot-bench-app:$1"; do
    if "$CLI" image inspect "$name" >/dev/null 2>&1; then
      echo "$name"
      return 0
    fi
  done
  die "image peekaboot-bench-app:$1 not found, run app/build-images.sh and load it"
}

PASSWORD=$(head -c 16 /dev/urandom | od -An -tx1 | tr -d ' \n')

ONLINE_CPUS=$(awk '/^cpu[0-9]/ { print substr($1, 4) }' /proc/stat | paste -sd, -)

OTHER_CPUS=$(awk -v bench=",$(normalize_cpuset "$CPUS_APP,$CPUS_DB,$CPUS_LOAD")," \
  '/^cpu[0-9]/ && index(bench, "," substr($1, 4) ",") == 0 { print substr($1, 4) }' /proc/stat | paste -sd, -)

# Sets NOISE to one sample. No command substitution, so a signal ends the pause at once.
measure_noise() {
  [ -n "$OTHER_CPUS" ] || die "no CPU outside the bench cpusets to measure noise on"
  local before after
  before=$(grep '^cpu[0-9]' /proc/stat)
  pause "$NOISE_WINDOW"
  after=$(grep '^cpu[0-9]' /proc/stat)
  # Guest time is left out because user and nice already include it.
  NOISE=$(printf '%s\n---\n%s\n' "$before" "$after" | awk -v others=",$OTHER_CPUS," '
    $0 == "---" { second = 1; next }
    index(others, "," substr($1, 4) ",") == 0 { next }
    { busy = $2 + $3 + $4 + $7 + $8 + $9; total = busy + $5 + $6
      if (second) { db += busy - b[$1]; dt += total - t[$1] } else { b[$1] = busy; t[$1] = total } }
    END { printf "%.1f\n", (dt > 0 ? 100 * db / dt : 0) }')
}

noise_check() {
  measure_noise
  echo "$NOISE"
  awk -v s="$NOISE" -v m="$NOISE_MAX" 'BEGIN { exit !(s <= m) }' ||
    die "CPUs $OTHER_CPUS outside the bench cpusets are $NOISE% busy, limit $NOISE_MAX"
}

start_db() {
  "$CLI" run -d --name "$DB" "${LABEL[@]}" --network "$NETWORK" --cpuset-cpus "$CPUS_DB" --memory "$MEM_DB" \
    -e POSTGRES_USER="$DB_USER" -e POSTGRES_PASSWORD="$DB_USER" -e POSTGRES_DB="$DB_NAME" \
    "$PG_IMAGE" >/dev/null
  assert_limits "$DB" "$CPUS_DB" "$MEM_DB"
  # TCP, because the init phase's temporary server listens on the socket only.
  local i
  for ((i = 0; i < 90; i++)); do
    if "$CLI" exec "$DB" pg_isready -q -h 127.0.0.1 -U "$DB_USER" -d "$DB_NAME"; then
      return 0
    fi
    pause 1
  done
  die "Postgres did not become ready"
}

start_app() {
  local image
  image=$(app_image "$TAG")
  "$CLI" run -d --name "$APP" "${LABEL[@]}" --network "$NETWORK" \
    --cpuset-cpus "$CPUS_APP" --memory "$MEM_APP" \
    -e "JAVA_OPTS=$JAVA_OPTS" \
    -e SPRING_PROFILES_ACTIVE=postgres \
    -e "POSTGRES_URL=jdbc:postgresql://$DB:5432/$DB_NAME" \
    -e POSTGRES_USER="$DB_USER" -e POSTGRES_PASS="$DB_USER" \
    "${VENV[@]}" "$image" >/dev/null
  assert_limits "$APP" "$CPUS_APP" "$MEM_APP"
}

remove_app_and_db() {
  "$CLI" rm -f -v "$APP" "$DB" >/dev/null 2>&1 || true
}

# Polls inside a container on the network, prints /proc/uptime seconds at the first 200.
# Uptime is host-wide and the curl image's date has no sub-second output.
# Usage: probe_200 <url> <interval seconds> <tries>
probe_200() {
  # shellcheck disable=SC2016 # the script runs in the container, which expands it
  "$CLI" run --rm --name "$PROBE" "${LABEL[@]}" --network "$NETWORK" --cpuset-cpus "$CPUS_LOAD" \
    --entrypoint sh "$CURL_IMAGE" -c '
      i=0
      while [ "$i" -lt "$3" ]; do
        code=$(curl -s -o /dev/null --max-time 2 -w "%{http_code}" "$1")
        if [ "$code" = 200 ]; then cut -d " " -f1 /proc/uptime; exit 0; fi
        sleep "$2"
        i=$((i + 1))
      done
      exit 1' sh "$1" "$2" "$3"
}

http_status() {
  "$CLI" run --rm --name "$PROBE" "${LABEL[@]}" --network "$NETWORK" --cpuset-cpus "$CPUS_LOAD" \
    "$CURL_IMAGE" -s -o /dev/null --max-time 10 -w '%{http_code}' "$1"
}

# For a container that start -a has just started, so exec gets a moment.
# Usage: assert_running_limits <container> <cpuset> <memory>
assert_running_limits() {
  local i
  for ((i = 0; i < 20; i++)); do
    if "$CLI" exec "$1" true >/dev/null 2>&1; then
      assert_limits "$@"
      return 0
    fi
    pause 0.25
  done
  die "$1 did not start"
}

# Usage: run_k6 <duration> <rate> <summary file or ""> <exit file> [sample dir]
# With a sample dir, the app's cgroup is sampled right before k6 starts and right after it ends.
run_k6() {
  local duration=$1 rate=$2 summary=$3 exit_file=$4 sample_dir=${5:-} pid rc=0
  "$CLI" create --name "$K6" "${LABEL[@]}" --network "$NETWORK" --cpuset-cpus "$CPUS_LOAD" --memory "$MEM_LOAD" \
    -e "BASE_URL=$BASE_URL" -e "RATE=$rate" -e "DURATION=$duration" \
    "$K6_IMAGE" run --quiet --no-color --summary-trend-stats "avg,min,med,max,p(90),p(95),p(99),p(99.9)" \
    --summary-export /tmp/summary.json \
    /tmp/petclinic-mix.js >/dev/null
  "$CLI" cp "$here/k6/petclinic-mix.js" "$K6:/tmp/petclinic-mix.js"
  if [ -n "$sample_dir" ]; then
    sample_cgroup "$sample_dir" before
  fi
  "$CLI" start -a "$K6" >"$exit_file.log" 2>&1 &
  pid=$!
  assert_running_limits "$K6" "$CPUS_LOAD" "$MEM_LOAD"
  wait_for "$pid" || rc=$?
  if [ -n "$sample_dir" ]; then
    sample_cgroup "$sample_dir" after
  fi
  echo "$rc" >"$exit_file"
  if [ -n "$summary" ]; then
    "$CLI" cp "$K6:/tmp/summary.json" "$summary" || log "k6 wrote no summary"
  fi
  "$CLI" rm -f "$K6" >/dev/null
}

# Writes <dir>/cpu-<when>.time and .stat, and for "after" also memory.current and memory.stat.
# One exec, so the timestamp and the counters are read together.
sample_cgroup() {
  local dir=$1 when=$2
  "$CLI" exec "$APP" sh -c '
    cut -d " " -f1 /proc/uptime
    echo ---
    cat /sys/fs/cgroup/cpu.stat
    echo ---
    cat /sys/fs/cgroup/memory.current
    echo ---
    cat /sys/fs/cgroup/memory.stat' |
    awk -v dir="$dir" -v when="$when" '
      $0 == "---" { section++; next }
      section == 0 { print > (dir "/cpu-" when ".time") }
      section == 1 { print > (dir "/cpu-" when ".stat") }
      section == 2 && when == "after" { print > (dir "/memory.current") }
      section == 3 && when == "after" { print > (dir "/memory.stat") }'
}

check_invalid() {
  local dir=$1 reasons=() rc line
  rc=$(<"$dir/k6-exit")
  if [ "$rc" != 0 ]; then
    reasons+=("k6 exit code $rc")
  fi
  # The /oups exception is expected traffic in the mix.
  line=$(grep -Ei 'failed to export|exporter|otlp|connection (refused|reset|is closed|timed out)|HikariPool.*(timeout|exception)|PSQLException|SocketException' "$dir/app.log" |
    grep -Evi 'oups|controller used to showcase' | head -n 1 || true)
  if [ -n "$line" ]; then
    reasons+=("app.log: $line")
  fi
  if [ "${#reasons[@]}" -gt 0 ]; then
    printf '%s\n' "${reasons[@]}" >"$dir/invalid"
    log "run invalid: ${reasons[0]}"
  fi
}

run_one() {
  local variant=$1 rate=$2 repeat=$3
  local dir=$OUT/runs/$variant-$rate-$repeat count status
  # A rerun into the same session must not keep an earlier attempt's files, such as invalid.
  rm -rf "$dir"
  mkdir -p "$dir"
  log "run $variant rate=$rate repeat=$repeat"
  noise_check >"$dir/noise"

  select_variant "$variant"
  start_db
  start_app
  probe_200 "$BASE_URL/" 1 240 >/dev/null || die "$variant: app did not answer 200 on /"

  status=$(http_status "$BASE_URL/peekaboot/api/health")
  [ "$status" = "$HEALTH" ] || die "$variant: health status $status, expected $HEALTH"

  count=$("$CLI" exec "$DB" psql -At -U "$DB_USER" -d "$DB_NAME" -c 'select count(*) from owners')
  [ "$count" = 10 ] || die "$variant: $count owners, expected 10 from a fresh database"
  "$CLI" exec -i "$DB" psql -q -v ON_ERROR_STOP=1 -U "$DB_USER" -d "$DB_NAME" \
    <"$here/k6/visit-targets.sql" >/dev/null

  run_k6 "$WARMUP" "$rate" "" "$dir/k6-warmup-exit"
  "$CLI" exec "$APP" jcmd 1 JFR.start name=bench >/dev/null

  run_k6 "$MEASURE" "$rate" "$dir/k6-summary.json" "$dir/k6-exit" "$dir"
  "$CLI" exec "$APP" jcmd 1 JFR.stop name=bench filename=/tmp/app.jfr >/dev/null

  "$CLI" exec "$APP" jcmd 1 VM.flags >"$dir/vm-flags.txt"
  "$CLI" exec "$APP" jcmd 1 GC.run >/dev/null
  "$CLI" exec "$APP" jcmd 1 GC.heap_info >"$dir/heap-info.txt"
  "$CLI" cp "$APP:/tmp/app.jfr" "$dir/app.jfr"
  "$CLI" logs "$APP" >"$dir/app.log" 2>&1

  check_invalid "$dir"
  remove_app_and_db
}

write_manifest() {
  local noise_samples=$1 tag image
  {
    echo "date=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    echo "commit=$COMMIT"
    echo "cli=$("$CLI" --version)"
    echo "kernel=$(uname -r)"
    echo "nproc=$(nproc)"
    echo "cpus_app=$CPUS_APP cpus_db=$CPUS_DB cpus_load=$CPUS_LOAD"
    echo "mem_app=$MEM_APP mem_db=$MEM_DB mem_load=$MEM_LOAD java_opts=$JAVA_OPTS"
    echo "variants=$VARIANTS rates=$RATES repeats=$REPEATS warmup=$WARMUP measure=$MEASURE starts=$STARTS"
    for tag in baseline otel peekaboot; do
      image=$(app_image "$tag")
      echo "image peekaboot-bench-app:$tag id=$("$CLI" image inspect --format '{{.Id}}' "$image")" \
        "peekaboot_version=$("$CLI" image inspect --format '{{index .Config.Labels "org.peekaboot.bench.version"}}' "$image")"
    done
    echo "--- java -version of peekaboot-bench-app:baseline, the base of every app image and the JMH image"
    "$CLI" run --rm --name "$PROBE" "${LABEL[@]}" --network none --entrypoint java "$(app_image baseline)" -version 2>&1
    for image in "${PULLED_IMAGES[@]}"; do
      echo "image $image repodigests=$("$CLI" image inspect --format '{{json .RepoDigests}}' "$image")"
    done
    echo "--- lscpu"
    lscpu
    echo "--- free -m"
    free -m
    echo "--- other containers, for information (the noise samples count all host load)"
    "$CLI" ps --format '{{.Names}} {{.Image}}' | grep -v '^peekaboot-bench-' || true
    echo "--- busy % of CPUs $OTHER_CPUS, one ${NOISE_WINDOW} s sample per line"
    cat "$noise_samples"
  } >"$OUT/manifest.txt"
}

PULLED_IMAGES=("$PG_IMAGE" "$CURL_IMAGE" "$K6_IMAGE")

positive_integer() {
  [[ $1 =~ ^[1-9][0-9]*$ ]]
}

# Usage: validate_cpuset <setting name> <cpuset>
validate_cpuset() {
  local name=$1 cpuset=$2 cpu
  [[ $cpuset =~ ^[0-9]+(-[0-9]+)?(,[0-9]+(-[0-9]+)?)*$ ]] ||
    die "$name: $cpuset is not a cpuset such as 2-3 or 0,4-5"
  for cpu in $(normalize_cpuset "$cpuset" | tr ',' ' '); do
    case ",$ONLINE_CPUS," in
      *",$cpu,"*) ;;
      *) die "$name: CPU $cpu is not online on this host (online: $ONLINE_CPUS)" ;;
    esac
  done
}

# Ends the session before any container starts if a setting would fail it later.
validate_settings() {
  local variant rate
  [ -n "$COMMIT" ] || die "BENCH_COMMIT is not set, the session needs the app commit it measures"
  [ -n "${VARIANTS//[[:space:]]/}" ] || die "BENCH_VARIANTS is empty"
  for variant in $VARIANTS; do
    case $variant in
      V[0-4]) ;;
      *) die "BENCH_VARIANTS: unknown variant $variant, expected V0 to V4" ;;
    esac
  done
  [ -n "${RATES//[[:space:]]/}" ] || die "BENCH_RATES is empty"
  for rate in $RATES; do
    positive_integer "$rate" || die "BENCH_RATES: $rate is not a positive integer"
  done
  positive_integer "$REPEATS" || die "BENCH_REPEATS: $REPEATS is not a positive integer"
  positive_integer "$STARTS" || die "BENCH_STARTS: $STARTS is not a positive integer"
  validate_cpuset BENCH_CPUS_APP "$CPUS_APP"
  validate_cpuset BENCH_CPUS_DB "$CPUS_DB"
  validate_cpuset BENCH_CPUS_LOAD "$CPUS_LOAD"
  [ -n "$OTHER_CPUS" ] || die "the cpusets cover every online CPU ($ONLINE_CPUS), noise needs at least one CPU outside them"
}

# The images take about 1.5 GB and each run adds a JFR recording, in the container and in the session dir.
check_disk() {
  local storage dir avail want
  if [ "$CLI" = podman ]; then
    storage=$("$CLI" info --format '{{.Store.GraphRoot}}')
  else
    storage=$("$CLI" info --format '{{.DockerRootDir}}')
  fi
  want=$(to_bytes "$DISK_MIN")
  for dir in "$storage" "$OUT"; do
    avail=$(df -Pk "$dir" | awk 'NR == 2 { printf "%.0f\n", $4 * 1024 }')
    [ "$avail" -ge "$want" ] ||
      die "$dir has $((avail / 1024 / 1024)) MiB free, a session needs $DISK_MIN (BENCH_DISK_MIN)"
  done
}

check_cpuset() {
  if [ "$CLI" != podman ]; then
    return 0
  fi
  if ! grep -qw cpuset "$CGROUP_CONTROLLERS" 2>/dev/null; then
    die "cpuset is not delegated to user $UID_NUM ($CGROUP_CONTROLLERS). Root work is needed: add cpuset to Delegate= in a user@.service drop-in."
  fi
}

# Writes the host's containers, networks, volumes and images to <dir>/<kind>.txt, sorted.
snapshot_state() {
  local dir=$1 ids
  mkdir -p "$dir"
  ids=$("$CLI" ps -aq)
  if [ -n "$ids" ]; then
    # shellcheck disable=SC2086 # one argument per ID
    "$CLI" container inspect --format '{{.Id}} {{.Name}} {{.State.Status}} {{.Image}}' $ids |
      sed 's# /# #' | sort >"$dir/containers.txt"
  else
    : >"$dir/containers.txt"
  fi
  "$CLI" network ls --format '{{.ID}} {{.Name}}' | sort >"$dir/networks.txt"
  "$CLI" volume ls --format '{{.Name}}' | sort >"$dir/volumes.txt"
  "$CLI" images --no-trunc --format '{{.ID}} {{.Repository}}:{{.Tag}}' | sort >"$dir/images.txt"
}

APP_IMAGE_REF='(^| |/)peekaboot-bench-app:'

# Once per session dir, so a repeated preflight still knows what the host had before the first.
take_snapshot() {
  local snapshot=$OUT/snapshot image
  if [ -d "$snapshot" ]; then
    log "keeping the snapshot of an earlier preflight in $snapshot"
    return 0
  fi
  snapshot_state "$snapshot.tmp"
  # The app images are loaded before preflight but must be gone at the end.
  grep -Ev "$APP_IMAGE_REF" "$snapshot.tmp/images.txt" >"$snapshot.tmp/images.kept" || true
  mv "$snapshot.tmp/images.kept" "$snapshot.tmp/images.txt"
  for image in "${PULLED_IMAGES[@]}"; do
    "$CLI" image inspect "$image" >/dev/null 2>&1 || echo "$image"
  done >"$snapshot.tmp/pulled-absent.txt"
  mv "$snapshot.tmp" "$snapshot"
}

remove_image() {
  if "$CLI" rmi "$1" >/dev/null; then
    log "removed image $1"
  else
    log "kept image $1, rmi failed"
  fi
}

cmd_purge_images() {
  local absent=$OUT/snapshot/pulled-absent.txt ref
  [ -f "$absent" ] || die "no $absent, set BENCH_OUT to the session dir that preflight wrote"
  cleanup
  for ref in $("$CLI" images --format '{{.Repository}}:{{.Tag}}' | grep -E "$APP_IMAGE_REF" || true); do
    remove_image "$ref"
  done
  while read -r ref; do
    if "$CLI" image inspect "$ref" >/dev/null 2>&1; then
      remove_image "$ref"
    fi
  done <"$absent"
}

cmd_verify() {
  local snapshot=$OUT/snapshot now=$OUT/verify kind rc=0
  [ -d "$snapshot" ] || die "no $snapshot, set BENCH_OUT to the session dir that preflight wrote"
  cleanup
  rm -rf "$now"
  snapshot_state "$now"
  for kind in containers networks volumes images; do
    if ! diff -u "$snapshot/$kind.txt" "$now/$kind.txt" >"$now/$kind.diff"; then
      log "$kind differ from the preflight snapshot:"
      cat "$now/$kind.diff" >&2
      rc=1
    fi
  done
  [ "$rc" = 0 ] || exit 1
  log "verify ok: containers, networks, volumes and images match the preflight snapshot"
}

cmd_preflight() {
  validate_settings
  mkdir -p "$OUT"
  check_cpuset
  check_disk
  cleanup
  take_snapshot
  local image
  # A pull can move a tag that a container of the host uses, so only absent refs are pulled.
  while read -r image; do
    log "pulling $image"
    "$CLI" pull -q "$image" >/dev/null
  done <"$OUT/snapshot/pulled-absent.txt"
  local samples=$OUT/noise-samples.txt mean max i
  : >"$samples"
  log "sampling CPUs $OTHER_CPUS for $((6 * NOISE_WINDOW)) s"
  for ((i = 0; i < 6; i++)); do
    measure_noise
    echo "$NOISE" >>"$samples"
  done
  mean=$(awk '{ s += $1 } END { printf "%.1f", s / NR }' "$samples")
  max=$(sort -n "$samples" | tail -n 1)
  write_manifest "$samples"
  echo "noise_mean=$mean noise_max=$max" >>"$OUT/manifest.txt"
  rm -f "$samples"
  awk -v s="$mean" -v m="$NOISE_MAX" 'BEGIN { exit !(s <= m) }' ||
    die "CPUs $OTHER_CPUS outside the bench cpusets are $mean% busy on average, limit $NOISE_MAX"
  log "preflight ok, manifest in $OUT/manifest.txt"
}

cmd_run() {
  validate_settings
  mkdir -p "$OUT/runs"
  cleanup
  ensure_network
  [ -f "$OUT/manifest.txt" ] || log "no manifest.txt, run preflight first for a real session"
  local repeat rate variant
  for ((repeat = 1; repeat <= REPEATS; repeat++)); do
    for rate in $RATES; do
      for variant in $VARIANTS; do
        run_one "$variant" "$rate" "$repeat"
      done
    done
  done
  log "session finished"
}

cmd_startup() {
  validate_settings
  mkdir -p "$OUT/startup"
  cleanup
  ensure_network
  local variant n t0 t1 boot probe_out
  # Rounds go outside so host drift spreads over all variants instead of landing on one.
  for ((n = 1; n <= STARTS; n++)); do
    noise_check >"$OUT/startup/round-$n.noise"
    for variant in $VARIANTS; do
      select_variant "$variant"
      log "startup $variant #$n"
      start_db
      probe_out=$OUT/startup/.probe
      # The probe runs first, so the clock starts as the app container is created.
      probe_200 "$BASE_URL/" 0.05 4800 >"$probe_out" &
      local probe_pid=$!
      t0=$(cut -d' ' -f1 /proc/uptime)
      start_app
      wait_for "$probe_pid" || die "$variant: app did not answer 200 on /"
      t1=$(<"$probe_out")
      boot=$("$CLI" logs "$APP" 2>&1 | sed -n 's/.*Started .* in \([0-9.]*\) seconds.*/\1/p' | head -n 1)
      [ -n "$boot" ] || die "$variant: no Started line in the app log"
      printf 'wall_ms=%s\nboot_s=%s\n' "$(awk -v a="$t0" -v b="$t1" 'BEGIN { printf "%d", (b - a) * 1000 }')" "$boot" >"$OUT/startup/$variant-$n.txt"
      remove_app_and_db
    done
  done
  rm -f "$OUT/startup/.probe"
}

cmd_jmh() {
  validate_settings
  [ -f "$JMH_JAR" ] || {
    echo "JMH jar not found: $JMH_JAR. Build the peekaboot-benchmarks module or set BENCH_JMH_JAR." >&2
    exit 2
  }
  mkdir -p "$OUT/jmh"
  cleanup
  noise_check >"$OUT/jmh/noise"
  local image pid rc=0
  # The app image, so the benchmarks run on the app's JDK build.
  image=$(app_image baseline)
  "$CLI" create --name "$JMH" "${LABEL[@]}" --network none --cpuset-cpus "$CPUS_APP" --memory "$MEM_APP" \
    --entrypoint java "$image" -jar /tmp/peekaboot-benchmarks.jar -rf json -rff /tmp/results.json "$@" >/dev/null
  "$CLI" cp "$JMH_JAR" "$JMH:/tmp/peekaboot-benchmarks.jar"
  "$CLI" start -a "$JMH" >"$OUT/jmh/jmh.log" 2>&1 &
  pid=$!
  assert_running_limits "$JMH" "$CPUS_APP" "$MEM_APP"
  wait_for "$pid" || rc=$?
  [ "$rc" = 0 ] || die "JMH exited with $rc, see $OUT/jmh/jmh.log"
  "$CLI" cp "$JMH:/tmp/results.json" "$OUT/jmh/results.json"
}

case ${1:-} in
  preflight | run | startup | jmh | cleanup | purge-images | verify) require_cli ;;
esac

case ${1:-} in
  preflight) cmd_preflight ;;
  run) cmd_run ;;
  startup) cmd_startup ;;
  jmh)
    shift
    cmd_jmh "$@"
    ;;
  cleanup) cleanup ;;
  purge-images) cmd_purge_images ;;
  verify) cmd_verify ;;
  *)
    echo "usage: $0 <preflight|run|startup|jmh|cleanup|purge-images|verify>" >&2
    exit 2
    ;;
esac

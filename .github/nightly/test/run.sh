#!/usr/bin/env bash
#
# Checks run-if-changed.sh against a fixture repository and a gh that answers from files, so
# what a nightly skips is pinned before a night depends on it. The query is checked once
# against the real gh by hand.
#
# Needs `git` and `jq` on PATH.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
WORK="$(mktemp -d)"
readonly HERE WORK
readonly GATE="$HERE/../run-if-changed.sh"
readonly REPO="$WORK/repo"
readonly GH_LOG="$WORK/gh.log"
readonly OUTPUT="$WORK/output"
readonly REPOSITORY="peekaboot-org/peekaboot"
readonly USAGE="usage: run-if-changed.sh <workflow-file> <job-regex> <pathspec>..."
# Read from the workflows, so the cases test the job regex and paths the nightlies really pass.
# xargs undoes the single quotes that pathspecs with parentheses need in a shell.
gate_arguments() {
    local workflow="$1" arguments
    arguments="$(sed -n "s/^ *run: \.github\/nightly\/run-if-changed\.sh $workflow //p" "$HERE/../../workflows/$workflow")"
    [ -n "$arguments" ] || { echo "no run-if-changed.sh call for $workflow in the workflow" >&2; exit 1; }
    echo "$arguments"
}
# The job regex is the first argument, always single-quoted.
workflow_job_regex() {
    gate_arguments "$1" | sed -E "s/^'([^']*)'.*/\1/"
}
workflow_pathspecs() {
    gate_arguments "$1" | sed -E "s/^'[^']*' //" | xargs -n1
}
PETCLINIC_JOBS="$(workflow_job_regex petclinic.yml)"
TESTING_APP_JOBS="$(workflow_job_regex cross-browser.yml)"
mapfile -t PETCLINIC < <(workflow_pathspecs petclinic.yml)
mapfile -t TESTING_APP < <(workflow_pathspecs cross-browser.yml)
readonly PETCLINIC_JOBS TESTING_APP_JOBS PETCLINIC TESTING_APP
trap 'rm -rf "$WORK"' EXIT

mkdir "$WORK/bin"
cat > "$WORK/bin/gh" << 'GH'
#!/usr/bin/env bash
echo "$*" >> "$GH_LOG"
case "$2" in
    */workflows/*) cat "$FAKE_GH/runs.json" ;;
    */runs/*/jobs*) id="${2#*/runs/}"; cat "$FAKE_GH/jobs-${id%%/*}.json" ;;
    *) echo "unexpected gh call: $*" >&2; exit 1 ;;
esac
GH
chmod +x "$WORK/bin/gh"

# The base commit holds one file of each kind the path sets tell apart. Each case branches
# from it, so every case starts from the same tree.
git init -q -b dev "$REPO"
git -C "$REPO" config user.email "fixture@example.invalid"
git -C "$REPO" config user.name "fixture"
# Anyone with signing on by default would otherwise have every fixture commit try to sign.
git -C "$REPO" config commit.gpgsign false
mkdir -p "$REPO/.mvn/wrapper" "$REPO/docs" "$REPO/peekaboot-backend" "$REPO/peekaboot-petclinic" "$REPO/peekaboot-testing-app"
echo base > "$REPO/pom.xml"
echo base > "$REPO/.mvn/wrapper/maven-wrapper.properties"
echo base > "$REPO/README.md"
echo base > "$REPO/docs/a.md"
echo base > "$REPO/peekaboot-backend/README.md"
echo base > "$REPO/peekaboot-petclinic/pom.xml"
echo base > "$REPO/peekaboot-testing-app/pom.xml"
git -C "$REPO" add .
git -C "$REPO" commit -q -m base
BASE="$(git -C "$REPO" rev-parse HEAD)"
readonly BASE

mkdir "$WORK/gh"
export FAKE_GH="$WORK/gh" GH_LOG GITHUB_OUTPUT="$OUTPUT" GITHUB_REPOSITORY="$REPOSITORY"

# A case: its name, the file it changes on top of the base, then expected stdout and output.
start_case() {
    echo "checking $1"
    git -C "$REPO" checkout -q --detach "$BASE"
    : > "$GH_LOG"
    : > "$OUTPUT"
    rm -f "$FAKE_GH"/*.json
}

change() {
    echo changed > "$REPO/$1"
    git -C "$REPO" add "$1"
    git -C "$REPO" commit -q -m "change $1"
}

# The job names are the real ones. Each gate job succeeds even on a night it skips the tests, so
# it must never count. The last argument defaults to the walk's conclusion.
serve_run() {
    local id="$1" sha="$2" walk_conclusion="$3" cross_browser_conclusion="${4:-$3}"
    jq -n --arg id "$id" --arg sha "$sha" '{id: ($id | tonumber), head_sha: $sha}' >> "$FAKE_GH/runs.ndjson"
    jq -n --arg w "$walk_conclusion" --arg c "$cross_browser_conclusion" '{jobs: [{name: "changes", conclusion: "success"}, {name: "nightly-changes", conclusion: "success"}, {name: "nightly / walk-chromium", conclusion: $w}, {name: "chromium", conclusion: $c}]}' > "$FAKE_GH/jobs-$id.json"
}

publish_runs() {
    jq -s '{workflow_runs: .}' "$FAKE_GH/runs.ndjson" > "$FAKE_GH/runs.json"
    rm "$FAKE_GH/runs.ndjson"
}

serve_one_green_run_on_base() {
    serve_run 1 "$BASE" success
    publish_runs
}

serve_no_runs() {
    echo '{"workflow_runs": []}' > "$FAKE_GH/runs.json"
}

# The gate runs from the checkout under test, as it does in a workflow.
gate() {
    local event="$1"
    shift
    (cd "$REPO" && GITHUB_EVENT_NAME="$event" PATH="$WORK/bin:$PATH" "$GATE" "$@")
}

expect() {
    local stdout="$1" output="$2"
    diff -u <(printf '%s\n' "$stdout") "$WORK/stdout"
    diff -u <(printf '%s\n' "$output") "$OUTPUT"
}

run_gate() {
    gate "$@" > "$WORK/stdout"
}

start_case "a dispatch always runs"
run_gate workflow_dispatch petclinic.yml "$PETCLINIC_JOBS" "${PETCLINIC[@]}"
expect "workflow_dispatch run: the tests always run" "run=true"
[ ! -s "$GH_LOG" ] || { echo "a dispatch called gh:" >&2; cat "$GH_LOG" >&2; exit 1; }

start_case "a night without a successful scheduled run runs"
serve_no_runs
run_gate schedule petclinic.yml "$PETCLINIC_JOBS" "${PETCLINIC[@]}"
expect "no successful scheduled run of petclinic.yml on dev ran its tests: the tests run" "run=true"

start_case "a change under docs skips the testing app"
serve_one_green_run_on_base
change docs/a.md
run_gate schedule cross-browser.yml "$TESTING_APP_JOBS" "${TESTING_APP[@]}"
expect "nothing watched changed since $BASE: the tests are skipped" "run=false"

start_case "changes in the PetClinic pom and a module run PetClinic"
serve_one_green_run_on_base
change peekaboot-petclinic/pom.xml
change peekaboot-backend/README.md
run_gate schedule petclinic.yml "$PETCLINIC_JOBS" "${PETCLINIC[@]}"
expect "changed since $BASE:
  peekaboot-backend/README.md
  peekaboot-petclinic/pom.xml
the tests run" "run=true"

start_case "a top-level README skips the testing app"
serve_one_green_run_on_base
change README.md
run_gate schedule cross-browser.yml "$TESTING_APP_JOBS" "${TESTING_APP[@]}"
expect "nothing watched changed since $BASE: the tests are skipped" "run=false"

start_case "a module README runs the testing app"
serve_one_green_run_on_base
change peekaboot-backend/README.md
run_gate schedule cross-browser.yml "$TESTING_APP_JOBS" "${TESTING_APP[@]}"
expect "changed since $BASE:
  peekaboot-backend/README.md
the tests run" "run=true"

start_case "a change under the testing app skips PetClinic"
serve_one_green_run_on_base
change peekaboot-testing-app/pom.xml
run_gate schedule petclinic.yml "$PETCLINIC_JOBS" "${PETCLINIC[@]}"
expect "nothing watched changed since $BASE: the tests are skipped" "run=false"

start_case "a change under docs skips PetClinic"
serve_one_green_run_on_base
change docs/a.md
run_gate schedule petclinic.yml "$PETCLINIC_JOBS" "${PETCLINIC[@]}"
expect "nothing watched changed since $BASE: the tests are skipped" "run=false"

start_case "a change to the root pom runs PetClinic"
serve_one_green_run_on_base
change pom.xml
run_gate schedule petclinic.yml "$PETCLINIC_JOBS" "${PETCLINIC[@]}"
expect "changed since $BASE:
  pom.xml
the tests run" "run=true"

start_case "a change under .mvn runs PetClinic"
serve_one_green_run_on_base
change .mvn/wrapper/maven-wrapper.properties
run_gate schedule petclinic.yml "$PETCLINIC_JOBS" "${PETCLINIC[@]}"
expect "changed since $BASE:
  .mvn/wrapper/maven-wrapper.properties
the tests run" "run=true"

start_case "only the cross-browser jobs ran, so the walk has no base"
serve_run 1 "$BASE" skipped success
publish_runs
run_gate schedule petclinic.yml "$PETCLINIC_JOBS" "${PETCLINIC[@]}"
expect "no successful scheduled run of petclinic.yml on dev ran its tests: the tests run" "run=true"

start_case "only the walk jobs ran, so the testing app has no base"
serve_run 1 "$BASE" success skipped
publish_runs
run_gate schedule cross-browser.yml "$TESTING_APP_JOBS" "${TESTING_APP[@]}"
expect "no successful scheduled run of cross-browser.yml on dev ran its tests: the tests run" "run=true"

start_case "a run that skipped its tests is passed over"
change peekaboot-petclinic/pom.xml
HEAD_SHA="$(git -C "$REPO" rev-parse HEAD)"
serve_run 2 "$HEAD_SHA" skipped
serve_run 1 "$BASE" success
publish_runs
run_gate schedule petclinic.yml "$PETCLINIC_JOBS" "${PETCLINIC[@]}"
expect "changed since $BASE:
  peekaboot-petclinic/pom.xml
the tests run" "run=true"

start_case "the newest run that ran its tests is the base"
change peekaboot-backend/README.md
NEWER="$(git -C "$REPO" rev-parse HEAD)"
change peekaboot-petclinic/pom.xml
serve_run 2 "$NEWER" success
serve_run 1 "$BASE" success
publish_runs
run_gate schedule petclinic.yml "$PETCLINIC_JOBS" "${PETCLINIC[@]}"
expect "changed since $NEWER:
  peekaboot-petclinic/pom.xml
the tests run" "run=true"

start_case "a base outside the checkout runs"
MISSING="$(printf '2%.0s' {1..40})"
serve_run 1 "$MISSING" success
publish_runs
run_gate schedule petclinic.yml "$PETCLINIC_JOBS" "${PETCLINIC[@]}"
expect "$MISSING is not in this checkout: the tests run" "run=true"

start_case "the runs query names the workflow, branch, event and status"
serve_no_runs
run_gate schedule petclinic.yml "$PETCLINIC_JOBS" "${PETCLINIC[@]}"
diff -u <(echo "api repos/$REPOSITORY/actions/workflows/petclinic.yml/runs?branch=dev&event=schedule&status=success&per_page=30") "$GH_LOG"

start_case "a call without a pathspec prints the usage"
if gate schedule petclinic.yml "$PETCLINIC_JOBS" > "$WORK/stdout" 2> "$WORK/stderr"; then
    echo "run-if-changed.sh passed without a pathspec" >&2
    exit 1
fi
# bash prefixes the message with the script and line number, which this test does not pin.
diff -u <(echo "3: $USAGE") <(sed -E 's/^[^:]*: line [0-9]+: //' "$WORK/stderr")

start_case "a job regex that does not compile is refused"
if gate schedule petclinic.yml '(' "${PETCLINIC[@]}" > "$WORK/stdout" 2> "$WORK/stderr"; then
    echo "run-if-changed.sh passed with a broken job regex" >&2
    exit 1
fi
diff -u <(echo "::error::the job regex ( does not compile") "$WORK/stderr"
[ ! -s "$GH_LOG" ] || { echo "a broken regex called gh:" >&2; cat "$GH_LOG" >&2; exit 1; }

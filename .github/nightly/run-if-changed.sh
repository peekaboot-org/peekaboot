#!/usr/bin/env bash
#
# Decides whether a nightly has anything new to test, and writes run=true or run=false to
# GITHUB_OUTPUT.
#
# The base is the commit of the newest scheduled run of the workflow on dev that ran its tests,
# that is, one with a job matching the regex that concluded success. A run the gate skipped has
# those jobs skipped, so it is passed over: otherwise one skipped night would vouch for
# everything before it. The tests run when there is no such run, when its commit is missing
# from the checkout (history was rewritten), or when a watched path changed since it. Anything
# but a scheduled run always runs the tests.
#
# Needs `gh` and `jq`, GH_TOKEN with `actions: read`, and a checkout of the commit under test
# with full history.
#
# Usage: run-if-changed.sh <workflow-file> <job-regex> <pathspec>...
set -euo pipefail

readonly USAGE="usage: run-if-changed.sh <workflow-file> <job-regex> <pathspec>..."
readonly WORKFLOW="${1:?$USAGE}"
readonly JOB_REGEX="${2:?$USAGE}"
: "${3:?$USAGE}"
shift 2

# A typo would otherwise fail every match and the gate would never skip.
if ! jq -n --arg re "$JOB_REGEX" '"" | test($re)' > /dev/null 2>&1; then
    echo "::error::the job regex $JOB_REGEX does not compile" >&2
    exit 1
fi

run_tests() {
    echo "$1"
    echo "run=true" >> "$GITHUB_OUTPUT"
    exit 0
}

if [ "$GITHUB_EVENT_NAME" != "schedule" ]; then
    run_tests "$GITHUB_EVENT_NAME run: the tests always run"
fi

base=""
runs="$(gh api "repos/$GITHUB_REPOSITORY/actions/workflows/$WORKFLOW/runs?branch=dev&event=schedule&status=success&per_page=30")"
while read -r id sha; do
    jobs="$(gh api "repos/$GITHUB_REPOSITORY/actions/runs/$id/jobs?per_page=100")"
    if jq -e --arg re "$JOB_REGEX" 'any(.jobs[]; .conclusion == "success" and (.name | test($re)))' <<< "$jobs" > /dev/null; then
        base="$sha"
        break
    fi
done < <(jq -r '.workflow_runs[] | "\(.id) \(.head_sha)"' <<< "$runs")

if [ -z "$base" ]; then
    run_tests "no successful scheduled run of $WORKFLOW on dev ran its tests: the tests run"
fi
if ! git cat-file -e "${base}^{commit}" 2> /dev/null; then
    run_tests "$base is not in this checkout: the tests run"
fi

changed="$(git diff --name-only "$base" HEAD -- "$@")"
if [ -z "$changed" ]; then
    echo "nothing watched changed since $base: the tests are skipped"
    echo "run=false" >> "$GITHUB_OUTPUT"
else
    echo "changed since $base:"
    echo "  ${changed//$'\n'/$'\n'  }"
    run_tests "the tests run"
fi

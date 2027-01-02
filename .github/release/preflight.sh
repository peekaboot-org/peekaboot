#!/usr/bin/env bash
#
# Fails unless the checked-out commit can be released: it is still dev's head on origin, no
# earlier release is unfinished, there is something to release, and main can fast-forward to it.
#
# The tag is public before the upload and stays public when a later step fails, so each check
# stops a doomed run before that. The release workflow runs it twice, because dev can move
# while the browser runs are going.
#
# Needs a checkout with full history and its tags.
#
# Usage: preflight.sh
set -euo pipefail

# A second dispatch queued behind this one by the concurrency group checks out the
# SHA dev was at when it was dispatched, so it cannot see the release that just ran.
remote_dev="$(git ls-remote origin refs/heads/dev | cut -f1)"
if [ "$remote_dev" != "$(git rev-parse HEAD)" ]; then
  echo "::error::dev moved since this run was dispatched; dispatch again" >&2
  exit 1
fi

# The tag of a failed upload stays public until a person deletes it, and git-cliff
# must not resolve a version beside it.
unfinished="$(git tag --no-merged HEAD --list '[0-9]*.[0-9]*.[0-9]*')"
if [ -n "$unfinished" ]; then
  for tag in $unfinished; do
    echo "::error::tag ${tag} is not on dev: a release did not finish. See BUILD.md, Recovering a release" >&2
  done
  exit 1
fi

# A release leaves exactly one commit after its tag, the next development version.
last_tag="$(git describe --tags --abbrev=0 --match '[0-9]*.[0-9]*.[0-9]*' 2> /dev/null || true)"
if [ -n "$last_tag" ] && [ "$(git rev-list --no-merges --count "${last_tag}..HEAD")" -le 1 ]; then
  echo "::error::nothing to release: no commit since ${last_tag} but the next development version" >&2
  exit 1
fi

# publish-release-branches pushes main without --force, so a main that is not
# behind dev would reject it after the publish.
if ! git merge-base --is-ancestor refs/remotes/origin/main HEAD; then
  echo "::error::main is not an ancestor of dev, so it cannot fast-forward to the release" >&2
  exit 1
fi

echo "dev can be released from $(git rev-parse HEAD)"

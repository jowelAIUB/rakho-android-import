#!/usr/bin/env bash
# Protects the main branch: every CI and CodeQL job must pass on an up-to-date branch,
# history stays linear, and nobody (admins included) can force-push, delete or merge red.
#
# The required checks are read from the newest green CI and CodeQL runs on main, so after
# a matrix change (for example a new emulator API level) run this again to keep them in sync.
#
# Usage: tools/ci/protect_main.sh [--repo owner/name] [--with-dependency-review] [--dry-run]
#   --with-dependency-review  also require "Dependency review" (needs Settings > Advanced
#                             Security > Dependency graph turned on, or it fails with Forbidden)
#   --dry-run                 print the checks that would be required and change nothing
# Needs the GitHub CLI signed in as a repository admin.
set -euo pipefail

repo="" dependency_review=false dry_run=false
while [ $# -gt 0 ]; do
  case "$1" in
    --repo) repo="$2"; shift 2 ;;
    --with-dependency-review) dependency_review=true; shift ;;
    --dry-run) dry_run=true; shift ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
done
[ -n "$repo" ] || repo=$(gh repo view --json nameWithOwner --jq .nameWithOwner)

sha=$(gh api "repos/$repo/commits/main" --jq .sha)
checks=()
for run in $(gh api "repos/$repo/actions/runs?head_sha=$sha&per_page=50" \
  --jq '.workflow_runs[] | select((.name == "CI" or .name == "CodeQL") and .conclusion == "success") | .id'); do
  while IFS= read -r name; do
    [ -n "$name" ] && checks+=("$name")
  done < <(gh api "repos/$repo/actions/runs/$run/jobs?per_page=100" --jq '.jobs[] | select(.conclusion == "success") | .name')
done
if [ "$dependency_review" = true ]; then
  # With the graph off, CI skips the review with a warning; requiring it then would be a
  # check that always passes.
  if ! gh api "repos/$repo/dependency-graph/sbom" --jq .sbom.spdxVersion > /dev/null 2>&1; then
    echo "The dependency graph is off for $repo: turn it on under Settings > Advanced Security > Dependency graph first." >&2
    exit 1
  fi
  checks+=("Dependency review")
fi
if [ ${#checks[@]} -eq 0 ]; then
  echo "main ($sha) has no green CI or CodeQL run yet; wait for one and run this again." >&2
  exit 1
fi
mapfile -t checks < <(printf '%s\n' "${checks[@]}" | sort -u)

echo "Required checks for $repo main (from ${sha:0:7}):"
printf '  - %s\n' "${checks[@]}"
if [ "$dry_run" = true ]; then exit 0; fi

args=(
  -X PUT "repos/$repo/branches/main/protection"
  -F "required_status_checks[strict]=true"
  -F "enforce_admins=true"
  -F "required_pull_request_reviews=null"
  -F "restrictions=null"
  -F "required_linear_history=true"
  -F "allow_force_pushes=false"
  -F "allow_deletions=false"
  -F "required_conversation_resolution=true"
)
for c in "${checks[@]}"; do args+=(-f "required_status_checks[contexts][]=$c"); done
gh api "${args[@]}" --jq '"Protected: \(.required_status_checks.contexts | length) required checks, linear history \(.required_linear_history.enabled), admins included \(.enforce_admins.enabled)"'

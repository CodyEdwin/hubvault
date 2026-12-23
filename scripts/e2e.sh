#!/usr/bin/env bash
# Real-GitHub end-to-end verification for HubVault (:core JUnit harness).
#
# Creates the private repository CodyEdwin/hubvault-e2e if it does not exist,
# obtains a token only via `gh auth token` into an environment variable (never
# echoed, logged or written to the repository), and runs the env-gated E2E
# test with `--rerun-tasks`.
#
# Usage: scripts/e2e.sh
# Optional overrides: HUBVAULT_E2E_REPO (owner/repo), HUBVAULT_E2E_BRANCH
# (default main), HUBVAULT_E2E_TOKEN (taken from `gh auth token` if unset).
set -eu

ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"

REPO="${HUBVAULT_E2E_REPO:-CodyEdwin/hubvault-e2e}"
BRANCH="${HUBVAULT_E2E_BRANCH:-main}"

if ! command -v gh >/dev/null 2>&1; then
    echo "error: gh CLI is required to create the private E2E repository and read a token." >&2
    exit 1
fi

if [ -z "${HUBVAULT_E2E_TOKEN:-}" ]; then
    if ! HUBVAULT_E2E_TOKEN=$(gh auth token 2>/dev/null) || [ -z "$HUBVAULT_E2E_TOKEN" ]; then
        echo "error: gh is not authenticated; run 'gh auth login' or export HUBVAULT_E2E_TOKEN." >&2
        exit 1
    fi
fi
export HUBVAULT_E2E_TOKEN

case "$REPO" in
    */*) ;;
    *) echo "error: HUBVAULT_E2E_REPO must be owner/repo (got '$REPO')." >&2; exit 1 ;;
esac

# Refuse to run the destructive E2E test against the app repository itself.
case "$REPO" in
    */hubvault|*/hubvault.git)
        echo "error: refusing to use the application repository '$REPO' for E2E; use a private test repo." >&2
        exit 1 ;;
esac

if ! gh repo view "$REPO" >/dev/null 2>&1; then
    echo "Creating private repository $REPO ..."
    gh repo create "$REPO" --private --description "HubVault real-GitHub E2E (private)"
fi

visibility=$(gh repo view "$REPO" --json isPrivate -q '.isPrivate' 2>/dev/null || true)
if [ "$visibility" != "true" ]; then
    echo "error: $REPO must be a private repository (isPrivate=$visibility)." >&2
    exit 1
fi

echo "Running HubVault real-GitHub E2E against $REPO (branch $BRANCH)"
export HUBVAULT_E2E_REPO="$REPO"
export HUBVAULT_E2E_BRANCH="$BRANCH"

# Gradle runs sequentially on this host; env vars are forwarded to tests by
# root build.gradle's Test configuration.
scripts/build.sh :core:test \
    --tests com.codyedwin.hubvault.core.e2e.RealGitHubE2ETest \
    --rerun-tasks

echo "E2E run finished for $REPO (private=$visibility)."

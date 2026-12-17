#!/bin/sh
# Optional pre-commit hook (MB-14d): scans the staged changes with gitleaks and the repository's .gitleaks.toml.
# It is NOT installed automatically. To use it:
#   1. install gitleaks 8.19 or newer (https://github.com/gitleaks/gitleaks/releases, or `brew install gitleaks`,
#      `winget install gitleaks.gitleaks`);
#   2. from the repository root: cp scripts/pre-commit-secret-scan.sh "$(git rev-parse --git-path hooks)/pre-commit"
#      and, on macOS or Linux, chmod +x on the copy.
# `git commit --no-verify` skips it; CI (.github/workflows/secret-scan.yml) scans every push and pull request anyway.
# Details: docs/deployment/OPERATIONS.md, "Supply-chain security".
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

if ! command -v gitleaks >/dev/null 2>&1; then
  echo "pre-commit: gitleaks is not installed, so the staged changes were NOT scanned (CI still scans the push)." >&2
  echo "pre-commit: see scripts/pre-commit-secret-scan.sh for how to install it." >&2
  exit 0
fi

if ! gitleaks git --pre-commit --staged --redact --no-banner --verbose --config "$root/.gitleaks.toml"; then
  echo "pre-commit: gitleaks found a possible secret in the staged changes. Remove it and rotate it if it was real." >&2
  echo "pre-commit: for a known fixture add an allow-list entry with a comment to .gitleaks.toml in the same commit." >&2
  exit 1
fi

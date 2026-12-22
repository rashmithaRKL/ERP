#!/bin/sh
# V114 (MB-0i): break-glass recovery of DexLanka's one platform operator, on the server only.
# Resets the operator's password and two-step sign-in, ends every operator session and prints ONE activation link
# (30 minutes, single use) on this terminal. Recorded in the platform audit as OPERATOR_RECOVERED.
# See docs/deployment/OPERATIONS.md, "Platform operator break-glass recovery".
#
#   scripts/operator-recovery.sh                                   same operator, same e-mail address
#   scripts/operator-recovery.sh --email new@dexlanka.com --name "New Person"   hand the account to someone else
set -eu
DEX_EMAIL=""
DEX_NAME=""
while [ $# -gt 0 ]; do
  case "$1" in
    --email) DEX_EMAIL=${2:?--email needs an address}; shift 2 ;;
    --name) DEX_NAME=${2:?--name needs a name}; shift 2 ;;
    *) echo "Unknown option: $1 (use --email and --name)" >&2; exit 2 ;;
  esac
done
DEX_ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$DEX_ROOT"
printf 'This resets the DexLanka platform operator and signs it out everywhere. Type RECOVER to continue: '
read -r DEX_CONFIRM
[ "$DEX_CONFIRM" = "RECOVER" ] || { echo 'Cancelled.' >&2; exit 1; }
# A one-off API container: loopback only, a random port, no published port, no other service started. The recovery
# settings exist only on this command line, never in the running API's environment.
set -- --server.address=127.0.0.1 --server.port=0 --app.operator.recovery.enabled=true
[ -n "$DEX_EMAIL" ] && set -- "$@" "--app.operator.recovery.email=$DEX_EMAIL"
[ -n "$DEX_NAME" ] && set -- "$@" "--app.operator.recovery.name=$DEX_NAME"
# Security review 22 December 2026 (M2): the link is printed on this terminal only. The deployment's compose files (the
# shell's COMPOSE_FILE, else .env's, else compose.yaml) plus compose.recovery.yaml, which gives this one-off container
# the `none` log driver, so Docker keeps no copy of its output in its json-file logs.
DEX_FILES=${COMPOSE_FILE:-$(sed -n 's/^COMPOSE_FILE=//p' .env 2>/dev/null | tail -n 1)}
DEX_FILES=${DEX_FILES:-compose.yaml}
COMPOSE_FILE="$DEX_FILES${COMPOSE_PATH_SEPARATOR:-:}infrastructure/docker/compose.recovery.yaml" \
  docker compose run --rm --no-deps -e APP_LOG_FORMAT=text api "$@"

#!/bin/sh
# MB-14a: creates the Docker secret files of compose.yaml (and of compose.hosted.yaml with --hosted) with strong random
# values, without printing them. Idempotent: a file that exists is never changed, so it is safe to run again after an
# upgrade adds a secret. See docs/deployment/OPERATIONS.md, "Secrets outside the repository".
#
#   scripts/init-secrets.sh                        # ./secrets (or DATABASE_SECRETS_DIR): the private service
#   scripts/init-secrets.sh --hosted               # also the platform operator and the public demo's secrets
#   scripts/init-secrets.sh --dir ./secrets/staging --hosted   # staging's own folder (compose.staging.yaml)
#   scripts/init-secrets.sh --adopt-env-file .env  # an existing deployment: take its current values from .env
#   scripts/init-secrets.sh --check [--hosted]     # report missing, empty or writable files; change nothing
#   --env-file FILE   the env file checked for an MFA key still in use (default: .env in the repository root)
#   --new-mfa-key     generate a new MFA key even though that env file still has one (enrolled authenticators break)
#
# Adopting matters: a new MFA key makes every enrolled authenticator unreadable, and a new superuser password does not
# match a database volume that already exists. Without --adopt-env-file a missing file gets a new random value, except
# an MFA key while the env file still sets MFA_ENCRYPTION_KEY (or DEMO_MFA_ENCRYPTION_KEY): then nothing is created.
#
# File mode: the folder is 0700 (only the operator opens it) and each file 0444 by default, because Docker Compose
# bind-mounts a file secret with its host owner and mode, and the containers read it as their own non-root users
# (postgres, erp). 0600 works only where those users own the files (SECRETS_FILE_MODE=0600 or --mode 0600, after a
# chown to the container's uid). Values are handled by the shell's built-in printf, never put on a command line.
set -eu

DEX_ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
dex_cwd=$PWD

# The default folder (and DATABASE_SECRETS_DIR) is relative to the repository root, as in compose.yaml; --dir and
# --adopt-env-file are relative to the current directory.
dex_dir=${DATABASE_SECRETS_DIR:-./secrets}
[ -n "$dex_dir" ] || dex_dir=./secrets
dex_hosted=0
dex_check=0
dex_adopt=
dex_env_file=
dex_new_key=0
dex_mode=${SECRETS_FILE_MODE:-0444}
dex_tmp=

# A temporary file left by an interrupted run never stays behind in the secrets folder.
dex_cleanup() {
	if [ -n "$dex_tmp" ]; then
		rm -f -- "$dex_tmp"
		dex_tmp=
	fi
}
trap 'dex_cleanup' EXIT
trap 'dex_cleanup; exit 130' INT
trap 'dex_cleanup; exit 143' TERM
trap 'dex_cleanup; exit 129' HUP

dex_usage() {
	sed -n '2,17p' "$DEX_ROOT/scripts/init-secrets.sh" | sed 's/^# \{0,1\}//'
	exit 2
}

while [ $# -gt 0 ]; do
	case "$1" in
	--dir) [ $# -ge 2 ] || dex_usage; case "$2" in /*) dex_dir=$2 ;; *) dex_dir="$dex_cwd/$2" ;; esac; shift 2 ;;
	--hosted) dex_hosted=1; shift ;;
	--check) dex_check=1; shift ;;
	--adopt-env-file)
		[ $# -ge 2 ] || dex_usage
		case "$2" in /*) dex_adopt=$2 ;; *) dex_adopt="$dex_cwd/$2" ;; esac
		shift 2
		;;
	--env-file)
		[ $# -ge 2 ] || dex_usage
		case "$2" in /*) dex_env_file=$2 ;; *) dex_env_file="$dex_cwd/$2" ;; esac
		shift 2
		;;
	--new-mfa-key) dex_new_key=1; shift ;;
	--mode) [ $# -ge 2 ] || dex_usage; dex_mode=$2; shift 2 ;;
	-h | --help) dex_usage ;;
	*) echo "init-secrets: unknown option $1" >&2; dex_usage ;;
	esac
done

case "$dex_mode" in
0400 | 0440 | 0444 | 0600 | 0640 | 0644) ;;
*) echo "init-secrets: --mode must be one of 0400 0440 0444 0600 0640 0644 (never writable by others)" >&2; exit 2 ;;
esac
if [ -n "$dex_adopt" ] && [ ! -r "$dex_adopt" ]; then
	echo "init-secrets: cannot read $dex_adopt" >&2
	exit 2
fi
if [ -n "$dex_env_file" ] && [ ! -r "$dex_env_file" ]; then
	echo "init-secrets: cannot read $dex_env_file" >&2
	exit 2
fi
[ -n "$dex_env_file" ] || dex_env_file="$DEX_ROOT/.env"
cd "$DEX_ROOT"

# name:kind:legacy .env variable. kind: password (32 random bytes, base64), key (the same, which is exactly the MFA
# key format), optional (created empty; the operator pastes a provider key into it).
dex_specs="database_superuser_password:password:DATABASE_PASSWORD
database_migration_password:password:
database_runtime_password:password:
bootstrap_password:password:BOOTSTRAP_PASSWORD
mfa_encryption_key:key:MFA_ENCRYPTION_KEY
openrouter_api_key:optional:OPENROUTER_API_KEY"
if [ "$dex_hosted" = 1 ]; then
	dex_specs="$dex_specs
platform_operator_password:password:PLATFORM_OPERATOR_PASSWORD
demo_database_superuser_password:password:DEMO_DATABASE_PASSWORD
demo_database_migration_password:password:
demo_database_runtime_password:password:
demo_mfa_encryption_key:key:DEMO_MFA_ENCRYPTION_KEY"
fi

dex_random() { # 32 random bytes as one line of base64 (44 characters)
	if command -v openssl >/dev/null 2>&1; then
		openssl rand -base64 32 | tr -d '\r\n'
	else
		dd if=/dev/urandom bs=32 count=1 2>/dev/null | base64 | tr -d '\r\n'
	fi
}

dex_env_value() { # VAR FILE: the value of the last VAR=... line in FILE, read like Docker Compose reads .env
	# Unquoted: up to an inline " #" comment, trimmed. "Double quoted": \" and \\ unescaped, anything after the closing
	# quote (a comment) ignored. 'Single quoted': literal. An optional `export ` prefix and CR line ends are allowed.
	awk -v name="$1" '
	{
		sub(/\r$/, "")
		line = $0
		sub(/^[ \t]+/, "", line)
		if (line ~ /^export[ \t]+/) sub(/^export[ \t]+/, "", line)
		n = length(name)
		if (substr(line, 1, n) != name) next
		rest = substr(line, n + 1)
		if (rest !~ /^[ \t]*=/) next
		sub(/^[ \t]*=[ \t]*/, "", rest)
		first = substr(rest, 1, 1)
		value = ""
		if (first == "\"") {
			i = 2
			while (i <= length(rest)) {
				c = substr(rest, i, 1)
				if (c == "\\" && i < length(rest)) {
					d = substr(rest, i + 1, 1)
					if (d == "\"" || d == "\\") { value = value d; i += 2; continue }
				}
				if (c == "\"") break
				value = value c
				i++
			}
		} else if (first == "\047") {
			rest = substr(rest, 2)
			stop = index(rest, "\047")
			value = stop > 0 ? substr(rest, 1, stop - 1) : rest
		} else {
			if (match(rest, /[ \t]#/)) rest = substr(rest, 1, RSTART - 1)
			sub(/[ \t]+$/, "", rest)
			value = rest
		}
		found = 1
		last = value
	}
	END { if (found) printf "%s", last }
	' "$2"
}

dex_adopted_value() { # VAR: its value in the adopt file
	dex_env_value "$1" "$dex_adopt"
}

dex_world_writable() { # FILE: true when group or others may write it
	dex_perm=$(ls -ld "$1" | cut -c1-10)
	case "$dex_perm" in ?????w???? | ????????w?) return 0 ;; *) return 1 ;; esac
}

dex_problems=0
dex_created_key=0
dex_created_super=0

# An MFA key still set in the env file means this deployment already encrypts two-step secrets with it: a new random
# key would lock every enrolled user out. Checked before anything is created.
if [ "$dex_check" = 0 ] && [ -z "$dex_adopt" ] && [ "$dex_new_key" = 0 ] && [ -r "$dex_env_file" ]; then
	dex_old_ifs=$IFS
	IFS='
'
	for dex_spec in $dex_specs; do
		IFS=$dex_old_ifs
		dex_name=${dex_spec%%:*}
		dex_rest=${dex_spec#*:}
		dex_kind=${dex_rest%%:*}
		dex_legacy=${dex_rest#*:}
		[ "$dex_kind" = key ] && [ -n "$dex_legacy" ] && [ ! -e "$dex_dir/$dex_name" ] || continue
		if [ -n "$(dex_env_value "$dex_legacy" "$dex_env_file")" ]; then
			echo "init-secrets: $dex_env_file still sets $dex_legacy, so a new $dex_name would make every enrolled" \
				"authenticator unreadable. Run with --adopt-env-file $dex_env_file to keep that key, or --new-mfa-key to" \
				"replace it on purpose. Nothing was created." >&2
			exit 2
		fi
	done
	IFS=$dex_old_ifs
fi

if [ "$dex_check" = 1 ]; then
	if [ ! -d "$dex_dir" ]; then
		echo "missing  $dex_dir (run scripts/init-secrets.sh)"
		exit 1
	fi
	dex_dperm=$(ls -ld "$dex_dir" | cut -c1-10)
	case "$dex_dperm" in d???------) ;; *) echo "warning  $dex_dir is $dex_dperm, expected drwx------"; dex_problems=1 ;; esac
else
	umask 077
	mkdir -p "$dex_dir"
	chmod 700 "$dex_dir"
fi

dex_old_ifs=$IFS
IFS='
'
for dex_spec in $dex_specs; do
	IFS=$dex_old_ifs
	dex_name=${dex_spec%%:*}
	dex_rest=${dex_spec#*:}
	dex_kind=${dex_rest%%:*}
	dex_legacy=${dex_rest#*:}
	dex_file="$dex_dir/$dex_name"

	if [ -e "$dex_file" ]; then
		if [ ! -s "$dex_file" ] && [ "$dex_kind" != optional ]; then
			echo "EMPTY    $dex_name: write a value into it or delete it and run again"
			dex_problems=1
		elif dex_world_writable "$dex_file"; then
			echo "warning  $dex_name is writable by group or others: chmod $dex_mode $dex_file"
			dex_problems=1
		else
			echo "kept     $dex_name"
		fi
		continue
	fi
	if [ "$dex_check" = 1 ]; then
		echo "missing  $dex_name"
		dex_problems=1
		continue
	fi

	dex_value=
	dex_how=
	if [ -n "$dex_adopt" ] && [ -n "$dex_legacy" ]; then
		dex_value=$(dex_adopted_value "$dex_legacy")
		[ -z "$dex_value" ] || dex_how="adopted from $dex_legacy in $dex_adopt"
	fi
	if [ -z "$dex_value" ]; then
		case "$dex_kind" in
		optional) dex_how="empty (paste the provider key into it if one is used)" ;;
		*)
			dex_value=$(dex_random)
			[ -n "$dex_value" ] || { echo "init-secrets: no random source (openssl or /dev/urandom)" >&2; exit 1; }
			dex_how="new random value"
			[ "$dex_kind" != key ] || dex_created_key=1
			case "$dex_name" in *superuser_password) dex_created_super=1 ;; esac
			;;
		esac
	fi

	dex_tmp=$(mktemp "$dex_dir/.$dex_name.XXXXXX")
	printf '%s' "$dex_value" > "$dex_tmp"
	chmod "$dex_mode" "$dex_tmp"
	mv "$dex_tmp" "$dex_file"
	dex_tmp=
	dex_value=
	echo "created  $dex_name: $dex_how"
done
IFS=$dex_old_ifs

if [ "$dex_check" = 0 ]; then
	if [ "$dex_created_key" = 1 ] && [ -z "$dex_adopt" ]; then
		echo "note     a new MFA encryption key was generated. If this deployment already ran with MFA_ENCRYPTION_KEY" \
			"(or DEMO_MFA_ENCRYPTION_KEY) in another env file, delete the new file and run again with" \
			"--adopt-env-file <that file>."
	fi
	if [ "$dex_created_super" = 1 ] && [ -z "$dex_adopt" ]; then
		echo "note     a new superuser password only takes effect on a new database volume (MB-1b adoption runbook" \
			"in OPERATIONS.md for an existing one)."
	fi
	if [ -n "$dex_adopt" ]; then
		echo "note     remove the adopted values from $dex_adopt: compose no longer passes them to any container."
	fi
	echo "note     keep a copy of mfa_encryption_key with the backup keys; the database backup does not contain it."
fi
exit "$dex_problems"

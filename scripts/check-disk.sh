#!/bin/sh
# MB-14a: disk space check for a scheduler or monitoring agent (docs/deployment/OPERATIONS.md, "Disk"). One line per
# file system; exit 0 when all are fine, 1 at the warning level, 2 at the critical level or when a path is missing.
# Checks space and, where `df -Pi` reports it (Linux), inodes.
#
#   scripts/check-disk.sh                                   # / and Docker's data root, if present
#   scripts/check-disk.sh --warn 80 --crit 90 / /var/lib/docker /srv/backups
set -eu

dex_warn=80
dex_crit=90
dex_paths=

dex_usage() {
	sed -n '2,7p' "$0" | sed 's/^# \{0,1\}//'
	exit 3
}

while [ $# -gt 0 ]; do
	case "$1" in
	--warn) [ $# -ge 2 ] || dex_usage; dex_warn=$2; shift 2 ;;
	--crit) [ $# -ge 2 ] || dex_usage; dex_crit=$2; shift 2 ;;
	-h | --help) dex_usage ;;
	-*) echo "check-disk: unknown option $1" >&2; dex_usage ;;
	*) dex_paths="$dex_paths
$1"; shift ;;
	esac
done
case "$dex_warn$dex_crit" in *[!0-9]*) echo "check-disk: --warn and --crit are whole percentages" >&2; exit 3 ;; esac
if [ -z "$dex_paths" ]; then
	dex_paths=/
	[ ! -d /var/lib/docker ] || dex_paths="$dex_paths
/var/lib/docker"
fi

dex_status=0
dex_raise() { [ "$1" -le "$dex_status" ] || dex_status=$1; }

dex_level() { # LABEL PERCENT WHAT
	if [ "$2" -ge "$dex_crit" ]; then
		echo "CRITICAL $1: $3 $2% used (critical at $dex_crit%)"
		dex_raise 2
	elif [ "$2" -ge "$dex_warn" ]; then
		echo "WARNING  $1: $3 $2% used (warning at $dex_warn%)"
		dex_raise 1
	else
		echo "OK       $1: $3 $2% used"
	fi
}

dex_old_ifs=$IFS
IFS='
'
for dex_path in $dex_paths; do
	IFS=$dex_old_ifs
	[ -n "$dex_path" ] || continue
	if [ ! -e "$dex_path" ]; then
		echo "CRITICAL $dex_path: does not exist"
		dex_raise 2
		continue
	fi
	# POSIX df -P: one line per file system, the fifth field is the capacity (e.g. 42%), the sixth the mount point.
	dex_line=$(df -P "$dex_path" | tail -n 1)
	dex_pct=$(printf '%s\n' "$dex_line" | awk '{ sub(/%/, "", $5); print $5 }')
	dex_mount=$(printf '%s\n' "$dex_line" | awk '{ print $6 }')
	case "$dex_pct" in '' | *[!0-9]*) echo "CRITICAL $dex_path: df gave no usage figure"; dex_raise 2; continue ;; esac
	dex_level "$dex_path ($dex_mount)" "$dex_pct" "space"
	# GNU df -Pi reports IUse% in the fifth field; BSD df has no such column there, so the check is skipped.
	dex_ipct=$(df -Pi "$dex_path" 2>/dev/null \
		| awk 'NR == 1 { gnu = ($5 == "IUse%") } NR > 1 && gnu { sub(/%/, "", $5); last = $5 } END { print last }') \
		|| dex_ipct=
	case "$dex_ipct" in '' | *[!0-9]*) ;; *) dex_level "$dex_path ($dex_mount)" "$dex_ipct" "inodes" ;; esac
done
IFS=$dex_old_ifs

exit "$dex_status"

#!/bin/sh
# MB-14a: TLS certificate expiry check for a scheduler or monitoring agent (docs/deployment/OPERATIONS.md, "Certificate
# expiry"). Needs only openssl. One line per target; exit 0 when all are fine, 1 when one expires within the warning
# window, 2 when one expires within the critical window, has expired, fails verification or cannot be reached.
#
#   scripts/check-cert-expiry.sh erp.example.com demo.example.com
#   scripts/check-cert-expiry.sh --warn-days 21 --crit-days 7 erp.example.com:443
#   scripts/check-cert-expiry.sh --file /path/to/customer-certificate.pem
#
# Caddy renews its certificates about 30 days before they expire, so a warning (under 21 days by default) means
# renewal has been failing for over a week: read `docker compose logs gateway`. Prints no certificate contents.
# A target is host, host:port, [IPv6] or [IPv6]:port. The chain is verified against the system trust store and the
# certificate must match the host name (or IP address); a handshake is given 20 seconds (`timeout`, or a watchdog where
# that command is missing).
set -eu
set -f # no globbing: targets and file names are used literally

dex_warn_days=21
dex_crit_days=7
dex_targets=
dex_files=

dex_usage() {
	sed -n '2,8p' "$0" | sed 's/^# \{0,1\}//'
	exit 3
}

while [ $# -gt 0 ]; do
	case "$1" in
	--warn-days) [ $# -ge 2 ] || dex_usage; dex_warn_days=$2; shift 2 ;;
	--crit-days) [ $# -ge 2 ] || dex_usage; dex_crit_days=$2; shift 2 ;;
	--file) [ $# -ge 2 ] || dex_usage; dex_files="$dex_files
$2"; shift 2 ;;
	-h | --help) dex_usage ;;
	-*) echo "check-cert-expiry: unknown option $1" >&2; dex_usage ;;
	*)
		case "$1" in
		*[!]A-Za-z0-9._:[-]* | "")
			echo "check-cert-expiry: not a host, host:port or [IPv6]:port: $1" >&2
			exit 3
			;;
		esac
		dex_targets="$dex_targets
$1"
		shift
		;;
	esac
done
case "$dex_warn_days$dex_crit_days" in *[!0-9]*) echo "check-cert-expiry: days must be whole numbers" >&2; exit 3 ;; esac
[ -n "$dex_targets$dex_files" ] || dex_usage
command -v openssl >/dev/null 2>&1 || { echo "check-cert-expiry: openssl is required" >&2; exit 3; }
if [ -n "$dex_targets" ] && ! openssl s_client -help 2>&1 | grep -q -- '-verify_hostname'; then
	echo "check-cert-expiry: this openssl cannot check host names (-verify_hostname); OpenSSL 1.1.0 or newer is required" >&2
	exit 3
fi

dex_status=0
dex_raise() { [ "$1" -le "$dex_status" ] || dex_status=$1; }

dex_handshake_seconds=20

dex_with_timeout() { # COMMAND...: runs it for at most dex_handshake_seconds, its output on stdout
	if command -v timeout >/dev/null 2>&1; then
		timeout "$dex_handshake_seconds" "$@"
		return
	fi
	"$@" &
	dex_pid=$!
	# The watchdog's output goes nowhere, so a command substitution around this function does not wait for it.
	(
		sleep "$dex_handshake_seconds"
		kill "$dex_pid" 2>/dev/null
	) >/dev/null 2>&1 &
	dex_watchdog=$!
	dex_rc=0
	wait "$dex_pid" || dex_rc=$?
	kill "$dex_watchdog" 2>/dev/null || true
	wait "$dex_watchdog" 2>/dev/null || true
	return "$dex_rc"
}

dex_evaluate() { # LABEL PEM-TEXT
	dex_label=$1
	dex_end=$(printf '%s\n' "$2" | openssl x509 -noout -enddate 2>/dev/null | sed 's/^notAfter=//') || dex_end=
	if [ -z "$dex_end" ]; then
		echo "CRITICAL $dex_label: no certificate could be read"
		dex_raise 2
		return
	fi
	if ! printf '%s\n' "$2" | openssl x509 -noout -checkend 0 >/dev/null 2>&1; then
		echo "CRITICAL $dex_label: expired on $dex_end"
		dex_raise 2
	elif ! printf '%s\n' "$2" | openssl x509 -noout -checkend $((dex_crit_days * 86400)) >/dev/null 2>&1; then
		echo "CRITICAL $dex_label: expires $dex_end (under $dex_crit_days days)"
		dex_raise 2
	elif ! printf '%s\n' "$2" | openssl x509 -noout -checkend $((dex_warn_days * 86400)) >/dev/null 2>&1; then
		echo "WARNING  $dex_label: expires $dex_end (under $dex_warn_days days)"
		dex_raise 1
	else
		echo "OK       $dex_label: expires $dex_end"
	fi
}

dex_old_ifs=$IFS
IFS='
'
for dex_target in $dex_targets; do
	IFS=$dex_old_ifs
	[ -n "$dex_target" ] || continue
	case "$dex_target" in
	\[*\]:*) dex_host=${dex_target%%\]:*}; dex_host=${dex_host#\[}; dex_port=${dex_target##*\]:} ;;
	\[*\]) dex_host=${dex_target#\[}; dex_host=${dex_host%\]}; dex_port=443 ;;
	*:*:*) dex_host=$dex_target; dex_port=443 ;; # a bare IPv6 address
	*:*) dex_host=${dex_target%:*}; dex_port=${dex_target##*:} ;;
	*) dex_host=$dex_target; dex_port=443 ;;
	esac
	case "$dex_port" in
	"" | *[!0-9]*)
		echo "CRITICAL $dex_target: not a valid port"
		dex_raise 2
		continue
		;;
	esac
	case "$dex_host" in
	*:*) dex_connect="[$dex_host]:$dex_port"; dex_ip=1 ;;
	*[!0-9.]*) dex_connect="$dex_host:$dex_port"; dex_ip=0 ;;
	*) dex_connect="$dex_host:$dex_port"; dex_ip=1 ;;
	esac
	dex_label="$dex_host:$dex_port"
	# The handshake output is kept in a variable; only the leaf certificate and the verification result are used. The
	# chain is checked against the system trust store, and the name against the host (an IP against -verify_ip): a
	# certificate for another name fails here as it would in a browser. SNI is sent for host names only.
	if [ "$dex_ip" = 1 ]; then
		dex_out=$(dex_with_timeout openssl s_client -connect "$dex_connect" -verify_ip "$dex_host" \
			</dev/null 2>/dev/null) || true
	else
		dex_out=$(dex_with_timeout openssl s_client -connect "$dex_connect" -servername "$dex_host" \
			-verify_hostname "$dex_host" </dev/null 2>/dev/null) || true
	fi
	dex_pem=$(printf '%s\n' "$dex_out" | sed -n '/-----BEGIN CERTIFICATE-----/,/-----END CERTIFICATE-----/p')
	if [ -z "$dex_pem" ]; then
		echo "CRITICAL $dex_label: no TLS certificate received (unreachable, refused or timed out)"
		dex_raise 2
		continue
	fi
	dex_verify=$(printf '%s\n' "$dex_out" | sed -n 's/^[[:space:]]*Verify return code: //p' | tail -n 1)
	case "$dex_verify" in
	"0 (ok)") ;;
	"")
		echo "CRITICAL $dex_label: no verification result (the handshake was cut short)"
		dex_raise 2
		;;
	*)
		echo "CRITICAL $dex_label: certificate verification failed: $dex_verify"
		dex_raise 2
		;;
	esac
	dex_evaluate "$dex_label" "$dex_pem"
done
IFS=$dex_old_ifs

dex_old_ifs=$IFS
IFS='
'
for dex_file in $dex_files; do
	IFS=$dex_old_ifs
	[ -n "$dex_file" ] || continue
	if [ ! -r "$dex_file" ]; then
		echo "CRITICAL $dex_file: cannot read the file"
		dex_raise 2
		continue
	fi
	dex_evaluate "$dex_file" "$(cat "$dex_file")"
done
IFS=$dex_old_ifs

exit "$dex_status"

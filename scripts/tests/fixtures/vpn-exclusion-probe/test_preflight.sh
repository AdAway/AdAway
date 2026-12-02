#!/usr/bin/env bash
# Offline: the runner's PATH contains only a fake adb and the host's tr and awk.
set -euo pipefail
runner=$(cd "$(dirname "$0")" && pwd)/run.sh
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
ln -s "$(command -v tr)" "$tmp/tr"
ln -s "$(command -v awk)" "$tmp/awk"
cat > "$tmp/adb" <<'STUB'
#!/bin/sh
[ "$1 $2 $3" = '-s emulator-5554 shell' ] || exit 99
shift 3
printf '%s\n' "$*" >> "$TRACE"
case "$*" in
    'id -u') echo 2000 ;;
    'am get-current-user') echo 0 ;;
    'settings --user 0 get secure always_on_vpn_app') printf '%s\n' "$APP"; exit "$APP_RC" ;;
    'settings --user 0 get secure always_on_vpn_lockdown') printf '%s\n' "$LOCK"; exit "$LOCK_RC" ;;
    'dumpsys connectivity') echo 'Deliberately stop at the next read-only guard' ;;
    *) exit 99 ;;
esac
STUB
chmod +x "$tmp/adb"

check() {
    local label=$1 app=$2 app_rc=$3 lock=$4 lock_rc=$5 last=$6 rc=0
    local expected=$'id -u\nam get-current-user\nsettings --user 0 get secure always_on_vpn_app'
    if [[ "$last" != app ]]; then expected+=$'\nsettings --user 0 get secure always_on_vpn_lockdown'; fi
    if [[ "$last" == next ]]; then expected+=$'\ndumpsys connectivity'; fi
    : > "$tmp/trace"
    env -i PATH="$tmp" TRACE="$tmp/trace" APP="$app" APP_RC="$app_rc" LOCK="$lock" LOCK_RC="$lock_rc" \
        "$BASH" "$runner" emulator-5554 "$tmp/evidence" > "$tmp/output" 2>&1 || rc=$?
    if [[ "$rc" != 77 || "$(<"$tmp/trace")" != "$expected" || -e "$tmp/evidence" ]]; then
        printf 'FAIL %s (exit %s)\n%s\n%s\n' "$label" "$rc" "$(<"$tmp/trace")" "$(<"$tmp/output")" >&2
        exit 1
    fi
    printf 'PASS %s\n' "$label"
}

check lockdown-null          null 0 null    0 next
check lockdown-zero          null 0 0       0 next
check lockdown-enabled       null 0 1       0 lock
check lockdown-empty         null 0 ''      0 lock
check lockdown-unknown       null 0 unknown 0 lock
check lockdown-whitespace    null 0 ' 0'    0 lock
check lockdown-failed-empty  null 0 ''      1 lock
check lockdown-failed-zero   null 0 0       1 lock
check lockdown-failed-null   null 0 null    1 lock
check app-configured         org.example.vpn 0 0 0 app
check app-empty              ''      0 0 0 app
check app-zero               0       0 0 0 app
check app-unknown            unknown 0 0 0 app
check app-failed-null        null    1 0 0 app

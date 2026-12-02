#!/usr/bin/env bash
# Parent-operated only. am instrument itself can restart the target: check VPNs BEFORE it.
set -euo pipefail
serial=${1:?Usage: bash run.sh emulator-SERIAL NEW_EVIDENCE_FILE}
log=${2:?Specify a new evidence file}
[[ "$serial" =~ ^emulator-[0-9]+$ && ! -e "$log" ]] || { echo 'Need an explicit emulator serial and unused log path' >&2; exit 2; }
device=(adb -s "$serial")
skip() { printf 'SKIP: %s\n' "$*" >&2; exit 77; }
[[ "$("${device[@]}" shell id -u | tr -d '\r')" == 2000 ]] || skip 'requires ordinary non-root adb shell'
[[ "$("${device[@]}" shell am get-current-user | tr -d '\r')" == 0 ]] || skip 'primary user only'
always_on_app=$("${device[@]}" shell settings --user 0 get secure always_on_vpn_app) || skip 'cannot read always-on VPN app'
[[ "${always_on_app%$'\r'}" == null ]] || skip 'always-on VPN app configured or unknown'
lockdown=$("${device[@]}" shell settings --user 0 get secure always_on_vpn_lockdown) || skip 'cannot read VPN lockdown'
case "${lockdown%$'\r'}" in
    null|0) ;;
    *) skip 'VPN lockdown enabled or unknown' ;;
esac
snapshot=$("${device[@]}" shell dumpsys connectivity | tr -d '\r')
# Inspect active network agents, not request histories containing the word VPN.
if ! awk '
    /^Current Networks:/ { section=1; next }
    section && /^[^[:space:]]/ { section=0 }
    section && /^[[:space:]]*NetworkAgentInfo/ {
        count++
        if (!match($0, /Transports: [A-Z0-9_|]+/) || substr($0,RSTART,RLENGTH) ~ /VPN/) unsafe=1
    }
    END { exit !(count && !unsafe) }
' <<<"$snapshot"; then skip 'existing VPN or unrecognized active-network dump'; fi
services=$("${device[@]}" shell dumpsys activity services org.adaway/.vpn.VpnService)
[[ "$services" == *"ACTIVITY MANAGER SERVICES"* && "$services" != *"ServiceRecord{"* ]] || skip 'AdAway service exists or state unknown'
for id in a b; do
    pkg="org.adaway.qa.exclusion.$id"
    [[ "$("${device[@]}" shell pm path "$pkg")" == package:* ]] || { echo "Missing $pkg" >&2; exit 2; }
    "${device[@]}" shell am force-stop --user 0 "$pkg"
done
case_name='org.adaway.vpn.worker.VpnExcludedAppsLiveRoutingInstrumentedTest#bothProbeUidsBypassAfterSelectAndResolveRedirectAfterDeselect'
"${device[@]}" shell am instrument --user 0 -w -r -e class "$case_name" -e adawayLiveExclusionProbe true \
    org.adaway.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$log"
if grep -Eq '^INSTRUMENTATION_STATUS_CODE: -(3|4)$' "$log"; then skip 'instrumentation skipped; see evidence'; fi
grep -Fxq 'OK (1 test)' "$log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$log"
for id in a b; do
    for phase in select deselect; do
        grep -Fq "vpnExclusionEvidence=probe=org.adaway.qa.exclusion.$id condition=$phase " "$log"
    done
done

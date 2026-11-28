# Non-root filter journeys, November 28

The [published beta](https://github.com/stevesolun/AdAway/releases/tag/v13.5.8b),
[PR 31](https://github.com/stevesolun/AdAway/pull/31) at `8a427852b`, and this
successor build are three different revisions. This page records local debug
evidence, not signed-APK or physical-device acceptance. The prior PR's hosted
run had 709 passes and 21 skips. The [control-to-test crosswalk](post31-oracles.csv)
identifies the specific journeys and their evidence. Counts below overlap and
must not be added.

| User action | Observed on the emulator | Boundary |
|---|---|---|
| Select filters, remove a source, return from its editor, or retry a previous result | Android 14: 40 Discover cases passed, including single-switch download failure/recovery, missing URL, removal dismissed with Cancel/Back/outside, and stale result actions. Android 11: corrected touchscreen input passed each of three previously failing actions individually and the entire 29-case catalog/recovery/dialog group. | The row-vs-bulk conflict covered a pending row, not every already-written row or unsupported format. |
| Review a saved set before applying it | Empty, missing-only, identical, deleted/replaced same-name set, changed URLs and equal-count/different-membership previews were exercised. Rename/delete while a write was queued failed on the original and passed after the fix. | A Room rollback is not proof of crash-atomic updates across the database and preferences. |
| Dismiss a draft or manage a scheduled set | Keyboard Back, dialog Back, Cancel, outside tap, rotation and scheduled-set dismissal exercised. Manager Daily confirmation passed with both 12- and 24-hour clocks. Android 14 profile/list/schedule group: 56 passes. | Schedule registration was observed; not a wall-clock firing test. |
| Submit a rules search; clear and refresh DNS history; rotate standalone Sources | IME Search and Enter returned to the same Home after clearing the query with the first Back. Clearing logs kept recording and the rule; refreshing displayed new history. Sources retained its restored fragment and queued work. | Standalone Sources used its declared parent stack. This does not prove picker/process-death or failed-worker recovery. |
| Tap actual Android subscription notifications | Android 14: seven separately opted-in states passed: foreground, background, removed task, completed, retry, cancel and notifications blocked. A real shade tap opens Home; Discover's progress/result was checked against the one job. Tagged results survived teardown. Blocked state asserted absence, not a tap. | Removing the task is not killing the process. Other Android skins can implement a different notification shade. |
| Select or deselect all excluded apps | The underlying saved list preserved hidden packages; switches and persistence were checked after reopening. Two independent client apps then made real Android DNS lookups, as described below. | Android VPN mode, no root, two OS versions, system DNS, no browser-specific encrypted DNS claim. |

## App exclusions measured on the wire

Production debug APK SHA-256: `0b49af9e0699528db52f6e4193d8a564b0072028709ae077963fcb90fa1b3553`.
Test APK: `8640161bf8b990b06469a9c8f488d15e82ea195459ac966753832860d77ba314`.
The ordinary app queries were **not bound** to a network. In a separate control
the harness explicitly sent a DNS query to the tunnel's advertised server.
The stored redirect, live rule lookup and this UDP response all agreed.

| Platform | Independent client UIDs | Select all: excluded, example.com | Deselect all: included, example.org |
|---|---|---|---|
| Android 11 | 10173, 10174 | Both on upstream; 172.66.147.243 and 104.20.23.154 | Both on VPN; only 203.0.113.42 |
| Android 14 | 10196, 10197 | Both on upstream; same public answers | Both on VPN; only 203.0.113.42 |

Each of the eight client/phase/platform combinations gave two consecutive
matching uncached answers, with zero observed mismatches. These are bounded
observations, not a guarantee of zero transition-time leakage. AdAway's own
unbound resolver returned public answers even with its tunnel up; it was not
used as a substitute for an ordinary independent client.

Reproduce on an idle disposable emulator with the two APKs built by
`scripts/tests/fixtures/vpn-exclusion-probe/build.sh`, the installed app and
test APKs, and prior VPN consent. Run the adjacent `run.sh SERIAL NEW_LOG`.
The guard refuses an active VPN, unknown network state, or a rooted shell.
The local transcripts `android11-uid-final.txt` and `android14-uid-final.txt`
have SHA-256 `93b3889e5d4e161121baf77034c181da61f203d6a72e6031edbb9a560483e907`
and `d6f358c29df6c0b4ddee6d139929ba1d8fee1126bbd423b23a0059833ff8ae62`.

## Cancellation during directory failure

A separate real-worker case held a directory lookup in Preparing, persisted
explicit cancellation, then returned an I/O failure. The earlier build
re-enqueued the same UUID and posted a tagged retry alert. Android 11, with
the same inputs on the corrected APK, reported terminal cancellation in the
job output and history, removed progress and posted no retry alert during
the final observation. This checks the worker's cancel flag independently of
WorkManager's own external request cancellation.

Test: `FilterListsNotificationNavigationInstrumentedTest` with
`bulkNotificationCase=cancelDirectoryError`. Corrected app SHA-256:
`011a309852cf4b650f961a73f876cec025e05a9dd7fc9c223c201c5af8291954`;
test APK: `9754a088f90d6be2d87f75224c9fce4e99aa122ead9155c04e3da0690ffb7255`.

## Whole-suite results

| Local run (not the public APK) | Passed | Skipped | Failed |
|---|---:|---:|---:|
| Android 14, before the final cancellation correction (`0b49af9e`) | 752 | 22 | 0 |
| Android 11, after that correction (`011a3098`) | 751 | 23 | 0 |
| JVM, corrected app | 780 | 3 | 0 |
| Host tooling with the project JDK and SDK | 136 | 0 | 0 |

Each emulator run had 774 distinct method IDs and no duplicate terminal
results. Skips include opt-in tests; neither skipped tests nor the smaller
focused runs are added to the pass totals above. Raw run SHA-256 values:
`f7bd1d5798458eec472b7fcf92d7f29a6c2d65401d3dd8c197b172c15e9b06fd`
(Android 14) and
`851d15de5e45af12c7ecdf90c388fb21cf8003aea6193cc0a9c9c24cecb2601e`
(Android 11). Android lint passed. Fourteen offline probe-preflight cases
separately covered unreadable, ambiguous and configured VPN settings.

The two-client DNS test was also repeated on the corrected production APK on
both OS versions. First runs after the correction were successful; the
transcript hashes are `0713818a4bfe0360d9dbf727ac99c19c2be1ab8219228154ed34ea972f6a5a59`
(Android 14) and `bf3924a7debab48f59303d6097b734baabb98079fbd68a0e0028e7e23ee28883`
(Android 11).

After the whole suite, Android 14 grouped multiple notifications. The earlier
fixture tapped the group summary instead of the result, and its Home-route
assertion correctly failed. A test-only correction now expands the actual
System UI group before tapping the individual result. An opt-in run
(`bulkNotificationCase=completed`, `groupedShade=true`) required an actual
OS-assigned group, an actual expansion, a new Home activity and the matching
completed job. It passed with test APK
`867baffbda68717a141596cc701650e697b928b1ab701b53d2857d7669ce47fe`.
The final consecutive replay passed all nine modes: completed, cancelled,
foreground, background, removed task, retry, cancel during directory failure,
permission blocked and grouped completion. The grouped case also passed
independently beforehand. This corrects the QA harness, not the app's
notification intent. The individual replay logs use the prefix
`shade-verified-`; the independent grouped run SHA-256 is
`d0e3ccece9a8d0730d0d6136393de9cd1f9637bcd69dd2c8e70456b262721abd`.

See the [bug register](../bugs.csv) for baseline failures and matching methods,
and the [earlier coverage inventory](post8b-unmapped-controls.csv) for paths
not covered here. Physical-phone testing was deferred; retailer anti-bot
checks are not a pass/fail signal for DNS. No root sign-off is claimed.

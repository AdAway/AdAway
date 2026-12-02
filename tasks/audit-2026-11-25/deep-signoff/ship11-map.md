# 13.5.11b: non-root beta exit map

**Decision: 11b is the verified #32 baseline, not the publication target.**
The signed recovery and full debug suites passed. Additional UI findings below
are batched in the follow-up; do not tag 11b as the final candidate.
The integrated candidate contains the fix for
[B10-UX-001 / #32](https://github.com/stevesolun/AdAway/issues/32). The defect
was present in signed **10b**. The focused regression
[failed before the fix][red] and the [corrected test class passed 10/10][green].
Signed 11b then passed the same user journey without the stale warning. The published
[8b baseline](../../todo.md#published-android-beta-1358b), local 10b and local 11b are distinct.

## Finite beta exit

| Gate | Evidence needed to close it | Status at handoff |
|---|---|---|
| Identify the local candidate | Match package, version, signer, signed beta manifest, SBOM, checksums and artifact boundary to the local production APK. | **Verified**, 2026-12-02: non-debuggable `org.adaway`, 13.5.11b (130511), same pinned signer. [Artifact verification][identity] and [strict artifact/license boundary][license] passed. |
| Check the integrated change | Record JVM, host, lint and Android 11/14 connected results against the integrated revision; distinguish passes, skips and failures per run. Resolve a new in-scope blocker before exit. | 781 JVM tests passed, three skipped; 140 host tests passed. Lint: zero errors and 33 warnings. On [Android 11 and 14][full11], each had 771 passes and 25 skips (796 distinct methods, zero failures). The one added method passed; each older method kept its previous outcome on that API. |
| Check the delivered behavior | Offline failure retains the same source's rule and retry; successful recovery clears the old warning before another check. | **Passed** on the [signed Android 11 install][retry11]. The sole selected URL and its rules survived. Chrome rendered `example.org` and failed DNS for `ad.doubleclick.net`; the VPN log marked only the latter blocked. |

11b APK SHA-256: `160bc7779c22924a785da6ab0b7632f62193b5c7d560f9f76e829184994460df`.
There is no hosted provenance for this local artifact: the verifier did not
request attestations or verify its source commit. A passed artifact boundary
is not MIT clearance.

**Stop rule:** when these three gates have receipts and no unresolved in-scope
blocker remains, record *local non-root beta exit* and stop. Public delivery is
separate: protected review/CI, hosted artifacts and provenance are not yet
reported for 11b. This decision does not close the file-by-file or interaction
audit. Physical/OEM testing is deferred, not passed; privileged root-mode
operation is excluded. An emulator-only beta decision does not establish
stable-release sign-off.

## What signed 10b established

All three reports used 13.5.10b (130510), APK SHA-256
`469f08e1d1e7710c6e0e58088196692931cf66088a31ce62cf1ff225d4481c0f`.
The links point to local build reports; the observations below survive cleanup
of that directory.

| User action | Observed on the signed APK | Boundary |
|---|---|---|
| [Pick a document, lose the process, return via Recents][death] (SRC-003/004) | Android 14, VPN off. After actual process death, the unsaved editor kept the label, mode, URI and temporary grant; Apply saved without repicking. After a second death the row reopened with the same URI and persisted read-only grant. A separate discarded draft left no row or grant. | Same task, one provider/file. Not force-stop, reboot, removed task or loss of access during import. |
| [Edit a URL offline and recover][network] (SRC-004/005, E-04) | Android 11, changed URL: Apply failed with retry, the old target became Unknown locally, and reconnect restored the edited URL's rules before a manual tap. Online Chrome loaded `example.org`; `ad.doubleclick.net` failed DNS and only that target was marked Blocked in the log. Unchanged URL: offline Apply failed but the local checker retained Blocked by QA-Pollock. Explicit online retry succeeded and preserved the URL. | The offline checker is not live DNS. On that last retry 10b showed **both** "No Internet connection" and "Protection changes applied" until another Check. This is #32, not lost rules or a failed recovery. |
| [Export JSON and restore on a fresh profile][backup] (PREF-011) | Two offline Android 14 profiles; the same export and separately staged fixture. The enabled personal block rule and file-source definition returned, **not** its OS grant. A label-only rename succeeded without access. Repicking the file and saving restored persisted read-only access; refreshing that source then read one host. | Manual JSON, not platform/cloud restore. No refresh before regrant, global Apply or live DNS was tested here. |

## What the default suites measured

The [10b crosswalk summary][summary] matches exact test methods to 260 controls
against the two corrected **debug** suites, not the signed manual runs. Each OS
had 770 passed, 25 skipped, 0 failed ([suite identities](post9b-ownership.md)).
For 213 controls all linked probes passed on both; for 12 only some did.
**225/260 controls had at least one linked passing check on both platforms.
That is not 225 fully exercised workflows.** Of the other 35, 25 had no method
link and 10 had links but no pass on both. Neither category means "failed" or
"never tested." Manual and opt-in results do not change these counts.

The [per-control rows][rows] give the linked methods, skips and older evidence.
Use this index to find the 35, not as a new run list. IDs beginning `WF:` are
workflow variants, distinct from story IDs in the TSV.

| Default method result | Exact controls | What to carry forward |
|---|---|---|
| No link (3) | WF:DISC-020, WF:DISC-041, WF:DISC-045 | Backoff/restart and selected removal dismissals have receipts; leaving during active retrieval is a different case. |
| No link (4) | WF:SRC-008, WF:SRC-030, WF:SRC-044, WF:SRC-047 | Earlier error rows, previews, manager returns and pending Apply have scoped evidence. A cleared check banner does not prove a failed row cleared or the last row was reachable. |
| No link (4) | WF:SCH-005, WF:SCH-007, WF:SCH-011, WF:SCH-020 | Picker/label evidence is not an actual weekly firing or spoken traversal. |
| No link (5) | WF:SITE-001, WF:SITE-002, WF:SITE-003, WF:SITE-005, WF:SITE-006 | Historical browser samples depend on the selected lists. A retailer challenge is neither accepted store content nor a DNS failure. |
| No link (9) | ON-03, L-10, F-07, V-07, G-04, P-05, P-07, P-08, PU-05 | Historical prompt, Apply, picker, log and preference evidence is scoped to the action taken. V-07 needs hardware (deferred); ON-03 was a missing-root prompt, not privileged operation. |
| Linked; no pass on both (3) | WF:DISC-055, N-06, N-05 | [Prior opt-in subscription shade runs](post31-journeys.md) followed the same job across Home and Discover. Earlier VPN shade Pause/Resume is separate; it did not pair both transitions with target/control DNS. |
| Linked; no pass on both (7) | S-04, S-05, S-06, G-02, PV-06, PV-07, B-03 | Prior emulator drawer launches, [two-client VPN exclusions](post31-journeys.md) and [Android local transport restore](platform-restore.md) are separate evidence. A sort comparator is not a rendered Sort-menu interaction. Manual 10b JSON import is not B-03. |

## Follow-up evidence

The subsequent [12b candidate report](ship12-release.md) tracks the actual
release target. The [11b per-control CSV](ship11-control-runs.csv) records
the exact method links behind its 225/260 default-suite coverage floor.

Additional 11b checks, not part of the default suite counts:

- [Seven navigation controls][nav11] passed on signed Android 14: all three
  launcher shortcuts and Back, Preferences to DNS log and back, Help/Donate
  browser destinations, both log sort orders, exact hostname URL and clipboard.
- [Restored document][file11]: targeted refresh without permission visibly
  failed, leaving the selection and personal rule intact. Repicking restored
  one file rule. The VPN returned its block response for both expected names,
  but not the control. The failure row exposed a truncated Android exception
  instead of directing the user to the picker; functional recovery is not
  a pass for the wording.
- [Unforced scheduled dispatch][schedule11]: the chosen time persisted,
  the correct worker was queued, and unmetered connectivity was satisfied.
  At the end of observation the OS still showed 56m 43s to eligibility.
  No worker was forced and no on-time fetch or notification is claimed.

Disposition of the four ranked investigation items:

1. **Restored file:** tested the missing grant before repicking. Recovery worked; the failure did not explain the picker. Fixed in 12b.
2. **Real schedule:** observed the chosen schedule and OS constraints; did not observe a natural execution or notify-only versus automatic outcomes. Do not count the queued worker as a completed update.
3. **Durable selection:** on [11b debug][set11], killed the writer after the membership commit and before the active-profile preference update, in a deliberately widened window. After restart, the original selected rows survived; Sources still offered Apply. Opening Discover repaired the saved identity. A separate staged test kept the original task. Neither is a naturally timed kill on the signed APK.
4. **Active Discover navigation:** a [held lookup][bulk11] retained the one job and its correct original membership; the visible checks were lost. Fixed and covered in 12b. Package-list changes during selection are a separate variant.

Record one build, starting state, action and observable outcome per new check.
Escalate a reproduced beta-impacting defect to the release owner; otherwise
leave unexercised variants **not yet**. No exhaustive audit, physical or root
pass is implied by a local beta decision.

[death]: ../../../app/build/reports/audit-2026-11-25/ship10-process-death/REPORT.md
[network]: ../../../app/build/reports/audit-2026-11-25/ship10-network-retry/report.md
[backup]: ../../../app/build/reports/audit-2026-11-25/ship10-backup-roundtrip/REPORT.md
[summary]: ../../../app/build/reports/audit-2026-11-25/ship10-crosswalk/summary.json
[rows]: ../../../app/build/reports/audit-2026-11-25/ship10-crosswalk/control-executions.csv
[full11]: ../../../app/build/reports/audit-2026-11-25/ship11-connected/report.md
[retry11]: ../../../app/build/reports/audit-2026-11-25/ship11-signed-retry/report.md
[nav11]: ../../../app/build/reports/audit-2026-11-25/ship11-navigation/RESULTS.md
[set11]: ../../../app/build/reports/audit-2026-11-25/ship11-set-recovery/REPORT.md
[bulk11]: ../../../app/build/reports/audit-2026-11-25/ship11-bulk-navigation/report.md
[file11]: ../../../app/build/reports/audit-2026-11-25/ship11-file-recovery/REPORT.md
[schedule11]: ../../../app/build/reports/audit-2026-11-25/ship11-schedule/README.md
[red]: ../../../app/build/reports/audit-2026-11-25/ship10-network-retry/fix/red.log
[green]: ../../../app/build/reports/audit-2026-11-25/ship10-network-retry/fix/green.log
[identity]: ../../../app/build/reports/audit-2026-11-25/ship11-recovery/verification.md
[license]: ../../../app/build/reports/audit-2026-11-25/ship11-recovery/artifact-license.md

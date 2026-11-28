# Android beta 13.5.9b: local qualification

The [public beta is 13.5.8b](https://github.com/stevesolun/AdAway/releases/tag/v13.5.8b).
[PR 31](https://github.com/stevesolun/AdAway/pull/31) precedes these changes.
This report concerns a separate signed local build, not the hosted release.
The [gate list](beta-exit-gates.csv) distinguishes executed journeys from
unresolved conditions. Physical-device testing is deferred, and root is out of scope.

## Filter schedules

The worker now records which set, URL or global schedule was due before
retrieval. On completion it credits only that same schedule. A rename keeps
the set identity; deleting a set, reusing its name, changing its membership,
or moving a schedule must not let the old run claim the new slot. Downloading
a URL for a due set must not advance a separate URL schedule which was not due.

| Held retrieval on Android 14 | Earlier debug build | Corrected debug build |
|---|---:|---:|
| Named sets and the independent URL clock | 6 failed, 1 passed | 7 passed |
| Individual and global schedule edits and controls | 4 failed, 2 passed | 6 passed |

Same-device A/B baseline APK SHA-256:
`f5956632e995786a6f8e1088cf39084fb1f2319b923bfcb677936ead2c6f3816`.
Local transcripts: `named-race-{before,after}.txt` and
`schedule-edit-{before,after}.txt` under
`app/build/reports/audit-2026-11-25/candidate-1359/`. These tests hold the
worker in retrieval; they do not simulate a week of wall-clock time.

One distinct clock edge remains open (`B9-SCH-004`): switch a never-run URL
off and back on with identical settings before that URL's download finishes.
Those final settings and the zero prior clock match the original snapshot.
The old job can therefore count for that schedule. It fetched the same URL;
this is not evidence of a missing list or an unblocked ad. Source review
identified this case; it was not in the Android A/B tests above.

The final suite also reran all seven named-set cases with a stricter check:
the renamed original ID must actually receive in-window credit. All passed.

## Signed artifacts

| Build | SHA-256 | Disposition |
|---|---|---|
| Public 13.5.8b | `41ef4318bc5b77d87ea95005c4effaef46c4c7feceef58149c58d7ded6240fec` | Published baseline |
| First local 13.5.9b | `a90d66f514c0595733af8f242ce055cb13af46122e425a03fe53d2c7ca129ee2` | Superseded before distribution; lacks the scheduler fix |
| Corrected local 13.5.9b | `1a3a5aed1b81022da9b2d691a9c9f94683fbafc25424194fcec3f4f44d7834c6` | Signed beta candidate; not published |

For the corrected APK the release verifier checked the package (`org.adaway`),
code (`130509`), non-debuggable flag, expected signer, beta channel,
checksums, manifest payload and signature. The license-boundary check passed.
These local checks do not provide GitHub build provenance or attestations.
The future download address in the signed manifest is not a published asset.

## Signed upgrade

Two non-root Android 14 emulators installed the actual public 8b, configured
Firebog AdGuard DNS (`https://v.firebog.net/hosts/AdguardDNS.txt`) through the
custom URL screen, and upgraded to the corrected APK through Android's
installer. The verified installed bytes matched the corrected SHA above.
The source and beta preference survived in both lanes. Neither was a clean
install masquerading as an upgrade: first-install time and app ID persisted.

- **Previously on:** protection was off after installation and on resuming
  Home. One deliberate tap restored the tunnel without new consent:
  `doubleclick.net` was blocked while `example.org` resolved.
- **Deliberately off:** remained off through browsing, returning to Home and
  relaunch. Both domains resolved as expected outside the VPN.

Chrome displayed the RFC 2606 HTTPS document in both lanes. No app crash
or ANR was observed in the capture; no competing VPN was active. This does
not check all ad formats, websites, network handoffs or OEM firmware. The
installer path does not exercise an in-app upgrade prompt or its cancellation.
Raw receipts: `app/build/reports/audit-2026-11-25/upgrade-13.5.9b/round-2-1a3a5aed/`.

## Local checks

Full Android 14 debug run: **763 passed, 25 skipped, 0 failed** in 323 seconds.
All 788 terminal method IDs were distinct. The skips included opt-in network,
root, performance, backup, notification and consent/device-fixture conditions.
Do not add the focused cases to this total. Installed debug APK SHA-256:
`861134c1c3a0576480532766b8794e3c8580640c24ce1190bc29fa8a6268dbd4`;
installed test APK:
`3df58f7a5b25613953e4815486b450caa4cfcc09d46742da935c2c3e51627551`.
Full transcript (`api34-full-final.txt`):
`5abc2565fd22715d3411ba32bb1153815cc4e299df7a65a569e24675e9743f0f`.

The corrected build passed Android lint, 780 JVM tests (3 skipped) and all
140 host-tooling tests. On Android 14, two real document-picker journeys
passed: cancellation and file selection after recreating both the underlying
standalone Sources screen and its editor. The editor kept the draft, only a
selected file acquired a read grant, and discarding the draft did not save a
subscription or queue an update. Neither path killed the process.
The focused picker transcript is `picker-rerun.txt`, SHA-256
`eb2f16892d96f8d6068cf107aa060b8f1dae4815be1399595cc1aea7a5a69bde`.

Local-file follow-up (`B9-EDIT-001`): the editor takes a persistent read grant
before Save and production has no release path when the user discards a
draft. The picker test checked actual grant acquisition and the absence of a
saved row, not release after Back. No unintended file reads were observed.
This is separate from adding filters by HTTPS URL.

All nine Home startup checks passed. The retained diagnostics now distinguish
popup dispatch, actual HEAD requests, in-flight state, completion, and Room's
stored dates. The historical intermittent [issue 28](https://github.com/stevesolun/AdAway/issues/28)
is not explained by a later green run and is not closed by this report.

The signing command now rejects unknown or repeated options rather than
silently signing a different channel. It checks that its manifest and checksum
outputs do not alias the input APK or each other, and the hosted workflow
supplies the manifest key via the environment, not a command-line argument.
Tests use disposable keys. No actual key exposure is claimed.

See the [registered bugs](../bugs.csv) (`B9-SCH-001` through `003` and
`B9-REL-001` through `003`) and the
[previous debug journey evidence](post31-journeys.md) for scope.

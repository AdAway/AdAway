# After 13.5.9b: document access and URL schedules

Public 13.5.8b, the local 9b phone APK, and the local 10b candidate are
distinct artifacts. This is non-root QA. It does not certify all workflows
or authorize publication; the [protected PR](https://github.com/stevesolun/AdAway/pull/31)
precedes these changes.

## Reproduced, then fixed

| Path | 9b debug on Android 14 | Corrected behavior |
|---|---|---|
| Discard a newly selected document; rotate the draft | A lasting read grant remained after Back with no saved source. | No lasting read grant or source row remained. |
| Save a real document but fail the insert; retry Save | Access remained after the failed insert. | The editor kept the draft and reported failure. Retry saved the source and retained access. A second draft for the same URI could be discarded without revoking the saved source's grant. |
| First scheduled URL download: switch Off/on or delete/re-add with the same settings | The old worker credited both replacements. | The unchanged URL got credit immediately. The replacement stayed due until its own download. A no-op save preserved credit, including the legacy no-token case. |

The file tests used the actual Android document picker, inspected OS read grants
and Room rows, and induced a failure in the test fixture's insert. The schedule
tests held a worker during retrieval and checked its next run, not wall-clock
delivery. 9b debug baseline SHA-256:
`861134c1c3a0576480532766b8794e3c8580640c24ce1190bc29fa8a6268dbd4`.
In the same test harness the baseline failed 2/3 picker cases and 2/9 schedule
cases. The first corrected debug passed all 34 focused picker/editor/schedule
cases, before the additional missing-grant rename cases were added.

**Review follow-up:** the first fix also required a document grant for a
label-only rename. An Android 11 test reproduced that regression on the
first 10b debug APK. On the corrected APK, metadata-only rename kept the
original row and rules without a download; explicitly reselecting the same
ungranted document still reported denial after rotation. A user could also
recover from a denied new file by switching back to the original URL.
The corrected three-case run passed (`rename-after.txt`). A grant from a
previously saved source is not an entitlement to a different document.

An initial Android 11 group stopped after test teardown timed out: saving
the tiny file had also launched a real update of the three enabled default
sources. The revised fixture still checks the actual enqueue on successful
Save, but keeps the update slot held and cancels its own pending refresh
before releasing it. Its three Android 11 picker cases passed.

## Artifacts

The first local 10b proposal, `4d8e3aca3302afda244230957a3e402728334691fae5a087a87b7187cc2e47eb`,
had an unrelated regression in metadata-only file edits and was held back.
The corrected signed candidate is **13.5.10b (130510)**, APK SHA-256
`469f08e1d1e7710c6e0e58088196692931cf66088a31ce62cf1ff225d4481c0f`.
Local verification checked the package/version, non-debuggable flag, pinned signing
certificate, signed beta manifest, APK and SBOM checksums, and release license
boundary. There are no hosted attestations for this build. The public release
is still [13.5.8b](https://github.com/stevesolun/AdAway/releases/tag/v13.5.8b).

The [signed upgrade and ordinary browsing report](general-url-browser-9b.md)
checks the exact final bytes in a fresh Android 14 guest. The custom Dan
Pollock source and beta preference survived Android's in-place update.
Previously active protection did not resume on its own. After a deliberate
restart the ordinary resolver blocked the test ad domain but resolved the
control, and Chrome displayed a secure Wikipedia article.

On Android 11, a [separate direct 8b-to-10b installation and Domain Checker journey](signed-domain-checker-10b.md)
verified the installed hash and then asked the app to explain the blocked
name. It showed **Blocked** and **Filter source: Dan Pollock Hosts** for
`ad.doubleclick.net`. For `example.org` it showed **Unknown** with the
explanation that the domain was not in any blocked list. The system resolver
did not resolve the former and did resolve the latter. The interrupted
earlier emulator attempt is not counted as evidence of either verdict.

## Whole-suite verification

The final production debug APK was
`16412a81f1fb020b0d8f18079d566ecd0bd2e2046f916c4f643e2eb2dde75355`;
its test APK was
`212497b6f6fccb3836a50f102547c14af5a4423e33de4305aeb90ef35a16d0ba`.
Each final connected suite had 795 distinct terminal method IDs with no
duplicates. These are independent runs of the same suite, not 1,590
different tests.

| Platform | Passed | Skipped | Failed | Transcript SHA-256 |
|---|---:|---:|---:|---|
| Android 11 | 770 | 25 | 0 | `87cdbb457b26361308154f533c5e7e2795d077931786a4e8374c0395e41537ba` |
| Android 14 | 770 | 25 | 0 | `4073f933b702d085707197fddb2cbafe7423d3fb1d0b80580ab1a33957f30264` |

Transcripts: `api30-full-corrected.txt` and `api34-full-corrected.txt`.
Android lint completed with 0 errors and 32 warnings; JVM: 780 passed,
3 skipped, none failed; host tooling: all 140 passed. Skips and opt-in
workflows are not counted as passes.

Local transcripts and the corrected release report are under
`app/build/reports/audit-2026-11-25/post9b-ownership/`. Prior signed 9b
evidence and its historical limitations are [recorded separately](candidate-13.5.9b.md).

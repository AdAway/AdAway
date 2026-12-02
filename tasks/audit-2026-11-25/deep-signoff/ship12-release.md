# 13.5.12b: non-root Android beta

This is the frozen local candidate. It is not the public 13.5.8b release.
Package `org.adaway`, code `130512`, non-debuggable. APK SHA-256:
`33ce72c6c6161509a24f1fe0179748ab9fb30f459af3cb1b55ec3284e0f08dd2`.
The pinned signer is unchanged. Local verification accepted the signed beta
manifest, APK/SBOM checksums and strict artifact/license boundary; it did not
verify hosted provenance. A tagged build must be verified independently.

**Evidence availability (2026-12-02 test phase): blocked.** This worktree
contains neither the signed APK nor the four linked reports and original
final-suite transcripts. The report links point into ignored build output;
no accessible original bundle is recorded here. The results and hashes below
are historical records, not reverified results from this test phase. The
original hash-matched APK and transcripts, together with the signed UI
receipts, remain required for review. Fresh debug runs cannot replace them.

The protected destination is `master`. It requires Development build,
Connected Android tests, Validate locales, C++ analysis, Java analysis and
CodeQL. Protection applies to administrators; force pushes and deletion are
disabled. PR #31 is an ancestor, not the complete release. Do not sign a tag
for its older head or publish a locally verified APK as a hosted build.

Production commits: `499b5fd66` (offline warning) and `51a75ef20` (Discover
selection, file guidance, version and regression tests). The release APK's
hash and signer were checked independently; a local commit is not an
attestation. JVM: 782 passed, three skipped. Host tooling: 140/140 passed.
Android lint: zero errors, 33 warnings.

| Finding | What failed | What changed and how it was checked |
|---|---|---|
| B10-UX-001 (#32) | On 10b, a fresh successful update and the old offline warning appeared together. | Retire only the earlier metadata error after a successful full network retrieval. Failed retries, newer checks and unrelated pending changes keep their owners. [Signed 11b baseline and two full debug suites](ship11-map.md). |
| B11-UX-001 | Restoring a local document did not restore its OS grant. Refresh showed clipped provider/process details with no recovery instructions. | Show the existing translated picker guidance for this specific document grant denial. On [signed 12b][file], the user could read the whole message, pick the document again and refresh to one enabled host with no stale error. HTTP and unrelated file errors retain their previous presentation. |
| B11-DISC-001 | Navigating Home and back during an active bulk lookup lost the visible checkmarks. The same job still imported exactly its original scope. Idle tab return also lost an unpruned check. | Keep checked IDs for the lifetime of the current activity's Discover tab. Filtering may prune IDs; starting an independent activity does not inherit them. The regression holds a controlled detail response, follows the same job through navigation, then compares the two final memberships. |

On the [signed directory screen][selection], MoaAB and Hosts Blocking stayed
checked across Home and back. The subscription confirmation counted exactly
two; narrowing the search to MoaAB and clearing it left one. Neither public
bulk action was confirmed. Both selected-action buttons were enabled; that
alone is not evidence of an existing subscription or a completed removal.

**Upgrade and VPN.** On [signed Android 14][upgrade], the 11b-to-12b update
kept the application UID, original install time, and sole enabled StevenBlack
filter and URL. The VPN was off after upgrade and required one explicit
resume. Offline Check and full refresh both showed failure. After reconnecting,
Update all cleared the obsolete warning before another Check. With VPN active,
the listed ad hostname was blocked and Chrome rendered the ordinary HTTPS
control. This is neither silent VPN restoration nor a cosmetic ad-block claim.

**Test harness corrections.** The first two 12b debug suites exposed a detached
geometry fixture that bound rows without initializing selection and a new
bulk test that assumed a stock-screen checkbox was visible. The stock test
also left an unrelated follow-up update racing its teardown. The fixtures
now seed the deliberately detached state, measure the actual hit point, and
record the follow-up request without launching another downloader. The
selection, job membership and geometry assertions were retained. This did
not change the signed APK.

**Recorded final local beta exit: passed.** The [unfiltered final suites][suites]
each matched 798 distinct starts to 798 terminal method IDs. Android 11 and
14 each recorded **773 passed, 25 assumption skips, zero failures**. #32 and
both Discover tab-return tests passed on both platforms. Initial runs had
six failed methods on Android 11 and five on Android 14; these are not erased
by the final pass. The additional initial Android 11 source-editor timeout did
not recur; its cause was not established. The final debug app hash was
`15647fc795d822eb9fb58d729d64307fb98de4858b24d935e7d2ac9798a83e14`
and the corrected test APK hash was
`9eea51f5287ca72612cce72a37e106f18e028b922826da3efa9f5010f1367d8d`.
Transcript hashes (Android 11, 14 respectively):
`c861cb67bf3bd0a47ff637f665a0f7b337f046370de77431e29145ed8faa2fb5`,
`71e008b634d272e70acaf40fb6beb7ec84a3d3cde642f43347e39531dfef9d76`.

**What the tests mean.** The [control crosswalk](ship11-control-runs.csv)
contains exact per-control method links for the last 11b baseline. Of 260
controls, 225 had a linked passing method on both platforms, not 225 fully
tested workflows. Signed and opt-in observations supplement those results;
they do not silently promote skipped methods.
In 12b, `activeDetailTabReturnKeepsChecksAndOriginalBulkMembership` adds
executed links for WF:DISC-020 and WF:DISC-045, previously unmapped in the
default suite. This raises the floor to 227/260 with at least one linked
passing method on both APIs, not 227 complete stories.

**Remaining boundaries.** Physical/OEM verification is deferred and privileged
root operation is excluded. A queued periodic update is not proof of exact
wall-clock delivery. DNS filtering covers compatible host/domain rules, not
every cosmetic rule, first-party ad or browser DNS configuration. These are
not claims of stable release, every possible UI sequence, or public delivery.

[file]: ../../../app/build/reports/audit-2026-11-25/ship12-file-guidance/signed/REPORT.md
[selection]: ../../../app/build/reports/audit-2026-11-25/ship12-signed-selection/REPORT.md
[upgrade]: ../../../app/build/reports/audit-2026-11-25/ship12-upgrade-retry/report.md
[suites]: ../../../app/build/reports/audit-2026-11-25/ship12-connected-final/report.md

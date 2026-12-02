# Releasing

## 1. Checking bugs and technical debt

### Lint checks

Run `./gradlew :app:lintDebug --dependency-verification=strict` for the Android
lint check used by CI. Its HTML report is `app/build/reports/lint-results-debug.html`.
Use `./gradlew :app:lint --dependency-verification=strict` to check all variants;
reports are named `lint-results-<variant>.html` in the same directory.

> [!IMPORTANT] 
> Check no new warning was introduced before releasing.

### SonarCloud analysis

The AdAway application source code is [analyzed by SonarCloud](https://sonarcloud.io/dashboard?id=org.adaway) to find bugs, code smells and compute technical debt.
While the overall score may be not perfect, each new release should not increase it.  

> [!IMPORTANT]
> Check no new bug nor debt was introduced before releasing.

## 2. Updating application version

Each version has its own number that follows the [Semantic Versioning](https://semver.org/) principle (starting from version 4).

> [!IMPORTANT]
> Update application version name (`appName`) and code (`appCode`) from the `gradle/libs.versions.toml` catalog file.

## 3. Updating the changelog

The AdAway project provides [a global changelog](CHANGELOG.md).

> [!IMPORTANT]
> Update the changelog to let users know what is inside each new version before releasing it.

## 4. Building release APK

Tagged GitHub releases build the `directRelease` variant with
`.github/workflows/fork-release-apk.yml`. The release artifact name is
`AdAway_<version>.apk`, where `<version>` is the tag without the leading `v`.
For example, tag `v13.5.0` produces `AdAway_13.5.0.apk`.

The workflow also generates `app/build/reports/sbom/adaway.cdx.json`,
SHA-256 checksum files for the APK, signed manifest, and SBOM,
signer-certificate verification, provenance attestations for all six uploaded
assets, and the SBOM predicate attestation. After the attestations are created,
the workflow re-runs the canonical artifact verifier with
`--verify-attestations` before creating the GitHub Release.

Required repository secrets:

| Secret | Purpose |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64-encoded release keystore |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Release key alias |
| `ANDROID_KEY_PASSWORD` | Release key password |
| `UPDATE_MANIFEST_PUBLIC_KEY_BASE64` | Public key embedded for signed update-manifest verification |
| `UPDATE_MANIFEST_PRIVATE_KEY_BASE64` | Base64-encoded PEM private key used to sign `manifest.json` |
| `ANDROID_RELEASE_CERT_SHA256` | Expected APK signing certificate SHA-256 digest |
| `RELEASE_TAG_PUBLIC_KEY_BASE64` | Base64-encoded public key used by `git verify-tag` for release tags |

The workflow embeds `ANDROID_RELEASE_CERT_SHA256` using the Gradle property
`releaseSigningCertificateSha256`. Local release builds must supply that property,
the four existing `signing*` properties, and `updateManifestPublicKeyBase64` through
protected Gradle configuration. Missing or malformed certificate pins fail the
release build; only `directRelease` enables the installer and pinned fork updater.
Never commit the keystore, passwords, or manifest private key. Changing the APK
signing identity does not allow an in-place update of an existing differently
signed installation; disclose the required backup/reinstall migration.

Debug builds always use the debug signing configuration, even when release
signing properties are supplied. Gradle rejects a debuggable build configured
with the release keystore and alias. Use a signed `directRelease` APK to verify
an in-place upgrade of a production-signed installation.

For local release builds, supply these properties through protected Gradle
configuration, such as `~/.gradle/gradle.properties`:

```properties
signingStoreLocation=/path/to/keystore.jks
signingStorePassword=your_store_password
signingKeyAlias=your_key_alias
signingKeyPassword=your_key_password
updateManifestPublicKeyBase64=base64_encoded_spki_public_key
releaseSigningCertificateSha256=trusted_release_certificate_sha256
```

Local release verification should run the same gates where possible:

```bash
./gradlew :app:assembleDirectRelease --dependency-verification=strict --no-daemon --stacktrace
./gradlew :app:generateSbom --dependency-verification=strict --no-daemon --stacktrace
```

## 5. Distributing release

Before sharing the any release, remember to test it.
Release variant apk does not behave like debug variant.
Same goes for real device versus emulator.

> [!IMPORTANT]
> Stable-release sign-off requires final tests with the release APK on a real
> device. A [bounded beta](#beta-releases) must explicitly disclose deferred
> physical-device verification.

Once tested, releases are posted on XDA development thread using the following template:
```
Hi all,

<welcoming message about the new version>

[U][SIZE="4"]Changelog:[/SIZE][/U]
[LIST]
[*] Item 1
[*] Item 2
[*] ...
[*] Item n
[/LIST]

[U][SIZE="4"]Thanks:[/SIZE][/U]

Special thanks to <contributors> for theirs contributions and <bug reporters> for theirs helpful bug reports.

[U][SIZE="4"]Download:[/SIZE][/U]

[URL="https://github.com/stevesolun/AdAway/releases/tag/v<version>"]AdAway <version> APK and checksums[/URL]
```

### Beta releases

Beta builds follow the signed direct-APK process below and are published as
GitHub pre-releases. Release notes must state the verified scope and remaining
limits; a bounded beta does not complete the ongoing exhaustive audit. Keep
observed suite results and per-file review evidence in the
[audit record](tasks/audit-2026-11-25/README.md).

### Keeping the Signed Update Feed Available

The stable updater fetches
`https://github.com/stevesolun/AdAway/releases/latest/download/manifest.json`.
The existing beta preference opts into the fork's published release list and may
select either a newer beta or stable manifest. The signed payload, channel,
store, APK hash, and installed signer checks remain mandatory.

Manifest validity remains limited to 14 days. The **Refresh signed update
manifest** workflow renews the latest stable and latest beta independently every
Tuesday at 06:17 UTC. It verifies the existing APK checksum, certificate, package,
version, and non-debuggable state, then re-signs and attests only `manifest.json`
and its checksum. It does not rebuild, re-sign, or replace the APK. Releases that
predate signed manifests are reported and skipped, not retroactively trusted.

Merge this workflow to the default branch and enable scheduled Actions before
relying on unattended refresh. Run it manually after the first signed release
to prove secrets and permissions; blank `tag` refreshes both channels, or specify
one published tag. Keep the same manifest keypair used by installed clients.
Retain mutable manifest assets; immutable release assets cannot be refreshed by
this workflow. Keep failure notifications enabled and verify a successful run
each week; retry manually before expiry after a failure. GitHub can delay
schedules and disables schedules in inactive public repositories after 60 days,
so the owner must re-enable them when necessary. See
[GitHub scheduled workflow requirements](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#schedule).
The consumer deliberately fails closed if refresh stops. A beta-only release does
not create a stable feed: stable remains unavailable until a signed stable release
is published under the configured identity.

### Stable releases

Fork release tags publish the direct APK through
[GitHub releases](https://github.com/stevesolun/AdAway/releases). Store
releases such as F-Droid are separate store/build-pipeline work and should use
the normal `release` variant, not the direct APK updater variant.
Merge release changes through a protected pull request and its required checks
before tagging the reviewed merge commit; do not bypass branch protections.
Preserve existing signed tags, including failed publication attempts. Use a new
version and signed tag for a corrected release.
Once ready, create and push a signed tag on this GitHub repository using
`vX.Y.Z` format (or `vX.Y.Zb` for pre-releases). Tags ending in `b` are
published as GitHub pre-releases and use the `beta` update-manifest channel;
all other release tags use the `stable` channel. The workflow imports
`RELEASE_TAG_PUBLIC_KEY_BASE64`, runs `git verify-tag`, creates the GitHub
release with fixed GPL boundary wording, disables generated release notes, and
uploads:

* `AdAway_<version>.apk`
* `AdAway_<version>.apk.sha256`
* `manifest.json`
* `manifest.json.sha256`
* `app/build/reports/sbom/adaway.cdx.json`
* `app/build/reports/sbom/adaway.cdx.json.sha256`

Android CI runs an offline check of the generated attestation arguments with
the installed GitHub CLI before tag time. To run that same check locally, use
the host prerequisites listed in the
[release-policy test](scripts/tests/test_release_artifact_identity.py):

```sh
python3 scripts/tests/test_release_artifact_identity.py \
  ReleaseArtifactIdentityTests.test_real_gh_accepts_generated_policy_before_reading_local_evidence
```

This check proves CLI option compatibility by reaching a missing local evidence
file; it does not verify a live attestation. The tagged workflow's
post-attestation verification remains required.

Before pushing a release tag locally, also run the following with
`UPDATE_MANIFEST_PRIVATE_KEY_BASE64` provided through the signing environment.
Do not put the private key on the command line.

```powershell
$Version = "<version>"
$Channel = "<stable-or-beta>"
$Apk = "app\build\outputs\apk\directRelease\AdAway_$Version.apk"
$Sbom = "app\build\reports\sbom\adaway.cdx.json"
$Manifest = "app\build\outputs\update\manifest.json"

./gradlew :app:assembleDirectRelease --dependency-verification=strict --no-daemon --stacktrace
./gradlew :app:generateSbom --dependency-verification=strict --no-daemon --stacktrace
Copy-Item app\build\outputs\apk\directRelease\app-directRelease.apk $Apk -Force
Get-FileHash $Apk -Algorithm SHA256 |
  ForEach-Object { "$($_.Hash.ToLowerInvariant())  $(Split-Path $Apk -Leaf)" } |
  Set-Content "$Apk.sha256"
Get-FileHash $Sbom -Algorithm SHA256 |
  ForEach-Object { "$($_.Hash.ToLowerInvariant())  $(Split-Path $Sbom -Leaf)" } |
  Set-Content "$Sbom.sha256"
.\scripts\generate-update-manifest.ps1 `
  --apk $Apk `
  --version $Version `
  --version-code "<versionCode>" `
  --cert-sha256 "<release-certificate-sha256>" `
  --apk-url "https://github.com/stevesolun/AdAway/releases/download/v$Version/$(Split-Path $Apk -Leaf)" `
  --public-key-base64 "$env:UPDATE_MANIFEST_PUBLIC_KEY_BASE64" `
  --out $Manifest `
  --channel $Channel `
  --store adaway
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\check-license-boundary.ps1 `
  -SourceMode GitTracked -StrictSourceArchive `
  -ApkPath $Apk `
  -SbomPath $Sbom `
  -StrictArtifacts `
  -ReportPath artifact-license-boundary-report.md
.\scripts\verify-release-artifacts.ps1 `
  --apk $Apk --apk-sha256 "$Apk.sha256" `
  --manifest $Manifest --manifest-sha256 "$Manifest.sha256" `
  --sbom $Sbom --sbom-sha256 "$Sbom.sha256" `
  --public-key-base64 "$env:UPDATE_MANIFEST_PUBLIC_KEY_BASE64" `
  --expected-version $Version --expected-channel $Channel --expected-store adaway `
  --expected-cert-sha256 "<release-certificate-sha256>" `
  --report local-unattested-verification.md
```

`generate-update-manifest.ps1` and `generate-update-manifest.sh` both delegate
to the same JDK-based manifest generator, so local Windows verification does not
require WSL, Bash, or OpenSSL. The release workflow still invokes the Bash
wrapper on GitHub-hosted Linux runners.

The local pre-attestation check above verifies real APK identity and signed metadata,
but reports artifact provenance as `not-verified`; it cannot satisfy readiness.
Release smoke is a post-publish check and requires all six published artifacts
and their GitHub attestations. Install JDK 21, PowerShell, GitHub CLI with read
access, and Android build-tools 36.0.0; set `ANDROID_HOME` or `ANDROID_SDK_ROOT`.
Supply a trusted release certificate pin and `UPDATE_MANIFEST_PUBLIC_KEY_BASE64`
independently of the downloaded files. From the repository root:

```powershell
$Version = "<version>"
$Tag = "v$Version"
$Bundle = "release-artifacts"
$Apk = "$Bundle\AdAway_$Version.apk"
New-Item -ItemType Directory -Force $Bundle | Out-Null
foreach ($Asset in @("AdAway_$Version.apk", "AdAway_$Version.apk.sha256",
    "manifest.json", "manifest.json.sha256", "adaway.cdx.json", "adaway.cdx.json.sha256")) {
  gh release download $Tag --repo stevesolun/AdAway --pattern $Asset --dir $Bundle
  if ($LASTEXITCODE -ne 0) { throw "Release asset download failed: $Asset" }
}
$RefreshArgs = @{}
# Only for renewed metadata, set BOTH pins to the exact refresh run identity:
# $RefreshArgs.MetadataSourceCommit = "<40-hex-refresh-workflow-commit>"
# $RefreshArgs.MetadataSourceRef = "refs/heads/<refresh-branch>"
.\scripts\run-release-smoke.ps1 @RefreshArgs `
  -ApkPath $Apk -ReleaseTag $Tag `
  -ExpectedCertSha256 "<trusted-release-certificate-sha256>" `
  -PublicKeyBase64 "$env:UPDATE_MANIFEST_PUBLIC_KEY_BASE64" `
  -VerifyOnly -ReportPath release-smoke\identity-only-report.md
# This installs/updates and launches the app on the explicitly selected physical device:
.\scripts\run-release-smoke.ps1 @RefreshArgs `
  -ApkPath $Apk -ReleaseTag $Tag `
  -ExpectedCertSha256 "<trusted-release-certificate-sha256>" `
  -PublicKeyBase64 "$env:UPDATE_MANIFEST_PUBLIC_KEY_BASE64" `
  -DeviceSerial "<physical-device-serial>" `
  -ReportPath release-smoke\release-smoke-report.md
```

`run-release-smoke.ps1 -VerifyOnly` verifies actual package/version/code/debug/signer
identity against authenticated metadata and checks all six attestations
without requiring a connected device. It is not an offline or identity-only security bypass;
the report's `identity-only` mode means device installation was not run. The full
`run-release-smoke.ps1` command refuses debuggable APKs and emulators,
installs the release APK on an attached physical device, launches `org.adaway`,
and fails if the process is not running after launch.

The same full device smoke can be run from the manual **Physical release smoke**
workflow (`.github/workflows/physical-release-smoke.yml`). Use a self-hosted
runner labeled `android-device` with PowerShell, GitHub CLI, `adb`, Android
build-tools 36.0.0, JDK 21, and one attached physical device, or provide the optional
`device_serial` input when several physical devices are attached. The workflow downloads
all six assets from the provided release tag and runs
`run-release-smoke.ps1` without `-VerifyOnly`. A successful run uploads the
`physical-release-smoke-report` artifact with the release tag, APK name,
APK SHA-256, signing certificate identity, physical device status, hashed
device serial, observed launch pid, `Artifact source commit/ref/workflow`, and
`Tooling source commit`. The artifact commit is the resolved release tag target
bound by the attestation, never the dispatch checkout's commit. Renewed metadata
requires the workflow inputs `metadata_source_commit` and `metadata_source_ref`;
its `refresh-update-manifest.yml` identity is separate from the APK/SBOM's
`fork-release-apk.yml` provenance. Missing or mismatched pins fail closed.

On Unix-like shells with PowerShell available, the boundary checker wrapper can
also be run directly:

```bash
bash ./scripts/check-license-boundary.sh -SourceMode GitTracked -StrictSourceArchive
```

The regular Android CI workflow uploads the source boundary report as
`license-boundary-report`. Tagged direct-APK releases upload
`release-license-boundary-reports`, including source and APK/SBOM artifact
boundary reports.

Use the tagged release artifact boundary report, not the regular CI source-only
report, when running `verify-release-readiness.ps1`. The final readiness check
expects all generated proof reports to describe the same source commit as the APK:
artifact/smoke `Artifact source commit` must equal UX/license `Source commit`.
`Tooling source commit` identifies the checkout containing the unchanged,
tracked Java verifier, not the directory from which it was invoked. A standalone
class or untracked or modified source reports `not-provided` instead of guessing.
The two tooling revisions may differ. The readiness check also
expects the generated `verify-release-artifacts` report with
`Checksum verification: passed`, `Manifest signature: passed`,
`Manifest payload: passed`, `APK identity: verified`, `Artifact provenance: verified`,
a checked `Expected certificate SHA-256`, and the
release tag inferred from the signed manifest APK URL; it also expects
`Strict artifacts: true` plus the same APK and SBOM artifact names from the
release artifact verification report.
The physical smoke report must be generated by `run-release-smoke.ps1` in
physical-device mode and include `Package`, `Signer certificate check: True`,
`Signer certificate SHA-256`, `Release tag`, `Artifact source commit`,
`Artifact source ref`, `Artifact source workflow`, `Tooling source commit`,
`Device serial SHA-256`, and `Launch pid observed`.
The UX sign-off report must be generated by `verify-ux-signoff.ps1` and include
a reviewer, review packet, `Source commit`, `Review packet source commit`,
`Review packet SHA-256`, checked item count, `Unchecked items: 0`, and
`Issues: 0`. The checked `ux-matrix-review.md` must carry the same source
commit as the verifier run; stale packets from another source revision fail.
Generate and review the packet using the
[UX matrix instructions](README.md#ux-matrix-review-packet). Preserve the generated
packet structure and complete every required checklist item; omitted or duplicate
sections, misplaced items, fenced examples, and HTML comments are rejected.
The same sign-off check can be run from the manual **Verify UX sign-off**
workflow (`.github/workflows/verify-ux-signoff.yml`). Provide
`review_packet_base64`, the base64-encoded checked `ux-matrix-review.md`, plus
the reviewer identity. Successful runs upload the `ux-signoff-report` artifact
with both `ux-signoff-report.md` and the checked `ux-matrix-review.md`.
The generated readiness report repeats release tag, APK, APK SHA-256, SBOM, and
source commit, plus the UX review packet hash, then records SHA-256 hashes for
the release artifact, physical smoke, UX sign-off, and license-boundary proof
reports it consumed.

The final aggregation can also be run in GitHub Actions from the manual
**Verify release readiness** workflow
(`.github/workflows/verify-release-readiness.yml`). Provide the run IDs that
uploaded `release-artifact-verification-report`,
`physical-release-smoke-report`, and `release-license-boundary-reports`, plus
`ux_signoff_run_id`, the run that uploaded `ux-signoff-report`. The workflow
downloads the proof artifacts, verifies that the checked review packet hash
matches the UX sign-off report, runs `verify-release-readiness.ps1`, and uploads
the final `release-readiness-report` artifact.

After the GitHub release is published, download the six uploaded assets to a
clean checkout and verify them as a single artifact set. With
`--verify-attestations`, the verifier checks GitHub attestations for the APK,
signed manifest, SBOM, and each `.sha256` checksum sidecar:

The same post-publish check can be run in GitHub Actions from the manual
**Verify release artifacts** workflow (`.github/workflows/verify-release-artifacts.yml`).
Provide the release tag and expected APK signing certificate SHA-256 digest;
the workflow downloads the six release assets, verifies manifest/signature and
checksum semantics and real APK identity, binds GitHub attestations to this
repository's exact tag/ref/commit/workflow, and
uploads a `release-artifact-verification-report` artifact.
For renewed metadata, supply both `metadata_source_commit` and `metadata_source_ref`
inputs (CLI: `--metadata-source-commit` and `--metadata-source-ref`). Only the
manifest pair may use that pinned refresh identity; APK/SBOM provenance stays
bound to the release tag. Old ambiguous `Source commit`-only reports cannot pass readiness.

The [canonical verifier](scripts/VerifyReleaseArtifacts.java) uses
`--cert-identity` as its sole signer selector to pin the exact workflow and ref;
do not combine it with `--signer-workflow`. It also requires the repository,
expected source ref, source and signer commits, SLSA v1 predicate, and
GitHub-hosted runners. The release tag target must remain unchanged throughout
verification.

Each checksum sidecar must contain exactly one nonblank record naming the
artifact's basename, without a directory prefix. The manifest envelope, signed
payload and SBOM must be complete JSON objects without duplicate keys or trailing
content. The SBOM must declare `bomFormat: "CycloneDX"` and a `components` array;
this is a structural check, not full CycloneDX schema validation. Unknown options,
repeated value-taking options and missing option values are rejected.

Choose a `--report` file separate from all six inputs. A directory or an alias of
an input file is rejected. After parsing the options and accepting the report
path, the verifier removes any previous report before checking the artifacts and
writes a new report only on success.

```powershell
$Version = "<version>"
$Channel = "<stable-or-beta>"
$Apk = "AdAway_$Version.apk"
.\scripts\verify-release-artifacts.ps1 `
  --apk $Apk `
  --apk-sha256 "$Apk.sha256" `
  --manifest manifest.json `
  --manifest-sha256 manifest.json.sha256 `
  --sbom adaway.cdx.json `
  --sbom-sha256 adaway.cdx.json.sha256 `
  --public-key-base64 "$env:UPDATE_MANIFEST_PUBLIC_KEY_BASE64" `
  --expected-version $Version `
  --expected-channel $Channel `
  --expected-store adaway `
  --expected-apk-url "https://github.com/stevesolun/AdAway/releases/download/v$Version/$Apk" `
  --expected-cert-sha256 "<release-certificate-sha256>" `
  --repo stevesolun/AdAway `
  --report verification-report.md `
  --verify-attestations
```

On Unix-like shells:

```bash
VERSION="<version>"
CHANNEL="<stable-or-beta>"
APK="AdAway_${VERSION}.apk"
bash ./scripts/verify-release-artifacts.sh \
  --apk "$APK" \
  --apk-sha256 "$APK.sha256" \
  --manifest manifest.json \
  --manifest-sha256 manifest.json.sha256 \
  --sbom adaway.cdx.json \
  --sbom-sha256 adaway.cdx.json.sha256 \
  --public-key-base64 "$UPDATE_MANIFEST_PUBLIC_KEY_BASE64" \
  --expected-version "$VERSION" \
  --expected-channel "$CHANNEL" \
  --expected-store adaway \
  --expected-apk-url "https://github.com/stevesolun/AdAway/releases/download/v$VERSION/$APK" \
  --expected-cert-sha256 "<release-certificate-sha256>" \
  --repo stevesolun/AdAway \
  --report verification-report.md \
  --verify-attestations
```

The signed update manifest may only point to `app.adaway.org` or to this fork's
GitHub APK release path:
`https://github.com/stevesolun/AdAway/releases/download/<tag>/<apk>.apk`.
Check the embedded payload before publishing or announcing a release.

Tagged releases are retained for durable provenance by the tag-triggered release
workflow; it does not automatically delete older release artifacts.
The manual `cleanup-releases.yml` workflow previews obsolete **empty**
pre-releases on the default branch. It retains all releases with any attached
asset (including an APK or manifest), stable releases, drafts, immutable
releases, and the latest published beta, even with `keep_latest=0`. The count
retains additional recent records. Only version tags matching `vX.Y.Zb`
are eligible. To remove eligible records, select **apply** on a separate run.
The workflow checks each release by numeric ID again before deletion.
It never deletes source tags. Do not publish to a release while removing it.

APK self-update is only for the AdAway-signed direct APK distribution. Store
builds such as F-Droid should rely on their store update mechanism rather than
the in-app APK installer path. Build store releases with the normal `release`
variant so the installer permission is absent from the merged manifest; build
only the AdAway-signed direct APK channel with `directRelease`.

Pushing a fork release tag publishes the GitHub direct APK only. F-Droid updates
through its own store/build pipeline; when that pipeline runs, logs are
available at `https://monitor.f-droid.org/builds/log/org.adaway/<versioncode>`.

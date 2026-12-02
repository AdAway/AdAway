# General URL filter and live browsing: signed 9b to corrected 10b

**Result:** With Dan Pollock as the sole enabled source, both signed builds
blocked the sampled ad hostname and loaded the ordinary HTTPS control while
protection was ON. The corrected update preserved the filter and beta setting,
**but did not preserve a running VPN**. One deliberate Home-switch tap restored it.

## Scope and identity

2026-11-28, times UTC+02:00. Fresh private Android 14 Google APIs ARM64 AVD
`GeneralUrl9bP5694`, explicit port 5694. New writable data, cold boot, no
snapshots, UID 2000 shell, SELinux enforcing. No phone or parent AVD was
targeted. No root, app database edits, APK build/signing, or Gradle.

| APK | SHA-256 |
| --- | --- |
| Delivered 13.5.9b, version code 130509: host file and installed base APK | `1a3a5aed1b81022da9b2d691a9c9f94683fbafc25424194fcec3f4f44d7834c6` |
| Withdrawn 10b: host file checked only; never copied to guest or installed | `4d8e3aca3302afda244230957a3e402728334691fae5a087a87b7187cc2e47eb` |
| Corrected 13.5.10b, version code 130510: host file, guest installer file and installed base APK | `469f08e1d1e7710c6e0e58088196692931cf66088a31ce62cf1ff225d4481c0f` |

9b and corrected 10b both verified with APK signature schemes v2 and v3.
Both reported one signer, certificate SHA-256
`9bf3a40102638ed9271f4dea6225a2d66e5d2c5f3e5204cc125376288f7f9595`.

## 13.5.9b

**Filter isolation.** Accepted Android's VPN consent. In Sources, added a
custom HTTPS source via the form and disabled the Ads category. Two HaGeZi
Multi LIGHT paths (`main/hosts/light.txt`, then `main/domains/light.txt`)
showed HTTP 404 and zero imported hosts. Neither was used for browsing or DNS
signoff. Edited that same source in the UI to **Dan Pollock Hosts**,
`https://someonewhocares.org/hosts/zero/hosts`, and applied. Reopened the
editor to verify the exact URL and Block format. Sources showed the only
custom row checked, **13k hosts**, **12 skipped**, and **Protection changes
applied**. AdAway Official, Peter Lowe's Ad Servers and StevenBlack Unified
were each unchecked. Home read **1 up-to-date source**, **13.1k** blocked.
These are rounded UI counts, not a hash or exact count of the publisher's file.

**Normal Android resolver.** One `ping -c 1 -W 1` per host per state, no
explicit DNS server and no HTTP visit to either test domain. Read the name
lookup, not ICMP timing. The ordinary control returned different valid
addresses; equality of those addresses was not the test.

| Home / Android VPN | ad.doubleclick.net | example.org |
| --- | --- | --- |
| ON, 03:38:05, type 1 / org.adaway | `unknown host` (exit 2) | `104.20.26.136` (exit 0) |
| OFF, 03:38:59, type -1 | `142.250.75.38` (exit 0) | `172.66.157.237` (exit 0) |

**Ordinary HTTPS, protection ON.** One Chrome navigation per URL. Signed out;
no reload, challenge interaction, or cookie-banner interaction. Both Chrome UI
reads included **Connection is secure**; screenshots independently show the
address bar and rendered page.

| Requested URL | Browser page title | Visible evidence |
| --- | --- | --- |
| `https://en.wikipedia.org/wiki/Haifa` | Haifa - Wikipedia | 03:38:31: Haifa article heading and introductory text below Wikipedia's own app promotion. |
| `https://www.weizmann.ac.il/pages/` | Weizmann Institute of Science | 03:38:42: institute masthead and cookie notice; address bar displayed `weizmann.ac.il/pages/`. |

Restored protection ON and enabled **Include beta releases** as a retention
marker; reopened preferences to read it back. At 03:39:42, just before the
update, Home read **Protection active**, VPN type 1 / org.adaway, one
up-to-date source, 13.1k blocked. Package appId 10192; first install and last
update both 03:34:25.

## Corrected 13.5.10b

Opened the corrected file from Files on the same guest, allowed Files to
install apps through Android Settings, then tapped the system installer's
**Update** and **Open**. No uninstall, data clear or intervening install.
Android reported `org.adaway`, `13.5.10b` / `130510`, unchanged appId 10192
and first-install time 03:34:25; last-update time advanced to 03:40:00.
The installed SHA-256 was read **before Open** and matched the corrected file.

| Check | Corrected 10b observation |
| --- | --- |
| VPN at replacement and first Open | Type -1 at 03:40:06 before Open. At 03:40:13, Home switch OFF, **Protection off**, type -1. The package-name field still said org.adaway; it did not indicate a running VPN. |
| Source and beta retention | Sources and editor: same Dan Pollock HTTPS URL, Block selected, sole source enabled, 13k badge, 12 skipped, all three defaults unchecked. **Include beta releases** still checked before restart. |
| One deliberate restart | One Home-switch tap; 03:40:52: **Protection active**, type 1 / org.adaway, one up-to-date source, 13.1k blocked. No re-subscription, re-apply, or second VPN-consent prompt needed. |
| Normal resolver after restart | `ad.doubleclick.net`: `ping: unknown host ad.doubleclick.net` (exit 2). `example.org`: `104.20.26.136` (exit 0). |
| Ordinary HTTPS after restart | Entered the same `https://en.wikipedia.org/wiki/Haifa` URL in a **new normal Chrome tab**, not the existing Wikipedia tab. At 03:41:26: **Haifa - Wikipedia**, Haifa article heading, expected address bar, **Connection is secure** and type 1 / org.adaway. No reload, cache clear, or second Weizmann visit. |

## Limits and evidence

The ON/OFF comparison demonstrates a resolver difference for the sampled
name with one enabled list; it does not establish a DNS response code, list-wide
accuracy, visible ad removal, or cosmetic filtering. The two pages establish
rendering in this guest, not an HTTP status, an uncached origin fetch, or site-wide
compatibility. No physical handset, root mode, or other browsing matrix tested.

Local raw evidence: `app/build/reports/audit-2026-11-25/general-url-9b/`
(ignored). See `apk.json`, `device.json`, the `08c` source and editor XML/PNG
pairs, `09c-on.json`, `13-off.json`, `10-wikipedia` and `11-weizmann`
UI captures, `15-beta-preferences-retained.xml`, and `16-before-update.json`.
For the successor: `17-apk.json`, `20-update-prompt.xml`, `21-installed.json`,
`22-first-home-read.json`, the `23-retained` source/editor captures,
`24-retained-preferences.xml`, `25-restart.json`, `25-successor-on.json`, and
the `26-successor-wikipedia` new-tab and rendered-page captures.

**Cleanup verified:** only the owned emulator was stopped. Its process group
exited, its targeted ADB serial was absent, neither 5694 nor 5695 had a
listener, and its entire private AVD/scratch tree was removed (`cleanup.json`).

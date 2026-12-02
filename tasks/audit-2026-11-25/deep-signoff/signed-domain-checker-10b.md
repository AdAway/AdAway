# Signed Domain Checker: 13.5.8b to 13.5.10b

**PASS on emulator-5674 (Android 11 / API 30).** With **Dan Pollock Hosts**
as the only enabled list, the corrected signed 10b named that list for the
matched domain. The control had no matching rule. Both results agreed with
the ordinary Android resolver while VPN protection was active.

| More > Domain Checker > Check | Displayed result | Android resolver |
| --- | --- | --- |
| [ad.doubleclick.net](../../../app/build/reports/audit-2026-11-25/signed-domain-checker-10b-5674/10b-check-match.png) | **Blocked**; under **BLOCKED BY:**, **Filter source: Dan Pollock Hosts** | `ping: unknown host ad.doubleclick.net` (exit 2) |
| [example.org](../../../app/build/reports/audit-2026-11-25/signed-domain-checker-10b-5674/10b-check-control.png) | **Unknown**; **This domain is not in any blocked list**. No source label. | Resolved to `172.66.157.237` (exit 0) |

One `ping -c 1 -W 1` per name, no explicit DNS server. Only name resolution
was assessed, not ICMP timing or web access. No checker rule was changed.

**Setup and upgrade.** On fresh public 8b, selected VPN Mode and accepted
Android's consent. In Sources, added **Dan Pollock Hosts** at
`https://someonewhocares.org/hosts/zero/hosts`, disabled all three Ads
defaults, and applied. Custom showed **1 of 1 enabled** and **13k hosts**;
Home showed **Protection active** and **1 up-to-date source**.

Opened the corrected APK in Android Files, accepted the system installer's
update prompt, and tapped **Open** after installation. Installed APK SHA-256:

- 8b: `41ef4318bc5b77d87ea95005c4effaef46c4c7feceef58149c58d7ded6240fec`
- 10b: `469f08e1d1e7710c6e0e58088196692931cf66088a31ce62cf1ff225d4481c0f` (matches the corrected local APK).

First-install time remained **2026-11-28 03:49:24** and app UID **10171**
was unchanged; last-update time advanced to **03:52:46** (device time).
10b first opened with **Protection off**. Switched it on in Home before
either check. Returned the guest to Home with **Protection active** and
**1 up-to-date source**. [5674 receipts](../../../app/build/reports/audit-2026-11-25/signed-domain-checker-10b-5674/).

**Earlier attempt, emulator-5672:** last UI observation was 8b Sources:
all defaults off, Custom **1 of 1 enabled**, **13k hosts**, **Protection
changes applied.** The parent confirmed host exit 134 with renderer errors.
No upgrade or 10b verdict on that guest. [Separate 5672 receipts](../../../app/build/reports/audit-2026-11-25/signed-domain-checker-10b-5672/).

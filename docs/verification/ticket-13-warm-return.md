# Ticket 13 — Dashboard and Invoices warm returns

Base `f43077f`, candidate `2f51ec1d6c595a6546509658ec7d9f6b9fd5f47b`.
Hosted `:core:model:test testDebugUnitTest` on 2026-12-21:

- [9b54694 failed](https://github.com/pragyancreates/shoppi-android/actions/runs/50840857950):
  the original refresh dropped ready counts during a suspended read.
- [ff67f17 failed](https://github.com/pragyancreates/shoppi-android/actions/runs/50842151541):
  content was absent after one scheduler frame. The revised test checks the
  first committed composition and separately checks settled semantics.
- [2f51ec1 passed](https://github.com/pragyancreates/shoppi-android/actions/runs/50843617199):
  both loading labels during unresolved access, content on the first composition
  after disposal with a retained account, retained then refreshed counts, and no
  new insight clock read on unchanged dismissal unions. Room and scope tests
  cover inactive, deleted, wrong-user, changed-role and wrong-company cases.

Web `d722949cc40852b50b463e843f49600ef3fd2cfd`, `src/hooks/useDismissedInsights.ts`:
preserve user/company/kind scoping and additive dismissals. Android observes
the active account and first live company together for the unlocked shell so
revocation or reassignment invalidates retained access. A mismatch locks the
session; after two retries an observer failure leaves the tabs unavailable
until shell recreation. This stricter company check prevents a moved user
from inheriting the previous company's data. Feature loading, shimmer and
navigation motion code are unchanged.

Post-merge [JVM passed at a8e7a5d](https://github.com/pragyancreates/shoppi-android/actions/runs/50845145954).

## Physical follow-up, 2026-12-21

Samsung J810G, API 29, 720×1480, 280 dpi, 60 Hz. Transition/window scales
1.0; animator setting unset. Fresh APK pair per build, control first, J2 then J3,
CompilationMode.None, two discarded round trips before each of five samples.
Synthetic BASELINE 2026-12-21: 2,000 items, 50,000 movements, 500 orders,
empty invoices. Four guarded one-test AndroidJUnitRunner successes, 20 measured
returns with content checks. Runner inactive afterward. Direct instrumentation
logs and AndroidX trace paths are in [phone-ticket13](phone-ticket13/);
no JUnit XML or archived Perfetto files. Earlier gfxinfo attempts excluded:
the device retained only two rows and supplied no usable windows.

Matched experimental builds (target / runner SHA-256):

- [7834e43](https://github.com/pragyancreates/shoppi-android/actions/runs/50853292102)
  on `f43077f`: `29c867e321346ddcee3725ec6f2cfdf6cb87a3b1d04f747ff7d535667e9544b7` /
  `58b164903e2ed1c68fce475a50e56aab2579d7aa8d2345e9a1028dcc48e082a4`.
- [8149476](https://github.com/pragyancreates/shoppi-android/actions/runs/50853280078)
  on `a8e7a5d`: `0a920fba7429e472bf9ac64121125dd0710442841848eedca73450efdf4ff6cd` /
  `3fce9aa4291e28e2d511b12b69a79adbeeaf7c6ec0ac72ae7586fe2f39ea07ef`.

[Hosted analysis](https://github.com/pragyancreates/shoppi-android/actions/runs/50857491791)
at `e3fd29a`: match measured taps to ACTION_DOWN by coordinate and time.
Pool FrameMetrics TOTAL_DURATION by intended vsync in [down, down + 600 ms).
Read at 1.1 s; no increase in dropped callbacks across measured samples.
Frames completing later can be missed. The 16.67 ms threshold is a 60 Hz
reference, not a measured Android deadline. All durations in ms.

| Return | p50 / p90 / p95 / p99 | Above 16.67 | Automation-inclusive median (range) |
|---|---|---|---|
| Dashboard before | 8.61 / 44.54 / 58.68 / 370.97 | 17/123 | 926 (848–967) |
| Dashboard after | 8.93 / 10.74 / 50.53 / 385.64 | 12/129 | 868 (852–1088) |
| Invoices before | 10.17 / 31.55 / 50.99 / 86.14 | 20/135 | 746 (697–781) |
| Invoices after | 10.64 / 27.13 / 44.68 / 108.23 | 23/130 | 812 (782–863) |

Both p95s improved, both p99s worsened. Whole-iteration AndroidX CPU p95
also rose (Dashboard 102.96 → 195.39; Invoices 35.74 → 41.56).
H1 remains inconclusive: no CPU attribution, SQL, GC or heap measurements.
The gate test verifies loading semantics; no pixel-level motion comparison.
This phone alone cannot establish performance across Android 8+ devices.

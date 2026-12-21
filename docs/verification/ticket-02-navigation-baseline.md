# Ticket 02 — Dashboard and Invoice navigation baseline

**Disposition: incomplete; no performance baseline accepted.** This report
records the independently attempted pinned journeys and why they cannot be
accepted. Ticket closure and any gate decision remain with the controller.

## Revision and environment

- Pinned investigation: `ticket/02-navigation`, based on
  `integration/02-navigation` at `65d80d58edc57f7bc1f3c9ba2b11226565ca7226`.
- Pinned Android target: `350404318cc911be3d1e1008f37f55a0ddaa62e5`,
  SHA-256 `9bd0b600764fe2ddc69fee9edc371d02233c42708a819dd654f8076f891b4619`.
- Pinned benchmark runner: same Android revision as target; host scripts
  `1e8e53c1fb336a61249d637930ed26661c161969`. Runner APK
  SHA-256 `19843cfc03d53ddacea886c71683965bffe737677170c059f3c94b89838e8f10`.
  The matching APKs came from hosted run
  [50730894264](https://github.com/pragyancreates/shoppi-android/actions/runs/50730894264).
  Both installed APKs were checked by the existing guarded runner before each
  attempt; no install or replacement was performed.
- Device: authorized Samsung SM-J810G, serial `5db0e007`, Android 10 / API 29,
  build `QP1A.190711.020.J810GDDU6CWH2`, 3,626,844 kB reported RAM,
  720×1480 at density 280. Battery was full and reported 23.5 °C.
- Active mode was 60.000004 Hz; a 120 Hz system vote does not describe the
  active mode. Brightness setting was 2; animator/transition/window scale queries
  returned `null`, so 1.0 is not evidenced. Font scale was 1.1 and secure
  night-mode setting returned `2`; theme interpretation was not independently
  confirmed. These conditions do not match the complete protocol.
- Fixture requested by the navigation runner: synthetic `BASELINE`, 2,000
  items / 50,000 movements / 500 orders; zero invoices. Compilation mode was
  `None`; the runner requests exactly five measured iterations.

## Journey outcomes

| Journey / attempt | Result | Evidence and limits |
|---|---|---|
| Dashboard endpoint selector diagnostic | Passed twice | Standalone setup reached the selectors. Neither pass measured J1. |
| J2 warm Invoice → Dashboard | Failed twice | `warmInvoiceToDashboardFrames` stopped in setup at the 45 s Dashboard endpoint deadline. |
| J3 warm Dashboard → Invoice | Failed three times | `warmDashboardToInvoiceFrames` stopped at the same setup deadline before measurement. |
| J1 cold → populated Dashboard | Not run | No guarded invocation for this exact J1 endpoint is exposed by the pinned host runner. The available cold Dashboard/Invoice round-trip is not equivalent: it traces tab navigation and its Dashboard readiness contract is not the J1 endpoint. |
| J4 ten Dashboard ↔ Invoice round trips | Not run | No ten-cycle J4 method is exposed by the pinned runner. The available round-trip benchmark measures one pair, not ten. |

The first attempted run used artifacts from host run `50732230914`; its APK
hashes did not match the already installed pinned pair. The guard refused before
instrumentation. That refusal is not a device test. The exact pinned artifact
was then used for all attempts above.

Each executed instrumentation command was bounded (900 s for frame methods,
180 s for the selector diagnostic). Raw console logs remain local under the
ignored `benchmark/build/device-test-logs/` directory and are not included in
this commit. The runner returned terminal `INSTRUMENTATION_CODE: -1`; the
frame attempts contain a JUnit failure, not a pass. After the last attempt,
`dumpsys activity processes` showed no active instrumentation. No frame JSON,
trace-derived distribution, heap/PSS series, or per-cycle metric is claimed.

## API 29 reset and successor

On December 21 the 12:06 J2 attempt logged fixture readiness at 12:07:00.759,
then AndroidX logged `Clearing ART profiles` and `Reinstalling` at 12:07:01.697.
MainActivity launched at 12:07:12.689. No login-field checkpoint followed.
The standalone diagnostic reached both fields at 12:10:23. The owner authorized
a separate successor. `895694d` seeds once inside unmeasured setup after the
ART reset and restores Dashboard when a preceding J3 ended on Invoices.

### J2 diagnostic only — `895694dd823541242b83179e8ef5eed8cca69df5`

[JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/50745200455)
passed. [Performance verification](https://github.com/pragyancreates/shoppi-android/actions/runs/50745158224)
built the APKs and passed the analyzer but failed a guard source check that
looked for Kotlin constants in PowerShell. After the old pair failed signature
compatibility, both synthetic packages were removed while idle. Fresh install
verified target `768efac4676d8434a1c510152f84c79cb135874912d6033560a1f5b654da19ad`
and runner `1cce152c4d65f18841c7b1e51afac311ca2ee7b95b7a7fcc3152c062ff364232`.

Samsung API 29, BASELINE, anchor 2026-12-21, `CompilationMode.None()`, two
unmeasured primes per iteration. Login and five measured returns completed.
The raw runner log `20261221-122313-945-2972-fa3f9507.log` ends `OK (1 test)`,
but the host rejected AndroidX status-2 metadata. This run also predates the
Needs Attention/PO readiness marker. Exclude it from baseline comparisons.

| Iteration | CPU frames | Automation-inclusive observation (ms) |
|---|---:|---:|
| 1 | 13 | 946 |
| 2 | 17 | 871 |
| 3 | 18 | 865 |
| 4 | 18 | 865 |
| 5 | 19 | 864 |

AndroidX pooled CPU duration p50/p90/p95/p99: 8.156/32.316/153.134/244.712 ms.
No frame-overrun metric on API 29. The JSON and five traces were pulled to
`%TEMP%\opencode\ticket02-j2-895694d` before replacing the build.

## Successor `03322071257e18680841e9f7ec1daa157dd8a053` — Samsung CPU diagnostics

[Hosted APK, analyzer and guard checks](https://github.com/pragyancreates/shoppi-android/actions/runs/50747086928)
and [JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/50747099651)
passed. A different CI signer required removing the previous synthetic pair
while idle. Fresh install verified target `1b90f8948b14700442eff6bfd2dbdbd3475deef8ed58422c219a7a3fb34324c6`
and runner `14ecfbca8068f135c9e77ed5a5da2a5c24133a99472e8561e6451d55ad3410a2`.
Same Samsung, night mode on, thermal status 0, full battery (23.7 °C prior
to installation), 2026-12-21 anchor. No display settings changed. Compilation
None, two discarded primes before each of five iterations. Dashboard checks
now require Ready metrics, Needs Attention and PO counts plus visible text.
Invoice checks use the empty state or newest `BINV-1000` with title and action.

| Journey / fixture | Frames per run | CPU p50 / p90 / p95 / p99 (ms) | Automation-inclusive observations (ms) |
|---|---|---|---|
| J1 BASELINE | 1275, 1280, 1292, 1268, 1284 | 6.721 / 11.332 / 17.027 / 30.354 | 26724, 26997, 27054, 26599, 26891 |
| J2 BASELINE | 11, 21, 23, 24, 22 | 8.738 / 41.826 / 63.421 / 210.760 | 1193, 900, 889, 885, 887 |
| J3 POPULATED | 22, 19, 23, 22, 24 | 10.252 / 28.379 / 35.752 / 119.102 | 824, 811, 855, 816, 800 |
| J4 BASELINE | 490, 528, 529, 535, 526 | 8.930 / 27.546 / 45.361 / 176.609 | [Per-leg checkpoints](navigation-0332207/J4-final.log) |
| J2 MOVEMENTS_ISOLATION | 12, 22, 21, 22, 22 | 8.970 / 38.136 / 91.667 / 212.491 | 1215, 965, 964, 867, 884 |

[Raw AndroidX runs](navigation-0332207/) are separated by method and fixture.
J4 `d0e0493d` includes ten complete round trips per run, including five seconds
of idle time and a meminfo query after each cycle. CPU frames cover the full
iteration, not individual cycles. Java Heap here is the meminfo category,
not a count of live objects. Without GC correlation H4 remains open.

| Run | Java Heap KiB, cycle 1 → 10 | Total PSS KiB, cycle 1 → 10 |
|---|---|---|
| 1 | 41700 → 42140 | 114317 → 117460 |
| 2 | 20960 → 42168 | 93527 → 120289 |
| 3 | 46420 → 42340 | 128921 → 124027 |
| 4 | 46492 → 42680 | 128376 → 120940 |
| 5 | 21020 → 26544 | 95786 → 108080 |

J2 `961fbe4f` used 200 items / 50,000 movements. J2 `6b93361a` with
2,000 items / 2,000 movements stopped at the busy-SKU guard: all movements
are openings, leaving zero sales. No samples accepted for that cell on this SHA.
Both isolation tiers use single-line orders, unlike BASELINE's document mix.

J1 includes cold launch and automated sign-in. Warm observer clocks stop at
first observed content; collection includes outgoing-label disappearance.
No time was subtracted. AndroidX pools CPU frames within each cell only.
API 29 supplied no frame-overrun share. These are endpoint-bounded windows;
they do not establish first-frame spinner absence or isolate the first 600 ms.
Local guard log suffixes: J1 `92680237`, J2 `634fb35b`, J3 `74734bee`.

## J2 isolation reruns — `415c66ec4019d776783e21399c8ec4668bd9f6b0`

[Performance verification](https://github.com/pragyancreates/shoppi-android/actions/runs/50752959817)
and [JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/50752971574)
passed. The hosted analyzer checked the preceding `0332207` data. After an
idle check, the new CI signer required a fresh synthetic pair install:
target `ba3a79add2ecab57bae3657d8b3204a943f22e3260176af7315cc0a1233e2880`,
runner `4e6ed51b5e1551144fd3b7965af87de242a67c7fb7e5549897411d1d0986f823`.
Same Samsung, anchor, compilation and primes. Both guarded runs finished;
the device was idle afterward. AndroidX CPU results only, separate from `0332207`.

| Items / movements | Frames per run | CPU p50 / p90 / p95 / p99 (ms) | Automation-inclusive observations (ms) |
|---|---|---|---|
| [2000 / 2000](J2-items-415c66e.json) | 21, 23, 24, 25, 20 | 9.112 / 34.082 / 48.580 / 205.761 | 1618, 1075, 1050, 971, 1044 |
| [200 / 50000](J2-movements-415c66e.json) | 12, 21, 22, 21, 22 | 8.289 / 42.352 / 95.101 / 226.485 | 1225, 870, 864, 869, 867 |

These two rows use AndroidX interpolated percentiles. Keep them separate
from the CLI's nearest-rank summaries. Guard logs `b7eb57f8` and `bc1bf780`.
The movement-heavy run had a higher
CPU p95 but a lower median. Both counts changed and run order was fixed;
this comparison cannot identify a cause. H1–H7 remain open.

## Reconciled history and remaining verification

The [hosted JVM run](https://github.com/pragyancreates/shoppi-android/actions/runs/50779612842)
passed for `9ec61f6a0f8c3bc171759cb07bd3d84385ed59af`. The next commit
`d29b35d` changes the phone policy only. Neither revision produced the
measurements above. Retain the original APK revisions for comparisons.

The successor covers J1–J4, both J2 isolation cells and 50 settled J4
heap observations. It adds two primes and Dashboard readiness checks.
The pinned gaps below describe the original attempts only. For successor
follow-up, collect matched empty/populated directions, per-cycle GC and
frame attribution, and [J7 controls](ticket-03-search-baseline.md).
These physical checks are **deferred — pending device availability**.
Overrun requires a supporting device (API 31+); keep that series separate.
Step 2 and the provisional budgets remain open.

## Pinned acceptance gaps and follow-up

- The pinned frame attempts are setup failures; therefore no per-run frame
  values, pooled p50/p90/p95/p99, overrun share, latency, or cycle-1→10 heap
  evidence exists. Exactly five iterations requested by code is not evidence
  that five samples completed.
- The pinned directional setup uses one discarded two-transition prime per
  measured iteration. That does not establish the protocol's two discarded
  warm-up cycles. It must be corrected or explicitly dispositioned before a
  result can satisfy the ticket.
- No baseline-arm alternation, full light/dark matrix, or verified 60 Hz /
  animation-scale-1.0 condition was collected.
- H1–H7 remain **open**: these runs generated no accepted trace/counter evidence
  to promote or falsify the hypotheses. Their existing status remains
  suspected/open. Discriminators: H1 Room/dispatcher overlap with transitions;
  H2 RenderThread cost with idle CPU; H3 Compose measure time across isolated
  fixtures with J7 permission off; H4 cycle 1–10 heap/PSS and GC pauses;
  H5 shell recompositions per badge update; H6 J5 IME layout passes; H7 matched
  compilation-mode traversals.
- [Provisional targets](../Plans/Guidelines/targets.md): initial display under
  1 s, sign-in to usable Dashboard under 2 s, median warm return under 200 ms,
  under 5% positive overruns, flat retained heap, about one page read per load,
  zero crashes, ANRs or data loss. Revisit after tickets 02 and 03.
- Empty, populated, item-isolation and movement-isolation fixture comparisons,
  PO-count/Needs Attention whole-screen readiness, instrumentation counters,
  and low-end/tablet comparisons remain outstanding. The `BASELINE` fixture
  here has zero invoices, so the J3 endpoint is the verified empty state only.
- No product UI, behavior, or motion was changed. This is a measurement/report
  update only; no local PC tests or APK builds were run.

The tracked acceptance checklist in ticket 02 remains unchecked. Do not infer
baseline acceptance or close the shared Step 2 gate from the selector diagnostic
or these failed setup attempts.

## Resumed Samsung measurements · 2026-12-21

Fresh synthetic pair from [hosted build](https://github.com/pragyancreates/shoppi-android/actions/runs/50782395508)
`bdd5632233e9ee9996a4273e101a65dccac1a99e`, guarded by host `b57b6fa`.
Target SHA-256 `97be04fa56de0f07fdcad4d9594e9bf206a0a45dc5b9abd7029d1c31df708e75`,
runner `5d707cc9844326deec45aab9d78948f459ca1826f477c4a5774987ea45145a80`.
SM-J810G API 29, USB power, night mode setting on, 95% battery at preflight,
24.1–24.5 °C after the directional runs, thermal status 0 afterward.
Window and transition scales 1.0; animator setting unset. Anchor 2026-12-21,
CompilationMode.None, two discarded primes per iteration. Successor evidence
only. [Raw AndroidX frames and observation logs](phone-bdd5632/), in run order:

| Journey / invoice fixture | CPU p50 / p90 / p95 / p99 ms | Tap to observed content ms (includes automation) |
|---|---|---|
| J2 BASELINE (empty) | 8.670 / 41.515 / 80.777 / 220.988 | 887,880,871,877,861 |
| J2 POPULATED | 9.217 / 45.140 / 106.449 / 254.676 | 985,877,882,868,863 |
| J3 POPULATED | 10.082 / 28.251 / 36.521 / 124.329 | 789,884,788,802,822 |
| J3 BASELINE (empty) | 9.615 / 28.653 / 49.964 / 75.630 | 924,769,732,785,720 |

Both directions reached the fixture-specific content endpoint and waited for
outgoing content to disappear. Populated CPU p95 rose in J2 and fell in J3.
These fixed-order samples cannot isolate a cause. No overrun metric on API 29.

J4 BASELINE: [five iterations](phone-bdd5632/J4-on.json), CPU ms
8.901 / 26.535 / 46.042 / 170.985. [All 50 settled samples](phone-bdd5632/J4-on.log)
use 5000 ms. Cycle 1 → 10 Java heap KiB: 37048 → 42716, 46308 → 42468,
46320 → 44268, 38324 → 26772, 46340 → 29108. [ART events](phone-bdd5632/J4-on-gc.log)
include an explicit collection at 19:31:42.343 immediately before the final
19:31:42.584 sample. Heap movement alone cannot establish retention. Whole-run
frames include settling. Per-cycle attribution remains open; five raw traces
retained locally under `benchmark/build/resume-traces02` to avoid publishing
system-wide device traces.

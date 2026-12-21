# Current status — 2026-12-20 (governing summary)

> **Historical archive — not execution guidance.** Verbatim extraction; source
> line numbers are historical archive coordinates, not an execution order.
> Step labels (§0, "Step N", "above"/"below") are historical labels resolved in
> [audit-traceability.md](../Guidelines/audit-traceability.md); quote numbers with
> the conditions and caveats in [historical-results.md](../Guidelines/historical-results.md).
> [Index](README.md).
>
> **Outdated results:** the broken-`bce2594` / no-accepted-baseline / Steps-open
> framing is the 2026-12-20 state; Step 1's successor, later ticket 01
> verification and `bb21b29` supply neither the open baseline nor integration of
> these branches.

## Current status — 2026-12-20 (supersedes §0 snapshot, Step 6 status and §5 device row where contradictory)

- **Build is broken at `bce2594`.** CI run 50576645756 attempt 2 failed all
  jobs on a compilation error (`categoryNames`, `AnalyticsViewModel.kt:601`);
  attempt 1 is now read (§0 dated update) and failed identically in all
  three jobs. **Nothing at `bce2594` may be called
  verified.** Gate for all verification claims: a green successor SHA with
  **all jobs** (JVM test, expressive-screenshots, benchmark-apks) concluded
  success, plus the runner Python tests
  (`scripts/tests/test_run_device_tests.py`) run and recorded at that SHA.
  This is Step 1 — it precedes every "verified" in §4.
- **Successor evidence (2026-12-20):** successor
  `d959caca8ba9e9cfe1b9bae7e010413ceff386a9` — run
  [50584325823](https://github.com/pragyancreates/shoppi-android/actions/runs/50584325823)
  concluded success in **all three jobs** (JVM test, expressive-screenshots,
  benchmark-apks), and the runner Python tests
  (`scripts/tests/test_run_device_tests.py`) passed **12/12 in 112.817s**
  with unchanged HEAD and inputs. With attempt 1 now recorded (§0 — the
  same compile failure), Step 1's acceptance is fully evidenced and the
  step is marked **Done-proven**; B01/B02 are ticked per-bullet in
  [01-baseline.md](../Performance/01-baseline.md) (the physical-smoke item
  on historical `8867c47`/`3ab235b` evidence, not at this successor).
  `bce2594` itself remains unverified.
- **Benchmark commit (2026-12-20):** commit
  `5944018b83d2201244ce20422a3b8bd6b8c9e7e0` — run
  [50586075368](https://github.com/pragyancreates/shoppi-android/actions/runs/50586075368)
  concluded success with **all three jobs passed** (test,
  expressive-screenshots, benchmark-apks). Device execution then ran
  through [device.md](../../audit/performance-2026-12-20/device.md) addenda
  3–9 with **no green device gate and no accepted baseline**: pair
  hashes verified (uninstall-first install) and BASELINE seed green,
  but the warm iter-1 diagnostic exceeded its 420s bound and **aborted
  at 730.2s** (`INSTRUMENTATION_ABORTED`); the reported-restart
  preflight found uptime 14h22m (no reboot had occurred, orphan
  trace-processor persisted) and stopped; post-verified-reboot, the
  trace-free script first refused pre-tap (`FOREGROUND_UNKNOWN`, API 36
  host-dump limitation), then — updated — completed **exactly one
  visit + one return per tier** (BASELINE/POPULATED), observer-only and
  first-dump-dominated; the addendum 7 warm-nav gfxinfo instrumentation
  diagnostic then **failed at 817.1s host elapsed** (816.287s internal;
  dashboard settled content not observed within 45,000ms on the return
  leg — no checkpoints, frame metrics, or reset validity), and
  addenda 8–9's host-only guarded `gfxinfo` bursts completed exit 0 as
  **four separate aggregates, not pooled** — POPULATED run1 (addendum 8):
  2,120 frames, 1 platform-janky, 16/19/22/42ms; POPULATED run2 (addendum 9):
  2,106 frames, 1 janky, 15/19/21/40ms; BASELINE run1: 2,100 frames,
  1 janky, 16/20/23/32ms; BASELINE run2: 2,082 frames, 1 janky,
  15/19/21/31ms (guard/pacing overhead inside each window, transitions
  inside each window unverified, refresh not locked, **no per-leg
  verification or latency**). Iter-5 sets and J1–J7 remain uncollected;
  Steps 2 and 6 remain open. Paired ND1 evidence was then reviewed
  offline (device.md addendum 10): matched v4 builds/hashes under the
  host v3 judge, smoke1/2 excluded (unknown input origin), smoke3
  PASS (prime legs only), empty BASELINE run4 PASS independently
  reproduced from its capture log, POPULATED run5 REJECT (missing/late
  outgoing disposals); secondary `dashboard_four_tracked` corrected to
  8/10 measured (9/11 including prime), primary `dashboard_metrics`
  unchanged — still no accepted baseline and no gate closure.
  Optimized-v4 addendum 11 (empty smoke7/full8 PASS with independent
  review: four-tracked corrected to 4/10 measured, device/host gap
  clocks kept separate, attribution issue remains; populated smoke9
  PASS prime-only, full10 guard-abort REJECT) likewise closes no gate.
  Populated frozen-v5 full runs 12/17 (optimized) vs 14/15
  (baseline) all strict PASS with pooled medians differing by
  0–2 ms and order reversed — no consistent speedup and no gate
  closure (device.md addendum 12). That populated comparison is
  accepted as reviewed evidence; the overall baseline gate remains
  incomplete.
- **Device:** the synthetic 20-tap warm-switch series on the pinned pair
  (§0 dated update, §2) is protocol proof only. The current-phone baseline
  (Step 2 macrobenchmark J1–J7 sets at a pinned HEAD successor) is **not yet
  collected** — device.md addenda 3–9 diagnostics (730s abort; trace-free
  one visit/return per tier; addendum 7 instrumentation failed at
  817.1s host; addenda 8–9 four guarded windows recorded separately —
  POPULATED run1 2,120 frames / 1 janky, POPULATED run2 2,106 / 1,
  BASELINE run1 2,100 / 1, BASELINE run2 2,082 / 1, transitions inside
  each window unverified, no per-leg verification or latency) accepted
  no baseline and satisfy no set. Steps 2 and 6 remain open. The paired
  ND1 runs reviewed offline in addendum 10 (smoke3 PASS prime-only;
  empty run4 PASS reproduced; populated run5 REJECT) likewise accept
  no baseline and satisfy no set.
  Physical low-end phone and physical tablet are **release
  gates** (Steps 34–35) — separate from the current-phone baseline, never
  pooled with it. An emulator/constrained proxy may be used for diagnostics
  and must be labelled `proxy — non-gate`; it never substitutes for physical
  gate evidence.
- **Worktree:** pre-existing dirty hunks in `WorkloadBenchmark.kt` (and, at
  last read, `AnalyticsViewModel.kt`) are protected — no step overwrites,
  rebases, or claims them; Step 2.1 dispositions each hunk explicitly.
- Everything in §0 and §2 below is retained chronology. Where it contradicts
  this block, this block governs.


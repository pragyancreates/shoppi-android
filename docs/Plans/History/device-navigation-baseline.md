# Device — navigation baseline diagnostics (synthetic taps, addenda 3–9)

> **Historical archive — not execution guidance.** Verbatim extraction; source
> line numbers are historical archive coordinates, not an execution order.
> Step labels (§0, §2, "Step N", "above"/"below") are historical labels resolved
> in [audit-traceability.md](../Guidelines/audit-traceability.md); quote numbers
> with the conditions and caveats in [historical-results.md](../Guidelines/historical-results.md).
> [Index](README.md).
>
> **Outdated results:** every entry ends with no green device gate and no
> accepted baseline; the aborts, refusals and four separately recorded guarded
> windows are diagnostic only. Later ticket 01 verification passed
> selector-reachability gates only — no baseline follows from it.

Dated update — device synthetic taps (2026-12-20 follow-up addendum in
[device.md](../../audit/performance-2026-12-20/device.md), later than the
blocked first attempt above; the blocked attempt remains the record for the
launch-to-gate window): using the already-installed pinned pair (no installs,
no `pm clear`), the existing `BenchmarkHarnessSmokeTest#seedFixture` seeded
the synthetic BASELINE fixture (anchor 2026-12-19; `OK (1 test)`, internal
2.923 s), a synthetic local login reached the shell, and **20 alternating
Dashboard ↔ "Invoice" taps** were executed (~1.3 s host-paced, adb overhead
included, same pid, 3 s tail). Aggregate `gfxinfo` for reset→20 switches+tail:
2,070 frames, 1 platform-janky (0.05%), p50/p90/p95/p99 = 14/18/19/27 ms,
max non-zero bucket 53 ms; bracketing TOTAL PSS 206,726 → 207,738 KiB
(+0.5%, flat within point-sample variance). **Caveats (load-bearing):**
(1) *Launch vs warm* — this is a warm tab-switch series after settle on
Dashboard, not a cold launch; the earlier 191-frame launch-to-gate counters
are a different window and must not be conflated with it.
(2) *`gfxinfo` limits* — the aggregate window cannot measure tap-to-content
latency (no per-switch attribution or framestats timestamps; inter-tap dwell
rendering is included; histogram buckets are estimates; the legacy jank
counter was not captured and refresh rate was not measured), and frame-time
counters alone cannot exclude perceived stalls (spinner/skeleton flash,
stale content behind rendered frames). The 0.05% figure therefore does
**not** promote or falsify navigation hypotheses H1–H3. (3) *Pinned build,
not HEAD* — installed target `10cbf3dc…` is the `7b6e5b4` batch; equivalence
to `bce2594` is argued only for this journey via the scoped
`7b6e5b4..HEAD` diff (only `AnalyticsTransforms.kt`/`SupplierMetrics.kt`
changed, zero dashboard/invoices callers). It is not a HEAD-built APK
measurement, the benchmark sandbox is not production, and the fixture is
synthetic. Step 2's macrobenchmark J1–J7 sets remain required.

Dated update — device addenda 3–6 executed, no accepted baseline
(2026-12-20; [device.md](../../audit/performance-2026-12-20/device.md)
addenda 3–6, later than the provisional-attempt update above): at
`5944018b83d2201244ce20422a3b8bd6b8c9e7e0` the CI pair was installed
(uninstall-first; on-device SHA-256s match the CI fingerprints) and the
BASELINE seed gate passed. The warm BASELINE iter-1 diagnostic (D6)
then exceeded its 420s host bound and **aborted at 730.2s** host
elapsed (`INSTRUMENTATION_ABORTED: System has crashed`); the
single-iteration frame stats emitted in the status stream
(frameCount 65) are diagnostic-failure evidence only — the trace file
could not be listed or pulled (`Transport endpoint is not connected`)
and no `ShoppiBenchmark` checkpoints were recoverable from logcat
tails. Post-abort state held an orphaned on-device
`trace_processor_shell` and an inaccessible media path, cause not
established. Addendum 4's reported-restart preflight found uptime
**14h22m** (≈51,754s; load ~15–18) — the phone had **not** rebooted,
the orphan persisted at the same pid, and the run stopped with no
corrective action. After a verified reboot (addendum 5), post-boot
load decayed from 55.65 (1-min at uptime 1 min) to the ~14 plateau and
was recorded alongside timings (thermal 0 throughout); the trace-free
script then **refused pre-tap** with exit 2 `FOREGROUND_UNKNOWN` — on
API 36 `dumpsys window windows` exposes no `mCurrentFocus` line for it
to parse (`dumpsys input` FocusedWindows does identify the window) —
no tap fired and POPULATED was not attempted that pass. Addendum 6's
updated script (foreground via `dumpsys input` FocusedWindows)
completed exit 0 in both tiers with **exactly one first visit and one
warm return per tier** (BASELINE tap-to-observed 2,703/3,125ms;
POPULATED 2,734/3,109ms; single run per tier). Every poll phase
satisfied on its first UI dump, so intervals are dominated by single
~2.3–3.0s dump durations — coarse observer quanta, not settle
latencies (overhead reported, never subtracted; tap dispatch 109–155ms
is host adb time). No frames, traces, or precise latencies were
obtained. **No green device gate and no accepted baseline** result
from any of this; iter-5 warm/cold runs and the J1–J7 sets were not
executed or collected.

Dated update — device addenda 7–9 executed, no accepted baseline
(2026-12-20; [device.md](../../audit/performance-2026-12-20/device.md)
addenda 7–9, later than the addenda 3–6 update above, which is
retained): addendum 7 replaced only the `com.shoppi.benchmark`
runner (CI target at `5944018…` preserved; on-device target
`bfb171d4…859d2` verified against the offline CI fingerprint in
addendum 3), POPULATED seed gate green, then the
`benchmarkWarmNavTrips=1` instrumentation diagnostic exceeded its
300s bound and **failed at 816.287s internal / 817.1s host elapsed**
(`Tests run: 1, Failures: 1`, `IllegalStateException`: dashboard
settled content — count+trend+greeting+label — not observed within
45,000ms on the return leg). No `ShoppiBenchmark` checkpoints were
recoverable, the trip summary/reset verification was never reached,
no frame metrics were emitted, and reset validity was **not
established**; the later-settled Dashboard does not retroactively
validate it. No 10-trip runs and no BASELINE tier switch were
executed. Addendum 8 then ran one bounded host-only guarded
`gfxinfo` burst on the already-staged POPULATED Dashboard (exit 0,
overall 42,609ms; no instrumentation retry): one aggregate window =
reset → 20 alternating taps (Invoice, Dashboard ×10) → 3,000ms
tail, totalling **2,120 frames, 1 platform-janky (0.0472% computed;
0.05% declared), p50/p90/p95/p99 = 16/19/22/42ms**. Overhead inside
the window is reported, never subtracted: pacing sleep total
15,541ms (scheduled 1,200ms interval; per-tap delay 250–312ms),
window-tap guard total 5,438ms (max 312ms; `guardAgeAtTapMs` 0
every tap), tap dispatch total 2,201ms, reset 79ms, summary read
109ms; 60 device reads and 0 UI dumps inside the window, all 26
guards passed (7,112ms total), 6 outside-window dumps totalling
14,186ms. Transitions inside the window are **not verified** — a
guard proves exact benchmark `MainActivity` foreground/idle/
lock-indicator-free immediately before each tap, not which tab was
showing — so this is not 20 verified transitions and yields **no
per-leg verification or per-switch latency/frame attribution**;
only the primed screens before the window and the final Dashboard
after the summary were snapshot-verified, the histogram was not
parsed, and the run was single aggregate/single run/single device,
POPULATED only. **No green device gate and no accepted baseline**
from addenda 7–9; Steps 2 and 6 remain open and iter-5/J1–J7 sets
remain uncollected.

Addendum 9 (2026-12-20; same [device.md](../../audit/performance-2026-12-20/device.md)
guarded script, 20 alternating taps Invoice/Dashboard ×10 at a 1,200ms
scheduled interval, 3,000ms tail; prime legs and final Dashboard
snapshot-verified on every run; 26 guards/run all passed,
`guardAgeAtTapMs` 0 on every window tap, 60 device reads and 0 UI dumps
inside each window) completed POPULATED run2 — staged Dashboard still
foreground, no launch — then, after idle re-verify, an authorized
`pm clear` of only `com.shoppi.app.benchmark`, BASELINE seed
(`OK (1 test)`, 5.801s internal; 2,000 items / 50,000 movements /
500 orders, zero invoices), launch and synthetic sandbox login (a
Password Manager sheet overlay during login sat entirely outside every
measured window), then BASELINE run1 and run2. The four guarded windows
are recorded **per run, separately, not pooled** (each window itself
pools both directions, dwell, guard/pacing/dispatch and tail;
declared janky 0.05% on every run; overhead reported, never subtracted):

| Guarded window | Frames | Janky (platform) | p50/p90/p95/p99 (ms) | Overall (ms) |
|---|---:|---:|---|---:|
| POPULATED run1 (addendum 8) | 2,120 | 1 (0.0472%) | 16/19/22/42 | 42,609 |
| POPULATED run2 (addendum 9) | 2,106 | 1 (0.0475%) | 15/19/21/40 | 42,516 |
| BASELINE run1 (addendum 9) | 2,100 | 1 (0.0476%) | 16/20/23/32 | 43,562 |
| BASELINE run2 (addendum 9) | 2,082 | 1 (0.0480%) | 15/19/21/31 | 43,656 |

Per-run overhead inside the window: pacing sleep total 15,541ms
(POPULATED run1) / 15,571ms (POPULATED run2) / 15,341ms (BASELINE run1)
/ 15,359ms (BASELINE run2); window-guard total 5,438ms max 312ms /
5,424ms max 329ms / 5,579ms max 297ms / 5,676ms max 313ms; tap dispatch
total 2,201ms / 2,188ms / 2,312ms / 2,182ms; reset+summary read
79+109ms / 93+94ms / 78+109ms / 94+125ms; schedule delay 250–312ms /
244–332ms / 244–297ms / 228–313ms; 6 outside-window dumps totalling
14,186ms / 14,047ms / 15,063ms / 15,203ms. Repeat frame totals differ
by 14 (POPULATED run1→run2) and 18 (BASELINE run1→run2); no significance
claim is made from two runs per tier. **Limitations (addenda 8–9):**
transitions inside each window are **not verified** — a guard proves
exact benchmark `MainActivity` foreground/idle/lock-indicator-free
immediately before each tap, not which tab was showing — so no window
is 20 verified transitions and there is **no per-leg verification or
per-switch latency/frame attribution**; histograms not parsed
(percentiles are platform summary values as emitted); active refresh
was not locked during the bursts (settings forbidden — only the idle
addendum-9 preflight sample is recorded: 1080×2400 @ 440 dpi, 60 Hz
active, 120 Hz peak setting/supported, no refresh inference from jank);
load plateau ~14 (1-min) persisted (post-seed spike 22.75 settled),
thermal 0 throughout, battery 75% USB-powered at preflight/close-out;
BASELINE seeds zero invoices vs POPULATED 1,000 (empty-list vs populated
first-row rendering is inherent to the tiers); guard/pacing overhead
inside the window (~5.4–5.7s guard time/run) makes these guarded
aggregates not strictly comparable to the earlier unguarded manual
series except as disclosed aggregates. The authorized clear destroyed
the prior POPULATED sandbox by design of the addendum-9 sequence;
sandbox left BASELINE-seeded and logged in on the ready Dashboard, no
orphan left. **Open gates:** still **no green device gate and no
accepted baseline**; iter-5 sets and J1–J7 remain uncollected; Steps 2
and 6 remain open and satisfy no set.


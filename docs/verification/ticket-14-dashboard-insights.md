# Ticket 14 — Dashboard insight refresh

Base `58e931b`, implementation `5e9b5ad`. Web `d722949cc40852b50b463e843f49600ef3fd2cfd`:
`src/routes/app.dashboard.tsx`, `DashboardReorderSection.tsx` and
`DashboardAnomalySection.tsx`. Keep engine inputs, sort, visibility, top six
and top three, dismissal scope and permission gates. No screen layout,
spacing, animation, golden or engine changes.

## Mechanism and limits

Dashboard retains the last published cards on pause. Equal source emissions
and an unchanged role are ignored. After a covered source change the three
observers stop. Resume reads external dismissals and waits for all three
fresh results (or errors) before computing. This trades re-reading the
sources on a dirty return for avoiding repeated background reads and mixed
old/new inputs. It does not provide a cross-table database transaction.
Writes arriving after resume can trigger further refreshes. Cancellation
is cooperative. The existing 30-day filter also tracks time boundaries for
the next return; elapsed windows and backward clock changes invalidate cards.

Stock metrics and attention now come from one `observeLiveByCompany` stream.
Both fail and retry together, consistent with the web dashboard's common
items error. Other sections retain independent retries. Analytics still
needs the separate all-items universe including archived names. The
subscription count is a fixture assertion and source inspection, not a SQL trace.

## Hosted verification

- [1769ca3](https://github.com/pragyancreates/shoppi-android/actions/runs/50858269141):
  cancelled by the next dispatch; no confirmed failing run.
- [633a22a](https://github.com/pragyancreates/shoppi-android/actions/runs/50859092857):
  initial JVM/Robolectric pass before the source barrier and expiry changes.
- [b3bba27](https://github.com/pragyancreates/shoppi-android/actions/runs/50859005229):
  analyzer only; APK build skipped by branch filter. Excluded.
- [5cc542e](https://github.com/pragyancreates/shoppi-android/actions/runs/50859965032):
  `5e9b5ad` plus a workflow-only JUnit XML check. DashboardStockTest 1,
  DashboardViewModelTest 32, ReorderEngineTest 13 and AnomalyEngineTest 18
  passed with zero skips, failures or errors. Includes PF01/PF02 card order,
  caps and counts, expiry without writes, and starts counted immediately
  before `analyzeAllItems`: 0 unchanged, 0 while covered, 1 on return after
  multiple changes. These are deterministic JVM journeys.
- [5e9b5ad](https://github.com/pragyancreates/shoppi-android/actions/runs/50860285950):
  full `:core:model:test testDebugUnitTest` passed on the ticket branch.

## Samsung comparison

SM-J810G API 29, 3,626,844 KiB MemTotal, 720×1480 at 280 dpi, 60 Hz,
font 1.1, night setting 2, window/transition 1.0, animator unset. Battery
25.1 °C after control J4; thermal throttling unmeasured. AndroidJUnitRunner,
`CompilationMode.None`, synthetic BASELINE anchored 2026-12-21 (2,000 items,
50,000 movements, 500 orders, empty invoices). Control first. Two warmups
per iteration, five iterations each. Separate probe branches with identical
FrameMetrics instrumentation; only Dashboard changes differ in app sources.

Control [8149476](https://github.com/pragyancreates/shoppi-android/actions/runs/50853280078),
equivalent app sources to `58e931b` before probes. Target / runner SHA-256:
`0a920fba7429e472bf9ac64121125dd0710442841848eedca73450efdf4ff6cd` /
`3fce9aa4291e28e2d511b12b69a79adbeeaf7c6ec0ac72ae7586fe2f39ea07ef`.

Candidate [27cee0a](https://github.com/pragyancreates/shoppi-android/actions/runs/50859790530)
on `5e9b5ad`, target / runner SHA-256:
`bcb432ea7c744f402e400d3746c92a42e5c6ded2002fb986ae72ed3b3e75c95b` /
`7c520a9ca79cdec87aa5b6b312ae136e99e599a4420e8c8788d1b925fd6ea435`.
The first Windows simulated ADB busy-device check timed out at 3 s; the failed
job passed on rerun. APKs came from the successful first build. Reinstalled
control, then removed both benchmark packages for the differently signed
candidate. Verified installed hashes. Candidate post-J4 battery 24.5 °C.

Four guarded one-test passes; instrumentation idle afterward.
[Transcripts, trace paths and measurements](phone-ticket14/) and
[hosted analysis at 9b35142](https://github.com/pragyancreates/shoppi-android/actions/runs/50864688208).
Trace files were not archived. J2 matches measured taps by x and time to
ACTION_DOWN, pooling FrameMetrics TOTAL_DURATION for intended vsync in
the next 600 ms. Read at 1.1 s, with no dropped callback increments;
late completions can be missed. The 60 Hz reference is not a deadline.

| J2 | p50 / p90 / p95 / p99 ms | >16.67 ms | Automation-inclusive content median (range) ms |
|---|---|---|---|
| Control | 9.01 / 11.10 / 42.48 / 355.11 | 11/129 | 886 (854–994) |
| Candidate | 9.11 / 19.87 / 51.78 / 220.58 | 17/129 | 996 (849–1037) |

J4: five sets of ten Dashboard–Invoices round trips per build. `dumpsys
meminfo` after 5 seconds each cycle. Cycle 10 minus cycle 1 in KiB:

| Build | Java heap (median) | PSS (median) |
|---|---|---|
| Control | +14376, -7344, +9140, -6804, +11024 (+9140) | +18958, -6290, +16075, -6040, +11908 (+11908) |
| Candidate | -264, +15908, -5048, -10616, -10248 (-5048) | +3509, +20731, -5762, -14260, -11952 (-5762) |

No consistent candidate heap growth across the five runs. One large positive
delta remains. No controlled GC or retained-object census, so flat retained
heap is unconfirmed. J2 p99 improved but p95, over-budget share and median
observer time worsened. No speedup claim. No screenshot comparison, tablet
or other device tier tested.

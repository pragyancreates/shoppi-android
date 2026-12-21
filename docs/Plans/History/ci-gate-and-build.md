# CI gate, build failure and green successor

> **Historical archive — not execution guidance.** Verbatim extraction; source
> line numbers are historical archive coordinates, not an execution order.
> Step labels (§0, "Step N", "above"/"below") are historical labels resolved in
> [audit-traceability.md](../Guidelines/audit-traceability.md); quote numbers with
> the conditions and caveats in [historical-results.md](../Guidelines/historical-results.md).
> [Index](README.md).
>
> **Outdated results:** the §0 template has blank fields. Both `bce2594`
> attempts failed on the same `categoryNames` compile error, superseded by
> `d959cac` / run 50584325823 and `5944018` / run 50586075368 (CI green, device
> leg inconclusive). Later ticket 01 verification and `bb21b29` are not
> retroactively results of these runs.

## 0. Latest CI / device update — fill at execution start

> The executor updates this block before Step 1 and never overwrites the dated
> snapshot beneath it. No conclusion below may be quoted as verified until the
> exact-SHA run/log is linked.

- Latest update: __________ (date, executor, SHA)
- JVM workflow (`.github/workflows/jvm-tests.yml`): __________ (run URL, conclusion)
- Engine comparison (`.github/workflows/engine-comparison.yml`): __________
- Device (serial, APK SHA-256, fixture/anchor): __________

> **Superseded in part by Current status above** (green-successor gate, device
> baseline state). Retained as chronology; do not assign work from this
> snapshot where it contradicts Current status.

Snapshot at consolidation (2026-12-20, read-only `gh` query, no run triggered):
JVM run **50576645756** at `bce2594` = `completed/failure` (test,
expressive-screenshots and benchmark-apks jobs all failed; cause **not**
recorded here — fetch `--log-failed` in Step 1 before trusting or fixing).
Engine-comparison run **50576645754** at `bce2594` = `completed/success`
(its cancellation numbers are not yet transcribed into any ledger; retrieve
from the run artifact, do not invent them). Device: the only installed target
on the reserved phone at device-audit time was the pinned `7b6e5b4` benchmark
batch (SHA-256 `10cbf3dce8…`), **not** HEAD `bce2594`, and it sat on the
sign-in gate — tab switching was blocked, not measured ([device audit](../../audit/performance-2026-12-20/device.md)).

Dated update — CI attempt 2 (2026-12-20, later than the snapshot above; the
snapshot sentences above are retained as the earlier record): run
**50576645756 attempt 2** also concluded `failure` in all three jobs. The
failure is a **compilation failure**: unresolved reference `categoryNames`
at `AnalyticsViewModel.kt:601` (confirmed in the attempt-2 `--log-failed`
output across the test, screenshot and benchmark-apks jobs). This explains
attempt 2 only; it does not retrospectively explain attempt 1, whose log
must still be read in Step 1. A local modification to
`AnalyticsViewModel.kt` was present in the worktree at this update's read
time — it is **not** evidence of a fix (uncommitted, unrun here) and Step 1
stays open until a corrected exact-SHA run concludes success.

Dated update — Step 1 successor (2026-12-20, later than the attempt-2
update above; the attempt-2 record is retained): successor
`d959caca8ba9e9cfe1b9bae7e010413ceff386a9`, run
[50584325823](https://github.com/pragyancreates/shoppi-android/actions/runs/50584325823),
concluded success in **all three jobs** (test, expressive-screenshots and
benchmark-apks). The runner Python tests
(`scripts/tests/test_run_device_tests.py`) passed **12/12 in 112.817s**
with unchanged HEAD and inputs. This records Step 1's green-successor +
Python-test gate; attempt 1 is read in the dated attempt-1 update below
(identical failure), and `bce2594` itself remains broken/unverified.

Dated update — benchmark commit submitted only (2026-12-20): commit
`5944018b83d2201244ce20422a3b8bd6b8c9e7e0`, run
[50586075368](https://github.com/pragyancreates/shoppi-android/actions/runs/50586075368),
is recorded as **submitted only**. Device verification is outstanding —
this run is not evidence of a green conclusion, a collected baseline, or
any Step 2 set.

Dated update — benchmark commit run passed, provisional device attempt
inconclusive (2026-12-20, later than the submitted-only update above,
which is retained as chronology and superseded by Current status):
commit `5944018b83d2201244ce20422a3b8bd6b8c9e7e0`, run
[50586075368](https://github.com/pragyancreates/shoppi-android/actions/runs/50586075368),
concluded success with **all three jobs passed** (test,
expressive-screenshots, benchmark-apks). Provisional device status:
installed pair hashes verified, BASELINE fixture seed OK (1 test),
warm one iteration exceeded 420s test-start only, inconclusive.
**No navigation baseline accepted** — this provisional attempt is not
a collected baseline, satisfies no Step 2 set, and promotes or
falsifies no navigation hypothesis.

Dated update — CI attempt 1 read (2026-12-20, bounded read-only `gh`;
later than every update above, retained chronology stands): run
**50576645756 attempt 1** failed all three jobs, and its filtered
`--log-failed` output shows the **identical root cause as attempt 2** —
not a distinct failure. In each job the compiler reports
`e: …/feature/analytics/…/AnalyticsViewModel.kt:601:29 Unresolved
reference 'categoryNames'`, followed by `FAILURE: Build failed with an
exception` / `Execution failed for task …` and exit code 1:
benchmark-apks (job 156060419480, 4m58s, failed step “Build benchmark
and Insights test APKs”, 03:43:28Z, `:feature:analytics:compileReleaseKotlin`);
expressive-screenshots (job 156060419726, 4m2s, “Verify reviewed
expressive screenshots”, 03:41:39Z, `:feature:analytics:compileDebugKotlin`);
test (job 156060419762, 4m17s, “Run model and Android debug JVM suites”,
03:41:28Z, `:feature:analytics:compileDebugKotlin`). Attempt 1 is
therefore explained by the same compilation failure confirmed for
attempt 2 above; no separate attempt-1 cause exists in the failed-job
logs.


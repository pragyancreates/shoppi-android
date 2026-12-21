# Baseline and verification reliability

Read [platform evidence](../../audit/m0-m23/platform.md) and [PERF-8](../../audit/m0-m23/performance.md). Record results in `docs/verification/audit-baseline.md`. Instrumentation changes must preserve the app behavior being measured.

Use [tickets 01–03](../../../.scratch/master-plan/map.md#01-03-baselines) for measurement work and the [handoff template](../README.md#handoff-template) for results.

## B01 · Make the runner safe to use

- [x] Inspect scripts/run-device-tests.ps1, test-workflow.md and the existing timeout, install and cleanup paths.
- [x] Use a fake adb/Gradle harness first. Bound build, install, execution and cleanup. Detect active instrumentation before work. Return busy or timeout with logs, preserve active tests and restore original power settings. Keep documented exit codes consistent.
- [x] Verify already-busy, hung install, timeout and exception paths without touching a phone. Show that retries cannot overlap active instrumentation.

> Evidence (2026-12-20): landed rewrite `57fc836` plus child-isolation fix
> `6ae0883` (runner and fake suite unchanged `6ae0883..HEAD`); fake suite
> `scripts/tests/test_run_device_tests.py` passed 12/12 at successor
> `d959caca8ba9e9cfe1b9bae7e010413ceff386a9` in 112.817s (unchanged HEAD
> and inputs; [run history](../History/README.md)) and at `8867c47` in 112.743s
> ([audit-baseline.md](../../verification/audit-baseline.md)). The named
> fake-harness tests cover already-busy (exit 2), hung build/install and
> timeout (exit 3, retries blocked at exit 2), cleanup timeout, exception
> after power mutation with both settings restored, and power-setting
> preservation; asserted exit codes 0/1/2/3/4 match
> [test-workflow.md](../../verification/test-workflow.md). The inspection
> bullets are credited on this landed-work evidence only — no separate
> inspection log exists.

## B02 · Prove test identity and result

- [x] Inspect the runner’s target package, APK selection, hashes and output matching.
- [x] Install both target and test APKs when distinct. Record versions and digests. Require successful terminal completion and a positive test count. Keep fresh installs for gates.
- [x] Verify fake transcripts for zero, truncated, mixed success/failure, real one-test and stale-target cases, then a focused physical-device smoke.

> Evidence (2026-12-20): same suite and run records as B01. The
> fresh-install test asserts both-APK install (`install --user` ×2),
> versionCode/versionName + SHA-256 recording and installed-identical
> verification, terminal `INSTRUMENTATION_CODE: -1` and a positive count;
> the bad-transcript test rejects zero, truncated, mixed
> success/failure, crashed, wrong-terminal and late-failure transcripts
> and replays the real one-test transcript unmodified; a stale target is
> refused on both fresh and no-reinstall paths. Physical smoke is
> credited on the historical record only — revised-runner validation on
> target `8867c47` (runner `3ab235b`) logged exit 0 with `OK (1 test)`
> ([audit-baseline.md](../../verification/audit-baseline.md), “Revised
> runner validation”), and the 2026-12-20 `seedFixture` run also logged
> `OK (1 test)` on the pinned pair ([device history](../History/README.md)). No physical smoke
> at successor `d959caca8ba9e9cfe1b9bae7e010413ceff386a9` is claimed.

## B03 · Establish a working benchmark build

- [ ] Inspect app benchmark and debug manifests, benchmark/build.gradle.kts, BaselineProfileGenerator and the M21 harness report.
- [ ] Check the merged benchmark artifact for profiling support, keep release unaffected, and isolate previous hangs with bounded startup, catalog and invoice journeys. Document device, build type, compilation and trace collection.
- [ ] Verify a repeatable minified run with real frames and a visible target. Record any unresolved harness failure. Do not claim profile generation without an artifact.

## B04 · Capture before measurements

- [ ] Inspect BenchAppDriver and existing eight-item seed. Keep the small smoke.
- [ ] Add deterministic disposable fixtures with 2,000 items, 50,000 movements including a busy SKU, 500 orders and 1/20/100-page documents. Exercise cold start, dashboard, search, 20 pages, editor typing/save, Insights, CSV, preview, scanner and background sync.
- [ ] Verify at least five comparable measured iterations per selected journey where feasible. Record individual runs, p50/p95 frame time, overrun, slow frames, latency, heap, GC and query counts. Record RAM, refresh rate, API, thermal conditions and motion settings. Flag missing low-memory hardware.

**Exit** — save fixture identifiers and trace locations. Reuse the same conditions after UI10 and PF10. A tablet density override measures layout only.

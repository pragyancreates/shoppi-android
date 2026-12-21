# Shoppi Android performance audit and optimization plan

**Historical review · 19 December 2026** · [Current ticket tracker](../../../.scratch/master-plan/map.md)

This review proposed PF00 first because the large synthetic store exposed a fatal allocation failure. Its priorities, device conditions and open statuses describe that review date. Use the tracker for current work and the [shared rules](../Guidelines/README.md) for verification.

[Plan index](../README.md) · [Existing PF01–PF10 specifications](02-runtime.md) · [Historical audit](../../audit/m0-m23/performance.md) · [Raw evidence index](../../verification/audit-baseline.md) · [Design handoff](../../verification/phase-22-audit-design.md)

## Scope and evidence quality

Reviewed Android `codex/expressive-integration` at `aee8a93053bc13a47130eb751f091a1b41295bc8`. Inventory and pattern scan covered 403 tracked main-source Kotlin files across all 20 Gradle modules. Followed selected hot paths through UI, state, engines, repositories and queries. The inventory is wider than the manual review. No fresh device run, live Supabase query, heap capture or production change was part of this audit. Existing local edits to `WorkloadBenchmark.kt` are separate, unvalidated harness work. Pin their APK hash before future comparisons.

**Observed** means a recording or system log exists. **Source** means the mechanism exists in the integrated code, with its runtime contribution still unknown. **Probe** means measure before scheduling a change. The only device measurements below are from **pre-design** `8867c47`. They cannot establish a redesign regression or quantify the integrated app's latency.

### What the phone actually showed

iQOO I2302, API 36, synthetic BASELINE dated 2026-12-19, 2,000 items, 50,000 movements, 500 orders. Local paths below start at `benchmark/build/device-test-logs/20261219-`. Retain logs locally. Never commit raw dumps, customer data or credentials.

| Journey and evidence | Result | Interpretation |
|---|---|---|
| Insights, `214118/exits.log` and `215101/crash.log` | 10 s input ANR in one run. Another exhausted a 268,435,456-byte heap on Main while allocating text spans. | P0. The failing allocation does not identify the largest retained object. No usable latency. |
| Dashboard, `212718/exits.log` | Focus loss timed out at 15 s during repeated cold launches. | P0. Reproduce with Home and rapid return. The 20 s setup pause in the passing run can conceal this failure. |
| Dashboard, `213115/artifacts-baseline-dashboard/` | Five runs, 794 ms median initial display. Launch through populated dashboard took 6,371 ms median including automation. 210/657 frames over deadline (31.96%), p95 overrun 45.53 ms. | First display and usable content need separate markers. Do not attribute the entire interval to login or hashing. |
| Exact search, `213719/artifacts-baseline-search/` | Five runs, 4,557 ms median scripted latency. 115/279 frames over deadline (41.22%), p95 overrun 21.42 ms, p99 807.51 ms. | P1. Inspect the longest frames individually. Polling, keyboard, debounce, database and rendering costs are mixed. |
| Paging, `213719`, `215012`, `215234` | Item 90, stale row, then item 356. No verified item 401 within the deadline. | Automation and data loading are confounded. No paging throughput claim. |
| Invoice, scanner and document previews, `214238`, `214453`, `214837`, `215234` | Missed field, frozen test process, missing RenderThread slices and a disconnect during the 100-page case. | Neither a device pass nor proof of product failure. Real PDF geometry is a separate QA04 gate. |

Recounted positive frame overruns from the two AndroidX JSON files. Percentiles pool frames across five iterations, using inclusive interpolation. Keep per-run values too. The sample is one phone and one fixture. Slow-frame percentage here means positive frame overrun, not a fixed 16 ms cutoff.

## Original priorities and evidence requirements

Each row is independently reviewable. Carry forward the detailed fixtures in [02-runtime](02-runtime.md). New suffixes split work without retiring existing IDs. A blocked journey blocks its own comparison. Continue unrelated, independently measurable rows. No production fixes are authorized by this planning document alone.

| Order | Priority and task | Change to evaluate | Evidence required to close |
|---|---|---|---|
| 1 | P0 PF00 | Reproduce integrated Insights and dashboard failure modes, isolate memory from computation. | Allocation and frame timeline, failure or stable control, first responsible path identified. |
| 2 | P0 PF00a | If composition dominates, virtualize Insights results and preserve navigation state. | Bounded composed rows, stable heap across repeated visits, identical accessible content and order. |
| 3 | P0 PF03a | Isolate dashboard and Insights derived work from Main and obsolete requests. | No input or focus ANR on repeated transitions, current company and role always win. |
| 4 | P0 QA01 | Bound CSV input before allocation. Independent safety fix. | Limit and limit+1 byte streams, false metadata, cancellation and preview tests. |
| 5 | P1 PF01 → PF02 → PF03b | Reduce repeated history work, then address Analytics recomputation. | Exact ordered engine outputs, measured CPU and allocation reductions, no stale results. |
| 6 | P1 PF04a → PF05 → PF04b | Fix catalog count and page cost, validate anchors, extend to other full-list sources. | Stable ordered pages, query counts, retained heap, search and item 401 timings. |
| 7 | P1 PF04c and PF06 | Profile typing and batch order analytics separately. | Input-to-suggestion timing, draft integrity and SQL count by batch. |
| 8 | P1 PF08 | Bound all five document previews. | Page visibility, memory slope, zoom and physical renderer checks. |
| 9 | P2 PF09 and PF07 | Inbox/search then measured database indexes. | Scoped counts, plans and write-cost comparison. No speculative migration. |
| 10 | P2 PF10a → PF10 | Investigate remaining cross-cutting costs, repeat matched journeys and publish decisions. | Before/after ledger, known gaps, CI and physical gates. Resume UI09/D11 and UI10 separately. |

### PF00 · First implementation session

1. Preserve `8867c47`, both target APKs and mappings, the existing test APKs and uncommitted harness edits. The last known phone state was disconnected during `215234/baseline-doc100.log`. On resumption verify serial, unlocked display and full running-process header, check active instrumentation and the terminal log. Restore the temporary `com.shoppi.benchmark` exemption only after idle if this run added it. Never stop a test or reboot. Follow [benchmark recovery](../../verification/audit-baseline.md) and the [runner rules](../../verification/test-workflow.md). Resolve remaining before evidence or document the specific failed comparisons before replacing the isolated target.
2. Establish a **new optimization baseline** on the unchanged integrated target. Use the existing offline synthetic fixture. Start with SMOKE and BASELINE, then isolate item count from movement density using deterministic intermediate fixtures if needed. Keep tier changes confined to the isolated sandbox. Include a normal manual visit as a control for automation overhead. Record whether the user can interact before the results finish.
3. Trace login → dashboard → Insights → back → Home → return. Separate first visit, warm revisit, filter change, dismissal and one stock write. Run first with analytics permission, then without. Capture system exit reasons and a short Perfetto recording. Mark query completion, grouping, analysis, publication, first useful content and first input response. Record dispatchers and invocation counts. Capture Java retained heap, native memory, PSS and GC separately from timing runs. Use synthetic data only.
4. Compare the same input with a debug-only computation probe that consumes the results without rendering and a rendering probe fed fixed precomputed results. Keep these probes out of release and final timing builds. Count active cards and inspect retained text/layout nodes, movement rows, charts and state owners after back. Distinguish peak live data from retained growth across visits.
5. If rendering dominates, do PF00a first. If CPU or repeated state publication dominates, start PF03a and PF01. If heap is already exhausted before composition, identify the owning query or mapping and bound that data first. If the integrated app is healthy, keep the baseline incident as historical and move to the largest measured current delay. Avoid repeated crash loops.
6. Exit the incident after ten scripted enter/back cycles and repeated Home/return on the large fixture with no crash, ANR, missing rows or stale content. Compare post-idle memory across cycles and investigate continuing growth. These are proposed stress checks, separate from the five trace iterations.

### PF00a and PF03 · Insights, dashboard and analytics

- **Source:** `feature/analytics/InsightsScreen.kt:119–121,205` places chunked results in a vertically scrolling Column. Every row is eligible for composition. `InsightsViewModel.kt:627,698` observes all history and sorts active items during recomputation. `DashboardViewModel.kt:789,842–901` computes analyses before taking the top results. `AnalyticsViewModel.kt:610` derives multiple outputs. Check actual recomputation frequency before sharing work.
- Replace the single vertical scroll owner with a lazy result container if the probe confirms the cost. Keep summary, filters, forecast, error and empty states in the same scroll order. Use stable item identities, preserve one/two/three-column breakpoints and restore the first visible item across resizing. Test focus traversal, large fonts, rotation, expanded cards, dismissal and return. Avoid nesting unbounded vertical lists or hiding results behind an arbitrary cap.
- Separate expensive input changes from presentation-only changes. Move CPU transforms to an injected Default dispatcher. Keep blocking I/O on IO. Cancel obsolete work cooperatively inside long loops and reject stale publication using company, permissions, filters and input revision. Immediately clear inaccessible results on role loss. Preserve loading and partial errors. Do not add a process-wide cache.
- Require identical cards, totals and ordering after item edits, sales, sync, filter changes, dismissal and midnight. Verify updates while backgrounded and after rapid company changes. Trace Main occupancy and frame deadlines before and after each independent change.

### PF01 and PF02 · Shared engines

1. Freeze the current engine outputs as fixtures. Include inactive items, missing lead time, empty days, tied timestamps, rounding thresholds, local midnight, weekends, 30/60/90-day boundaries, one busy SKU and a broad distribution. Compare every field and ordered ID.
2. `core/model/ReorderEngine.kt:161` filters movements once per item. For 2,000 active items × 50,000 rows this implies 100 million ID comparisons per full pass. This is an operation estimate. Group once per company snapshot, reuse daily buckets and preserve oldest-history metadata for confidence. Measure the memory cost of grouping. Avoid retaining two independent copies of the history.
3. `AnomalyEngine.kt:58,150` repeatedly folds prior quantities and counts weekends. Sort once per group and evaluate each movement against exact prior totals before adding it. Preserve tie order, time zone, thresholds, exclusions and the dashboard's existing time window. Test against the old engine before removing it.
4. Compare CPU time, allocations, cancellation latency and analysis invocations per stock change independently. A faster engine with different suggestions fails parity.

### PF04 and PF05 · Catalog, lists and typing

1. Record query counts, rows read, sort passes, invalidations and retained list sizes for empty, exact, fuzzy and no-match searches, filter changes, item detail and a full paging traversal. Trace last keystroke → applied search → first correct visible row. Keep configured debounce visible in the report.
2. `CatalogRepository.kt:129–142,220,257–261` computes and sorts candidates for counts and reloads backing lists for pages. `CatalogViewModel.kt:693` launches count work and can request an additional unfiltered count. Derive count and needs-details totals from the same matching generation without sorting twice. Keep the empty-store distinction. Use company-scoped SQL where equivalent. For Kotlin scoring, build at most one bounded-lifetime ordered snapshot per generation and copy only requested page rows. Invalidate on item, category, brand, preset, permission and sync changes. Verify obsolete snapshots are collectible.
3. Replace `ItemRepository.kt:764` company-wide observation for one ID with a scoped live-item query. Preserve deletion and archival semantics. Apply the full-list review separately to `InvoiceRepository.kt:1401`, `PartyRepository.kt:1101` and `LedgerRepository.kt:332` including directory and history.
4. All seven sources return raw `state.anchorPosition`. Also inspect Daybook, PurchaseOrder and Receipt repositories, which already use SQL paging for list reads. Derive absolute page boundaries from loaded keys and anchor with variable initial size, dropped pages and clamped prepend. Test anchor 7/page size 20, deep refresh, shrink, reverse ranges and insertions. Assert no skipped or duplicated IDs against a full ordered reference. Do not merge this correctness change into timing work.
5. `InvoiceEditorViewModel.kt:1113–1119` filters the cached catalog before taking the suggestion limit. Profile per-keystroke normalization, suggestions, totals and draft writes separately. If dominant, short-circuit after enough matches in the same order. Invalidate any normalized fields on item change. Keep immediate input echo and the existing 500 ms draft behavior, draft mutex and generation guards. Test rapid edits, back/save/delete, rotation, barcode and exact name/model/SKU matches. Check `ReceivePaymentViewModel.kt:345–380` separately for amount changes. Preserve exact money and validation rules.

### PF06, PF07 and PF09 · Database and search

- `AnalyticsRepository.kt:124` assembles children for each live order header. Count actual SQL calls at 1, 50 and 500 orders. Batch company-scoped children under the bind limit, group by order and receipt, and preserve empty, partial and reversed receipts, vouchers and ordering. Require query growth by batch with identical totals.
- `NotificationDao.kt:24` and `NotificationsViewModel.kt:173` expose whole-history sorting and unread counting. Measure a long history during mark-read and regeneration. If justified, introduce a narrow unread query and tab-scoped pages. Preserve deduplication and same-time order. `GlobalSearchViewModel.kt:72–73` already debounces and cancels. Measure each section before changing limits or concurrency. Retest permission loss and partial failures.
- Capture populated SQLCipher `EXPLAIN QUERY PLAN` output for the [12 index candidates and voucher joins](../../audit/m0-m23/coverage.md). Compare read latency, insertion cost, database size and sync writes. Reject unused or duplicate indexes. `ShoppiDatabase.kt:82` is version 11 on this revision. Recheck the latest version before assigning a migration. Preserve 10→11, test fresh install, every supported upgrade path, restored stores and pending outbox contents. Never use destructive fallback.

### QA01 and PF08 · Input and document memory

- `CatalogCsvImportScreen.kt:106,531` reads the provider stream to completion on IO before enforcing 5 MiB. Enforce the byte limit while reading, stop at limit+1, close on every exit and move decoding and parsing away from Main. Metadata is advisory. Test exact boundary, unknown or false size, malformed UTF-8, slow provider, cancellation, 2,000 valid rows and unchanged row-error numbering. Keep the existing preview limit and import transaction behavior.
- Inspect `DaybookDocumentSheet.kt:168`, `InvoiceDocumentSheet.kt:199`, `StatementDocumentSheet.kt:125`, `PurchaseOrderDocumentSheet.kt:191` and `ReceiptDocumentSheet.kt:232`. All iterate over the plan. Separate planning, visible-page composition, PDF generation and native bitmap memory. Start with the purchase order fixture. Move pure planning off Main if measured. Compose visible pages and a bounded adjacent window. Preserve page numbers, selection, scale, pan, reset, scroll position, cancellation and accessibility. Avoid a bitmap cache proportional to page count.
- Measure first visible content and peak memory on 1/20/100 pages. Repeat after rotation and reopening. Verify all five real renderer suites using [QA04](05-release.md) and the physical runner. Expect 595 × 842 points for A4 and 420 × 595 for receipts. Compare page counts, text bounds, totals and raster fixtures. JVM page requests alone cannot close this gate.

## PF10a · Remaining surfaces and controls

These are probes. Open a fix only when profiling identifies a material cost. The earlier sections cover analytics, dashboard, catalog, invoices, receipts, parties, ledgers, daybook, purchase orders, model, data and database.

| Surface | Evidence and next experiment | Guardrail |
|---|---|---|
| App startup and shell | `ShoppiApplication.kt:16–27` already initializes the graph on IO. Trace process start, encrypted DB open, `MainActivity.kt:233` start state, shell subscriptions and initial route. Compare cold, warm, return and deep link. | Defer only work unnecessary for the first route. Preserve lock state, role checks, restore and one-time link delivery. Evaluate Baseline Profiles last, with a separate compilation mode and verified artifact. |
| Core design system | Inspect `States.kt:243` shimmer, `ShoppiShell.kt:131` collection, layout and recomposition counts on dashboard, lists and editor. Check draw cost in light, dark and reduced motion. | Change unstable inputs or repeated work only when traced. Preserve 48 dp targets, typography, semantics and reviewed goldens. No redesign. |
| Auth and onboarding | Trace `LoginViewModel.kt:146`, `AuthRepository.kt:88–89` verification, user lookup, biometric fallback and `OnboardingViewModel.kt:160,463,518` setup/restore. Separate hashing from navigation and dashboard. | Password verification already switches dispatcher. Never reduce Argon2 strength, bypass authentication, cache credentials or skip validation. |
| Settings and recovery | Profile `SettingsViewModel.kt` section loading, large preset/user lists and `BackupRepository.kt:100,153,198` copy, validation and restore. Check cancellation and buffer peaks. | Preserve encryption, atomic install, failure recovery and last usable store. Use disposable synthetic backups. |
| Cloud and sync | `CloudDownloader.kt:143` accumulates decoded pages. `CloudViewModel.kt:383,395` already offloads hashing and mapping. `SyncEngine.kt:152` drains due batches. Compare foreground search with sync idle and active on a hermetic staging fixture. Measure rows retained, transaction duration, lock waits and invalidations. | Offline benchmark cannot validate M22/M23. Keep company isolation, short-page termination, order, conflicts, checkpoints, outbox, idempotency and retry semantics. Defer staging to [SY08](04-sync.md). No live writes. |
| Core scanner | `BarcodeDetector.kt:172` already keeps the latest frame. `PhotoDecode.kt:107,115` performs bounds and decode passes. Separate sheet opening, permission prompt, live first decode and photo peak memory. | Check single in-flight analysis, frame closure on all outcomes, camera release, rotation, duplicate suppression and denied-permission fallback. Use a fixed physical target for camera claims. |
| Benchmark | Check `BenchAppDriver.kt`, `BenchMeasurement.kt`, `WorkloadBenchmark.kt` against both targets. Run one bounded diagnostic per changed selector before a five-run set. | Require correct destination, actual result, trace files and target frames. A changed gesture, wait, timing boundary or runner invalidates direct comparison unless both sides are rerun identically. |

## Measurement and acceptance contract

1. **Before changing code** record SHA, diff, matching runner and target hashes, fixture version and date, compilation mode, device/API/RAM, actual refresh rate, thermal and battery state, font/motion, theme, network and permissions. Record loading and settled states. Use the same physical conditions on both sides. Keep the pre-design and pre-optimization comparisons separate.
2. **During diagnosis** use the narrowest reproducible journey. Capture app-side monotonic timestamps, Main-thread sections, SQL counts without bind values, CPU, allocations, peak and retained memory, GC pauses and render deadlines. Keep expensive profilers out of final timing runs. Separate a slow UI from a frozen instrumenter or stale selector. Preserve failures and stop on stalls. Use [bounded device procedures](../../verification/test-workflow.md), one test at a time, with idle checks before mutation.
3. **After a candidate** compare matching five-iteration sets. Publish every iteration, median and range for journey time, pooled frame p50/p90/p95/p99 and positive-overrun share. Do not report a p95 journey latency from five observations. Repeat noisy comparisons in alternating order when effects overlap run variance. Reject changes that merely delay work until the next interaction or trade a small speed gain for sustained memory growth.
4. **Proposed goals on the reference phone** are initial display under 1 s, sign-in submission to usable dashboard under 2 s, applied catalog query to correct visible rows under 200 ms, ordinary navigation under 200 ms, typing echo under 100 ms, populated Insights under 2 s and fewer than 5% late frames per journey. These are provisional engineering targets. Validate against app markers and representative stores before adopting release thresholds. Never subtract estimated automation time. Require zero crashes, ANRs, data loss and parity failures. Report lower-memory tablet and API 26 gaps separately.
5. **Verification** starts with narrow deterministic tests. Run broad JVM/Robolectric and app checks on private GitHub Actions, verify the exact pushed SHA and conclusion, and rerun screenshots for presentation changes. Use focused hardware checks locally and the approved fresh-install T4 path at completion. Preserve the 113 reviewed baselines. Never accept a blanket golden refresh, a partial run or a missing trace.
6. **Rollback** isolate each change in a reviewable commit. If outputs differ, investigate ordering, units, filters, permissions and cancellation before measuring again. Revert an ineffective code change independently. For an installed schema change use a tested forward migration and recovery procedure. Never delete user data to make a comparison pass.

## Original measurement protocol

Read [AGENTS.md](../../../AGENTS.md), the [web parity contract](../../port/README.md), the relevant [audit](../../audit/m0-m23/README.md) and the matching specification before editing. The read-only web reference at `d722949` includes `src/lib/reorder-engine.ts`, `src/lib/anomaly-engine.ts`, `src/lib/catalog-search.ts`, `src/components/data/CSVImportSheet.tsx` and `src/components/purchase-orders/POPrintView.tsx`. Recheck `docs/port-changelog.md` and the current counterpart per task. Cite actual files and revision. Keep paise, milli-units, date boundaries, relationships, role gates and transaction effects exact. Share fixtures where practical.

Record one row per experiment in `docs/verification/audit-performance.md` using the [handoff template](../README.md#handoff-template) and these fields. The PF00 row illustrates the original starting state.

| Task / status | Before → candidate SHA | Fixture / device / runner | Parity and correctness | Time / frames / memory / SQL | Logs, CI and decision | Next dependency |
|---|---|---|---|---|---|---|
| PF00 / open | Integrated baseline pending | SMOKE then BASELINE | Ordered Insights and dashboard fixtures | Capture first | Link traces or failure details | Choose PF00a, PF03a or measured data owner |

No optimization is marked verified in this plan. Hand back measured gains, regressions, blocked comparisons and the next smallest unblocked task after each step.

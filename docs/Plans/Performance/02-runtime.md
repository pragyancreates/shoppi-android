# Runtime performance and lower-memory devices

Capture a scoped baseline on the integrated revision before each fix. Read [performance](../../audit/m0-m23/performance.md), [document](../../audit/m0-m23/documents.md) and [cloud](../../audit/m0-m23/cloud-sync.md) evidence. Record results in `docs/verification/audit-performance.md`.

Use the [runtime tickets](../../../.scratch/master-plan/map.md#12-34-runtime) and [resource tickets](../../../.scratch/master-plan/map.md#52-55-resource-use) for assignments. The [original review](optimization-plan.md) explains the hypotheses.

## PF01 · Group movement history once

- [ ] Inspect ReorderEngine and Dashboard/Insights ViewModels. Capture current ordered analyses.
- [ ] Group movements per item once, reuse daily buckets and retain oldest-history metadata for confidence. Preserve missing lead times and calendar boundaries.
- [ ] Verify identical output for ties, inactive items, empty history, 30/60/90-day boundaries and busy SKUs. Compare item-ID checks and elapsed time.

## PF02 · Make anomaly analysis incremental

- [ ] Inspect AnomalyEngine prefix folds and weekend counts.
- [ ] Sort each group once, evaluate against prior running totals before adding the current row. Retain exact arithmetic and tie ordering.
- [ ] Verify old/new equality at alert thresholds, weekends, time-zone boundaries and repeated timestamps. Measure a single very busy item.

## PF03 · Move derived work off Main

- [ ] Inspect DashboardViewModel, AnalyticsViewModel and InsightsViewModel including Flow collectors and repeated refreshes.
- [ ] Compute on a cancellable CPU dispatcher. Publish only the latest company and filter generation. Separate selection and dismissal updates from expensive transformations. Preserve partial errors.
- [ ] Verify rapid filter switches, role loss, navigation away, delayed emissions and stock updates. Trace first usable frame and Main thread work.

## PF04 · Stop rebuilding every page

- [ ] Inspect Catalog, Invoice, Party and Ledger repository load-all sources, CatalogViewModel and ItemRepository.observeItem.
- [ ] Use scoped DAO reads where ordering is equivalent. For Kotlin matching share one immutable snapshot per generation, derive counts without an extra sort and invalidate on every relevant write. Avoid sublists retaining abandoned data.
- [ ] Verify identical ordered IDs, parser and archived preset behavior, no cross-company reuse, updated counts and detail rows, query totals and retained heap after 20 pages.

## PF05 · Correct all seven refresh keys

- [ ] Inspect Catalog, Invoice, Party, Ledger, Daybook, PurchaseOrder and Receipt sources. Include both ledger consumers.
- [ ] Derive absolute aligned boundaries from page keys and anchor. Respect initial size and clamped prepend offsets. Share only proven common arithmetic.
- [ ] Verify anchor 7 with page size 20, refresh then prepend, deep dropped pages, variable loads, shrinking results and reversed ranges. Assert no gaps or duplicate IDs.

## PF06 · Batch order analytics

- [ ] Inspect AnalyticsRepository.purchaseOrdersWithReceipts and PurchaseOrderRepository assembly.
- [ ] Read scoped children in bounded batches and group by order and receipt. Preserve active predicates and voucher references.
- [ ] Verify 500 orders, partial and reversed receipts, empty groups and variable child counts. Compare totals and SQL count by batch.

## PF07 · Measure indexes before migrating

- [ ] Inspect [schema checks](../../audit/m0-m23/coverage.md), VoucherDao joins, current Room version and exported schemas.
- [ ] Measure populated SQLCipher plans for all 12 candidates and voucher joins. Add only beneficial indexes in the next unused migration. Preserve sync migration 10→11. Update entities and exported schema together.
- [ ] Verify fresh install, 10→11→next, 1→next, restored store and pending outbox. Compare lookup plans, storage and insert cost. Record rejected indexes too.

## PF08 · Bound document preview work

- [x] Inspect five preview loops, document ViewModels, layout plans and D9 zoom behavior.
- [x] Move heavy planning off Main. Render visible pages with bounded lookahead. Keep page selection, pan, reset, paper geometry and scroll position stable.
- [x] Verify 1/20/100 pages including rotation, zoom and cancellation. [Measurements and comparison limits](../../verification/audit-release.md#qa04--pf08--ticket-36--preview-verification).

## PF09 · Reduce inbox and search overhead

- [ ] Inspect NotificationDao, NotificationRepository, NotificationsViewModel and GlobalSearchViewModel.
- [ ] Profile long histories. Use narrow projections, scoped tab paging and separate unread counts when beneficial. Preserve read-alert regeneration and deduplication. Keep search debounce, limits, permissions and cancellation.
- [ ] Verify large history, same-time ordering, tab changes, mark-read and partial search failures. Preserve documented empty-section behavior unless a UX change is approved.

## PF10 · Recheck budgets and simplify

- [ ] Inspect B04, UI10, changed helpers, tests and dead-code candidates and gaps in database migration and encryption tests.
- [ ] Repeat matched traces. Remove only proven unreachable code after checking reflection, resources and release usage. Strengthen migration and encrypted-store tests with real persisted assertions. Keep refactors separate from measured changes.
- [ ] Verify raw before/after measurements, unchanged outputs, no material regression outside run variance, CI and T4. Revert or revise ineffective optimizations. Report missing low-end evidence explicitly.

**Exit** — publish a comparison table by journey. Cloud staging is owned by SY08. CSV and print work is owned by QA01–QA04.

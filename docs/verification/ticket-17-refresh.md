# Ticket 17 · Invoice returns · 2026-12-22

Base `b6af368104414a1212d3f5c25d458577a771e1e9`; web `d722949cc40852b50b463e843f49600ef3fd2cfd`
(`useInvoices.ts`). Filters, order, presentation and motion are unchanged.
Android checks a per-company revision before replacing the cached Pager.
The baseline precedes loading: a racing commit can cause an extra refresh.
An unknown revision or reopened connection forces refresh.

## Writer review

Six SQLite triggers on `invoices` and `invoice_lines` update a persistent
counter per viewed company, including old and new owners for updates. The
counter is transactional across connections. This adds write work and a
table outside Room's entity model. Recheck triggers on future table rebuilds.
Serial search reads the line snapshot; drafts have their own observer.

| Path | Effect | Device test |
|---|---|---|
| Invoice save and delete | Insert header/lines, delete with cascade; blocked delete unchanged | `deleteBlockedByRealReceiptAllocationUntilReversed` |
| Edit | No general local edit API; header update and line upsert | `revisionFollowsOnlyCommittedHeaderAndLineWritesForItsCompany`, `lineOnlyWriteInvalidatesSearchAndPrependStopsAtRefreshBoundary` |
| Renumber | Header update | `renumberLocallyOnlyInvoiceUpdatesNumberAndClearsCollisionConflictToPending` |
| Receipt allocation and reversal | Paid amount changes twice | `deleteBlockedByRealReceiptAllocationUntilReversed` |
| PO receive | No sales invoice mutation | `fullReceivePostsStockCostMovementsVoucherReceiptAndOutboxInPinnedOrder` |
| Voucher backfill | Header backlink | `backfillsInvoiceAndReceiptVouchersBacklinksAndOutboxSnapshots`, `forcedLateFailureRollsBackAllBackfillWrites` |
| Financial push | `updateVoucherId` | `revisionFollowsOnlyCommittedHeaderAndLineWritesForItsCompany` |
| Delta | Production merge upserts and raw deletes | `tombstoneDeleteCascadesInvoiceChildrenWithoutRowFetch`, shared upsert checks |
| Snapshot repair | Same merge writer | `repairOfExistingInvoicePreservesLinePositionSerialNoAndCreatedAt` |
| Cloud import | Purge and insert | `happyPathImportsAllTablesReconcilesSyncStateAndWritesNoOutbox`, `tamperedGrandTotalFailsWithSumMismatchAndCompleteRollback` |

Rollback and isolation were exercised at the common SQL mutation boundary.
Backfill and import also forced late failures through the repositories. Separate
failure injection at every caller was not performed.

## Evidence

* `7d92b50`: [unchanged return regression reproduced](https://github.com/pragyancreates/shoppi-android/actions/runs/50966244469).
* `ee6c736049f0988fbd39d6410dc48e2a996d7f40`:
  [JVM passed](https://github.com/pragyancreates/shoppi-android/actions/runs/50966768410),
  [data APK](https://github.com/pragyancreates/shoppi-android/actions/runs/50966768630)
  `B95B861566B5BAAC32A8DE8C2A5E74AF5AEB062C9A549AACECE34DA3F00945B9`.
  Samsung SM-J810G fresh debug install: 25/25 in 162.434 s, including all
  `InvoiceDeleteAndReadsTest` cases and eight additional writer cases.
* Same SHA, [benchmark pair](https://github.com/pragyancreates/shoppi-android/actions/runs/50966769079),
  target `af72034e476dd4ca6ae2724a8ab5f6b86e0124f9f35dad0c28476171b69e9d62`,
  runner `636c83727515f42f656196b3dcba858550c4ebe602b11d9a278c8bb7da67f6dd`.
  Fresh install, POPULATED (1,000 invoices), CompilationMode.None, 22.2 °C
  battery at preflight. J6 `invoiceFlingFrames` passed. Two discards excluded.
  Each sample logged one publication and three loads before detail. From
  `detail-return` to `end=sample-fling`:

  | Return (IST) | New publications | Load attempts | Anchor delta (px) |
  |---|---:|---:|---:|
  | 09:36:31.368 | 0 | 0 | 0 |
  | 09:37:12.290 | 0 | 0 | 0 |
  | 09:37:56.524 | 0 | 0 | 0 |
  | 09:38:41.405 | 0 | 0 | 0 |
  | 09:39:25.534 | 0 | 0 | 0 |

  Macrobenchmark frame count median 291 (288–297); CPU frame duration
  p50/p90/p95/p99 9.3/15.8/20.6/57.3 ms. Overrun share unavailable.
  No matched speedup claim or private branch evidence.
* `c7c39238a56389583c0e14dc354cadaab1b19094`:
  [JVM passed](https://github.com/pragyancreates/shoppi-android/actions/runs/50968391588)
  after preserving the baseline on identical filters and adding a Paging presenter
  check for save, payment and delete. These returns use simulated writes in the
  presenter test and real writes in device repository tests. The device journey
  covers unchanged returns only and predates the identical-filter guard.

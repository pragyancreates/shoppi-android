# Cloud cutover and synchronization

Use [cloud findings 1–11](../../audit/m0-m23/cloud-sync.md), the [sync contract in the read-only web repository](../../../../Shoppi%20v-1.01/docs/migrations/00058_two_way_sync_contract.sql) and [historical deviations](../../verification/phase-23.md). Use fake gateways and Room barriers first. Record results in `docs/verification/audit-sync.md`.

See [06 · serialization](../../../.scratch/master-plan/issues/06-serialize-concurrent-sync-passes.md), [07 · local edits](../../../.scratch/master-plan/issues/07-protect-local-edits-during-cloud-pulls.md) and [47–51 · cloud](../../../.scratch/master-plan/map.md#47-51-cloud) for prerequisites and acceptance.

## SY01 · Serialize competing passes · 7

- [ ] Inspect SyncEngine, SyncWorker, SyncScheduling and AppGraph manual entry.
- [ ] Coordinate passes and conflict actions per linked store. Invalidate late results after sign-out, relink or restore. Keep ordinary local edits available.
- [ ] Verify simultaneous foreground, manual and periodic triggers with a delayed gateway. Require one effective upload and no stale result after identity changes.

## SY02 · Protect local commits during pull · 1

- [x] Inspect SnapshotMerge, ChangeLogPull and parent/child merge writers.
- [x] Recheck dirty keys and parent dependencies inside the write transaction, including absence deletes. Defer changed entities without losing replay position.
- [x] Verify barrier tests that commit an edit between planning and application for delta and snapshot. Check live values, pending operations and cursor. [Hosted JVM evidence and limits](../../verification/audit-sync.md#07--sy02--2026-12-21).

## SY03 · Preserve import and delta provenance · 3, 6

- [x] Inspect CloudImportRepository, bootstrap marker, ChangeLogPull and gateway pagination.
- [x] Commit the pre-download head, including zero, with the imported store. Reread the previous 500 sequence numbers with monotonic applied position, deduplication and deferred-row protection.
- [x] Verify restart before callback, late 101 after 102, sparse sequences, tombstones, retention gaps and replay. Check no skipped or duplicated effects.

## SY04 · Handle large pending backlogs · 2

- [x] Inspect FinancialPush coverage, SyncOutboxDao and SyncEngine drain.
- [x] Page dependencies with stable keys scoped to the active link. Include all relevant movements and scan past inert rows with bounded continuation.
- [x] Verify 501 sales of one unit, 500 inert rows before valid work, mixed links, failed and delayed operations. Compare first payload, final stock and acknowledgements. [Evidence and limits](../../verification/audit-sync.md#47--sy03sy04--2026-12-23)

## SY05 · Isolate discard and cloud replacement · 4, 5

- [ ] Inspect FinancialPush, SyncEngine discard/use-cloud and Settings conflict actions.
- [ ] Scope deletions to the selected operation’s effects. Preserve independent later edits. Require a confirmed replacement or deletion before reporting success and retain retryable state on failure.
- [ ] Verify later price edit, two receipts for one PO, offline replacement, recently verified snapshot, absent row and repeated retry. Recheck the known receipt post-push conflict without depending on broad discard.

## SY06 · Align role and relink behavior · 8

- [ ] Inspect CloudAuthRepository, CloudViewModel, M22 admin import and M23 relink rules.
- [ ] Resolve inventor relink policy separately from import. Validate roles before publishing the link. Commit status and eligible outbox healing together.
- [ ] Verify admin and inventor, same and different companies, interrupted relink and inactive user. Denied flows must leave no partial link.

## SY07 · Make scheduling and feedback truthful · 9, 10

- [x] Inspect SyncScheduling, SyncWorker, SyncStatus and SettingsViewModel.
- [x] Handle delayed network validation and coalesce triggers. Support API 26–30 scheduling without missing foreground information. Track attempts, successful outcomes and partial failure separately. Observe completion in Settings. [Ticket 49 evidence and remaining checks](../../verification/audit-sync.md#49--sy07--2026-12-23)
- [ ] Verify API 30 and 31+, network validation changes, no work, failed push with successful pull and first-tap refresh. Confirm the dashboard and Settings reflect the same restored company.

## SY08 · Bound sync memory · 11

- [ ] Inspect CloudDownloader, ChangeLogPull, SnapshotMerge and conflict queries.
- [ ] Decode away from Main, stage in bounded units and query relevant conflict keys. Preserve full-snapshot atomicity and dependency order even across page boundaries.
- [ ] Verify 10,000 rows, 100 conflicts, early blocked sequence, interrupted staging and cancellation. Compare heap, SQL count, frame delays and final row identity.

## SY09 · Prove convergence

- [ ] Inspect the M23 verification scenarios and all fixes above.
- [ ] Repeat import, edit, payment, reversal, PO receive, invoice collision, stock changes, relink and recovery using disposable authorized data. Exercise both roles if available.
- [ ] Verify independent local/server totals, IDs, cursor, pending counts and stock after two passes and restart. Run CI and T4. Report skipped cloud legs and unresolved deviations separately.

**Exit** — retain sanitized before/after evidence and failed attempts. Never use a customer company for live validation or alter the read-only web repository.

# Recovery, sessions and financial correctness

Use [session and recovery](../../audit/m0-m23/session-data.md) and [business evidence](../../audit/m0-m23/business.md). Record in `docs/verification/audit-data.md`. Use only synthetic stores for interruption and rollback tests.

See [recovery and session tickets](../../../.scratch/master-plan/map.md#04-11-recovery-and-sync) and [business rules](../../../.scratch/master-plan/map.md#43-46-business-rules) for prerequisites and acceptance.

## DA01 · Protect the sole database copy

- [x] Inspect BackupRepository restore steps, AppDatabaseProvider and AppDatabaseProviderRecoveryTest. Build a matrix of marker, live file, rollback and interrupted phases.
- [x] Preserve the last valid copy on uncertain failure. Persist phase and expected identity, check copy success, prove the expected store before clearing recovery state and keep retries idempotent.
- [x] Verify failed first read, key unavailability, cancellation, full disk, partial copy, corrupt candidate and missing rollback. Reopen twice and compare seeded invoices, identity and outbox. Never accept accidental empty creation.

[Ticket 05 hosted evidence and limits](../../verification/audit-data.md#ticket-05-passing-revision). Disk exhaustion was injected. Physical checks are deferred — pending device availability.

## DA02 · Revalidate live roles

- [x] Inspect RolePermissions, ShellViewModel, SettingsViewModel and backup entry points alongside web roles.ts.
- [x] Observe active local account changes. Invalidate stale dialogs and routes. Recheck the actor at privileged mutations, including immediately before swapping a database.
- [x] Verify demotion, deactivation and sign-out between inspection and confirmation, including sync-driven changes. Require no unauthorized swap or export. [Evidence](../../verification/audit-data.md)

## DA03 · Preserve background lock time

- [ ] Inspect MainActivity lifecycle, SessionManager and LoginViewModel.
- [ ] Track foreground independently of authentication completion. Preserve the original stop time through overlapping callbacks. Recheck eligibility before displaying business screens.
- [ ] Verify delayed sign-in, repeated stop, rotation, biometric cancellation and just below, at and above five minutes using the existing clock model.

## DA04 · Separate restored identity from device unlock

- [x] Inspect restored app settings, AppGraph, LocalUserDao and biometric flow.
- [x] Owner ruling (2026-12-21): clear remembered identity on every backup install. Require account and password on the destination before a new biometric request. Validate active status on quick unlock and shell resolution. Keep ordinary same-device sign-in working.
- [x] Verify inactive, deleted, unknown and restored user cases, first password login and subsequent biometric opt-in. [Ruling and evidence](../../verification/audit-data.md#da04--restored-device-identity-ticket-10).

## DA05 · Make startup retryable

- [x] Inspect MainActivity bootstrap, AppStartBootstrapTest and VoucherBackfillRepository.
- [ ] Replace indefinite loading on failure with a recoverable state and a single retry path. Keep business routes closed until safe. Profile repeated backfill and batch only if proven useful. [Recovery implemented; timing profile outstanding.](../../verification/audit-data.md#da05--retry-startup-ticket-11)
- [x] Verify graph failure, failed backfill, retry, process recreation (fresh graph simulation), onboarding replay and one route collector (static inspection). Check large legacy and already-repaired stores.

## DA06 · Preserve concurrent stock changes

- [x] Inspect ItemFormState, ItemFormSheet and ItemRepository against web preset-item-form.ts and item-update.ts.
- [x] Patch touched fields only. In the write transaction compare original and current values for deliberate conflicting edits. Preserve the untracked-item rule and document shared web ambiguity.
- [x] Verify open at 10, sell two, rename and keep 8 without a phantom movement. Repeat with PO cost change, sync and explicit adjustment. Assert movement and outbox counts. [Repository fixtures and limits](../../verification/audit-data.md#da06--ticket-44--concurrent-item-edits).

## DA07 · Reconcile invoice references

- [x] Inspect InvoiceRepository renumbering, VoucherDao, allocations, movements and ledger rendering.
- [x] Define historical snapshots versus current labels. Resolve by stable invoice ID or atomically update derived references. Preserve server collisions and local-only edit restrictions.
- [x] Verify credit sale A, partial receipt, rename to B, search and open from Daybook, print statement, reverse payment and sync twice. Check amounts, stock and independent invoice A. [Separate device, print-model and simulated sync checks](../../verification/audit-data.md#da07--invoice-identity-after-renumbering-ticket-45).

## DA08 · Read a coherent statement

- [ ] Inspect LedgerRepository, StatementDocumentViewModel and web statement-model.ts.
- [ ] Read summary, debt, receipts, invoices and allocations from one consistent store snapshot. Build output after releasing the transaction. Preserve legitimate adjustments.
- [ ] Verify inject a ₹40 payment or reversal during a ₹100 export. Require a complete before or after balance without a spurious adjustment.

## DA09 · Reject unrepresentable values

- [ ] Inspect Money, LineTax, ItemFormState, PO and invoice preview and persistence boundaries.
- [ ] Check field ranges, scaled products, tax rounding and document aggregates before rendering or saving. Avoid converting invalid values to zero. Use the confirmed web/server bounds.
- [ ] Verify extreme pasted values, individually valid overflowing products and sums, half-paise boundaries, blank fields and zero writes on error. Run CI and T4 for the integrated phase.

**Exit** — record fixture totals, actor decisions, restart outcomes and any unresolved policy choices. Supply the same sale/receipt/PO sequences to SY01.

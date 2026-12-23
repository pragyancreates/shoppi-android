# Exports, scanner and final audit closure

Read [documents](../../audit/m0-m23/documents.md), [platform](../../audit/m0-m23/platform.md) and [runtime findings](../../audit/m0-m23/performance.md). Record in `docs/verification/audit-release.md`.

See the [ticket tracker](../../../.scratch/master-plan/map.md) for document, scanner and notification work and [56–60](../../../.scratch/master-plan/map.md#56-60-release) for release gates.

## QA01 · Bound CSV intake

- [ ] Inspect CatalogCsvImportScreen, CsvEngine and validation state.
- [ ] Query metadata on IO. Enforce the existing limit while streaming with a one-byte overflow check. Parse and validate off Main. Respect cancellation and keep preview and saved state bounded.
- [ ] Verify unknown and misleading length, limit ±1, malformed and dense rows, rotation, cancellation, duplicate SKUs and known-good imports.

## QA02 · Make exports restart-safe

- [x] Inspect catalog, suppliers, analytics and daybook CSV handlers and web csv.ts.
- [x] Store a small reference to an immutable export request. Stream output away from Main. Prevent duplicate picker launches and align names, filters and the intended snapshot. Clean temporary files safely.
- [x] Verify large export, rotate, process restart, cancel, no space and retry. Compare column order, paise precision, BOM, quotes, line breaks, Unicode and formula escaping byte for byte. [Evidence and simulation limits](../../verification/audit-release.md#qa02--ticket-39--csv-exports--2026-12-23).

## QA03 · Isolate shared files and print jobs

- [x] Inspect all five document action helpers and adapters plus LabelPrintAdapter.
- [x] Give each share a unique private snapshot with a stable display name and bounded cleanup. Render and write on cancellable workers. Respect selected ranges, descriptor ownership and one terminal callback.
- [x] Verify two same-name customers with delayed receiver, simultaneous exports, noncontiguous print selection, mid-write cancellation, failure and actual spooler output. [Samsung evidence and limits](../../verification/audit-release.md#qa03--ticket-38--printing-and-shared-documents).

## QA04 · Validate document geometry

- [ ] Inspect layout and PDF renderers for invoices, statements, receipts, daybook and purchase orders.
- [ ] Measure wrapped text using the actual output font and printable width. Keep headers, totals and page breaks consistent. Extract repeated layout logic only where behavior matches.
- [ ] Verify long names, addresses, multiline descriptions, high values, boundary rows, blank fields and multi-page totals. Compare preview, PDF raster and print, including PF08 lazy rendering.

## QA05 · Bound photo decoding

- [ ] Inspect PhotoDecode, BarcodeDetector and ScannerSheets photo selection.
- [ ] Stage one capped stream in private storage, enforce the actual 10 MiB bound, handle EXIF and downsampling, cancel superseded selections and keep bitmap lifetime tied to detector completion.
- [ ] Verify single-read provider, inaccurate size, rotation, reverse completion, dismissal and cleanup. Require only the newest result to reach the form.

## QA06 · Control live scanner work

- [ ] Inspect camera binding, torch controls and serial confirmation states.
- [ ] Expose recoverable camera failures and manual/photo fallback. Reflect confirmed hardware torch state. Pause expensive detection during confirmation while closing proxies correctly.
- [ ] Verify permission denial, front-only and busy cameras, missing flash, 30-second confirmation, resume and release-build scan. Check merged hardware feature requirements.

## QA07 · Handle notification write failures

- [ ] Inspect NotificationsViewModel read, dismiss and preference mutations and PF09 observations.
- [ ] Surface failed actions, reconcile optimistic state with persisted settings and order rapid toggles. Preserve existing navigation and notification generation rules.
- [ ] Verify injected write failure, repeated toggles, navigation during mark-read, retry and restart with the final persisted preference.

## QA08 · Verify release artifacts

- [ ] Inspect app/build.gradle.kts, release signing, manifest, scanner dependencies and B03 profiling settings.
- [ ] Enforce signing where release packages are produced, including aggregate tasks. Keep debug and benchmark available. Correct obsolete network comments for M23 and check final permissions, provider paths and profile settings.
- [ ] Verify direct and aggregate tasks with credentials absent and authorized signing present. Check certificate, minification, actual scanner and cloud behavior. Never expose keys or publish artifacts.

## QA09 · Close the audit

- [ ] Inspect all mapped findings, [earlier security](../../verification/phase-22-audit-security.md), [correctness](../../verification/phase-22-audit-correctness.md) and [M23](../../verification/phase-23.md) deferred checks.
- [ ] Review the final branch diff. Cross-check historical gaps against fresh evidence. Rerun T4, Roborazzi verification, real print/scan and comparable B04 traces. Record unresolved cases and a rollback decision for each serious regression.
- [ ] Verify each finding has a tested revision, explicit deferral or blocker. Do not mark open high risks accepted. Publish the release recommendation in the local report and hand off M25 dependencies.

**Exit** — leave production rollout and master merge to the owner. A completed code review does not establish device acceptance.

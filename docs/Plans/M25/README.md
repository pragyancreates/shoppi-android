# M25 · Thermal and label printing

**Entry point:** [61: Open M25 thermal and label printing](../../../.scratch/master-plan/issues/61-open-m25-thermal-and-label-printing.md). That ticket is the milestone-entry gate — scope and readiness only, blocked by [60: Complete integrated release verification](../../../.scratch/master-plan/issues/60-complete-integrated-release-verification.md); this document is the delivery checklist and retains the specification and evidence trail. `M25` is a historical milestone identifier (Step 36 in the [ticket map](../../../.scratch/master-plan/map.md)), not a live assignment order.

**Status** — planned next after the ticket 60 integrated release verification (historically QA09). The former M25 branch had no unique commits at cleanup. Start from the accepted integration revision. Read [PCL-0002 in the ledger](../../port/port-ledger.md) and the corresponding web changelog entry at `475512a`. Record in `docs/verification/phase-25.md`.

## Paper and surface contract

| Surface | Default | Required behavior |
|---|---|---|
| Tax invoice | A4 | A5 scaled invoice, dedicated thermal layout, truthful time and as-of balances |
| Statement | A4 | Narrow rows with unchanged dates, payments and balances |
| Payment receipt | A5 | Narrow allocation details and receipt total |
| Purchase order | A4 | Selector controls printed output. Preserve the existing preview contract. |
| Daybook | Existing A4 | No thermal selector. Leave parked WhatsApp output alone. |
| Catalog labels | Existing label settings | Separate media and printer calibration. Preserve barcode identity. |

The four web sizes are A4, A5, Thermal 55mm and Thermal 80mm. The older hardware roadmap mentions 58/80 mm. A paper layout width and a printer's supported printable dots are separate inputs. Do not silently relabel 55 as 58 or assume that 55 mm fits every 58 mm printer.

After entry, only M25-08 and M25-09 require physical printers. Track pending hardware evidence separately. [Milestone overview](../M24%20to%20M26/README.md)

## M25-01 · Freeze the printable contract

- [ ] Inspect web src/lib/paper-size.ts, hooks/usePaperSizePreference.ts, components/documents/PaperSizeSelector.tsx, lib/invoice-printer.ts and current Android document models.
- [ ] List supported operations per surface, stored keys, defaults and output rules. Gather anonymized web examples with short and long lines. Identify actual printer models, connection types, DPI, printable dots, margins, feed, cutter, label stock and supported scripts.
- [ ] Verify the matrix against PCL-0002 and later changes. Record unresolved hardware details without blocking pure model and PDF tasks.

## M25-02 · Create the shared paper model

- [ ] Inspect core/model document types, preference storage and the four feature ViewModels.
- [ ] Represent A4, A5, thermal55 and thermal80 with validated fallback. Store the last choice per device and surface. Keep printer calibration separate. Resolve paper and content from one immutable snapshot per print or export.
- [ ] Verify clean defaults, invalid values, app restart, selection independence, account switching on one device and no preference leaking into business sync.

## M25-03 · Prove invoice history semantics

- [ ] Inspect web src/lib/thermal-invoice.ts, hooks/queries/useInvoiceBalanceContext.ts, docs/migrations/00057_invoice_balance_context.sql and Android invoice/receipt storage.
- [ ] Map the existing invoice totals without recalculating GST. Show creation time only for non-Tally invoices whose valid instant falls on the invoice date in Asia/Kolkata. Resolve received and due at creation. Show previous/current only when both exist and are not both zero. Omit balance rows on unavailable context. Never substitute today’s balance.
- [ ] Verify time-zone boundaries, missing fields, Tally history, partial payments, later receipts, reversal, no party, zero pair, offline and failed lookup. Compare local reconstruction with the web contract. Document any unavailable inputs.

## M25-04 · Build a measured thermal layout

- [ ] Inspect the five existing layout planners and QA03–QA04 evidence.
- [ ] Use measured fonts and effective printable width. Define wrapping, alignment, page breaks, totals grouping and safe feed. Share layout results across preview, PDF and compatible print targets. Keep black-on-white paper in dark UI. Document Android pagination differences from the web browser’s 297 mm workaround.
- [ ] Verify 55/80 widths, long shop names, ₹, supported local scripts, many lines and large values. Require no clipping or truncated monetary figures and bounded page memory.

## M25-05 · Port invoice printing

- [ ] Inspect web ThermalInvoicePrint.tsx, ViewInvoiceModal.tsx and Android InvoiceDocumentSheet, InvoiceLayout and InvoicePdfRenderer.
- [ ] Implement stacked item lines with quantity, rate, amount, tax breakdown, totals, conditional balances and footer. Match the web A5 scaled A4 result. Keep A4 free of thermal-only information.
- [ ] Verify same invoice on all four sizes, intra/interstate tax, discounts, rounding, imported history and long documents. Compare expected amounts and raster samples.

## M25-06 · Port receipt, statement and PO

- [ ] Inspect web ThermalReceiptDocument.tsx, ThermalStatementDocument.tsx, PurchaseOrderDetailSheet.tsx and the Android counterparts.
- [ ] Implement each surface independently. Keep statement snapshots coherent, receipt allocation order stable and PO selection print-specific. Preserve existing print, save and share operations where supported.
- [ ] Verify partial allocations, opening debt, reversal, long statements and partial PO receipts. Compare output to web fixtures at each paper size.

## M25-07 · Connect the native selector and print framework

- [ ] Inspect shared Expressive inputs, print attributes, preview reset and framework callbacks.
- [ ] Add one accessible selector with persistent choice, width-aware preview and honest progress. Regenerate only on meaningful changes. Cancel superseded work and retain the chosen job snapshot after navigation.
- [ ] Verify rotation, printer override, paper mismatch, cancel, retry, spooler page ranges, slow destination and delayed share. Check all four surfaces in light and dark.

## M25-08 · Implement confirmed hardware paths

- [ ] Inspect M25-01 capability records and existing Android print services.
- [ ] Keep the framework path usable. Where confirmed, add a small capability-based printer interface and ESC/POS or required vendor adapter. Validate media fit before dispatch. Handle permission denial, offline, paper out, unsupported glyphs, partial writes and uncertain completion. Never auto-repeat an ambiguous job.
- [ ] Verify fake transport byte fixtures plus actual printers for each claimed model and width. Inspect physical margins, readability, feed, disconnect, reconnect and explicit reprint. Leave unsupported hardware pending.

## M25-09 · Calibrate and verify labels

- [ ] Inspect feature/catalog/print BarcodeLabelCanvas, LabelPrintAdapter and LabelPrintTest.
- [ ] Preserve current label output and add confirmed media profiles. Determine barcode module width, quiet zones, padding, orientation, density and copies in printer dots. Keep human-readable text and source SKU consistent.
- [ ] Verify real labels at supported sizes, repeated copies, first/last label alignment and scan-back with the Shoppi scanner. Record hardware and failures.

## M25-10 · Close the milestone

- [ ] Inspect PCL-0002, the paper matrix, hardware results and post-M23 regression reports.
- [ ] Run CI, T4, render tests, real spooler and hardware checks. Save redacted samples and record intentional deviations. Append ledger evidence without rewriting historical exclusions.
- [ ] Verify invoice, receipt, statement, PO, unchanged daybook and catalog labels. Distinguish PDF support, framework printing and physically verified direct-print support in the final report.

**Exit** — list support per printer, transport, roll width and label stock. No physical sample means hardware verification remains open.

# ID coverage index (audit trail) — original finding → historical step → ticket

Look up an audit ID in the first column, then open its ticket for current
requirements. The middle column preserves historical step numbers. See the
[tracker](../../../.scratch/master-plan/map.md) for execution order and
[historical results](historical-results.md) for the evidence behind earlier findings.

| Original ID space | Historical step label(s) | Tickets |
|---|---|---|
| B01, B02 | 1 (harness gate) | [map] — already evidenced at `d959cac`; no child ticket |
| B03, B04 | 2 (harness/baseline), 32 (profile), 35 (repeat) | [01], [02], [03], [57], [60] |
| UI01–UI08 | 34 (verify bullets; source done) | [59] |
| UI09, UI10 | 34, 35 | [59], [60] |
| PF00 | historical-results.md diagnosis, closed by PF00a evidence | [map] |
| PF00a | historical-results.md, verified in the baseline/analytics measurement rerun | [02], [03], [12] |
| PF01, PF02 | Done-proven (JVM, historical-results.md); parity gates in the insight and analytics-bounding work | [14], [30] |
| PF03, PF03a, PF03b | 6, 8 | [12], [14] |
| PF04, PF04a | 13 | [21], [22] |
| PF04b | 14 (also excluded from 9) | [23]–[29] |
| PF04c | 11 | [19] |
| PF05 | 14.1–14.7 (per source: Catalog, Invoice, Party, Ledger×2 consumers, Daybook, PurchaseOrder, Receipt) | [23], [24], [25], [26], [27], [28], [29] |
| PF06 | 15 | [30] |
| PF07 | 28 | [52] |
| PF08 | 17, 18 (18 splits into 18.1/18.2) | [36], [35], [37] |
| PF09 | 16.3 | [33] |
| PF10a | 31 (probes), 32 (startup/profile) | [55], [57] |
| PF10 | 35 | [60] |
| QA01 | Done-proven (historical-results.md); retention follow-on in 20.2 (CSV import retention) | [40] |
| QA02 | 20.1 (streaming exports) | [39] |
| QA03 | 19 | [38] |
| QA04 | 18.1 (raster baseline, before the document work), 18.2 (proof after) | [35], [37] |
| QA05, QA06 | 21 | [41] |
| QA07 | 16.4 | [34] |
| QA08 | 33.1 (expedited), 33.2 | [56], [58] |
| QA09 | 35 | [60] |
| DA01–DA05 | 3, 5 | [04], [05], [08], [09], [10], [11] |
| DA06, DA07, DA08, DA09 | 23.1, 23.2, 23.3 (before 17), 23.4 | [44], [45], [43], [46] |
| SY01, SY02 | 4 | [06], [07] |
| SY03–SY06 | 24 | [47], [48] |
| SY07 | 25 | [49] |
| SY08 | 26 | [50] |
| SY09 | 27, 35 | [51], [60] |
| M25-01…M25-10 | 36 | [61] |
| M24-01…M24-07 | 37 | [62] |
| M26-01…M26-08 | 38 | [63] |
| PERF-1…PERF-8 (m0-m23 audit) | PF01/PF02→historical-results.md; PERF-2→13; PERF-3→14; PERF-4→QA01 done (retention follow-on 20.2); PERF-5→15; PERF-6→28; PERF-7→2; PERF-8→16 (four handoffs) | [21]/[22], [23]–[29], [40], [30], [52], [01]/[02]/[03], [31]–[34] |
| Cloud findings 1–11 | SY01–SY09 = 4, 24–27 (finding 11 also 26) | [06], [07], [47], [48], [49], [50], [51] |
| Features F1–F17 | F1→10; F2→15; F3→13; F4→19; F5→20.1; F6→11; F7→16; F8→31.5; F8-scanner→21; F9→17; F10→22; F11→22; F12→20.2 (CSV) + 26 (cloud); F13→31; F14→31; F15→31 (+12); F16→31 (accepted cost, dispatcher cap only); F17→31 | [18], [30], [21], [38], [39], [19], [31]–[34], [55], [41], [36], [42], [40]/[50], [12] |
| Data D-01…D-22 | D-01→10; D-02→13; D-03→8/15/16; D-04→15; D-05→26; D-06→25; D-07→25 (gated); D-08→17/26/31; D-09→28; D-10→13/15; D-11→29; D-12→29; D-13→10/20.2/30; D-14→13; D-15→16; D-16→31; D-17→31; D-18→25; D-19→31; D-20→16/31; D-21→8/25/30; D-22→30 | resolve each in [map]; e.g. D-01→[18], D-02→[21], D-09→[52], D-11/12→[53], D-13→[18]/[40]/[54], D-21→[14]/[49]/[54], D-22→[54]; step 16→[31]–[34], step 20→[39]/[40] |
| Navigation P0-1…P3-2, H1–H7, J1–J7 | P0-1→7; P0-2→8; P1-1→12; P1-2→9; P1-3→7/12; P2-1→31; P2-2→31; P2-3→31; P2-4→2/32; P3-1→31; P3-2→11; H1–H7→2 (judged), 32 (H7); J1–J7→2 | P0-1→[13]; P0-2→[14]; P1-1→[20]; P1-2→[15]/[16]/[17]; P1-3→[13]/[20]; P2-1/P2-2/P2-3→[55]; P2-4→[02]/[03], [57]; P3-1→[55]; P3-2→[19]; H1–H7→[02]/[03], [57]; J1–J7→[01]/[02]/[03] |
| Device audit (blocked first attempt + synthetic 20-tap follow-up) | current-status.md + historical-results.md chronology; protocol executed in the baseline work | [map], [01], [02], [03] |

Status words that survive in the source ("Done-proven", "Open", "Deferred")
are historical labels at consolidation time; the ticket files carry live
status and prerequisites.

[map]: ../../../.scratch/master-plan/map.md
[01]: ../../../.scratch/master-plan/issues/01-stabilize-benchmark-harness.md
[02]: ../../../.scratch/master-plan/issues/02-baseline-dashboard-and-invoice-navigation.md
[03]: ../../../.scratch/master-plan/issues/03-baseline-search-and-scrolling.md
[04]: ../../../.scratch/master-plan/issues/04-validate-encrypted-database-recovery.md
[05]: ../../../.scratch/master-plan/issues/05-implement-crash-safe-database-restoration.md
[06]: ../../../.scratch/master-plan/issues/06-serialize-concurrent-sync-passes.md
[07]: ../../../.scratch/master-plan/issues/07-protect-local-edits-during-cloud-pulls.md
[08]: ../../../.scratch/master-plan/issues/08-revalidate-privileged-operations.md
[09]: ../../../.scratch/master-plan/issues/09-preserve-background-lock-deadlines.md
[10]: ../../../.scratch/master-plan/issues/10-enforce-restored-device-identity-policy.md
[11]: ../../../.scratch/master-plan/issues/11-recover-from-startup-failures.md
[12]: ../../../.scratch/master-plan/issues/12-verify-analytics-dispatcher-improvements.md
[13]: ../../../.scratch/master-plan/issues/13-eliminate-unnecessary-warm-return-loading.md
[14]: ../../../.scratch/master-plan/issues/14-eliminate-redundant-dashboard-insight-calculations.md
[15]: ../../../.scratch/master-plan/issues/15-debounce-invoice-list-search.md
[16]: ../../../.scratch/master-plan/issues/16-implement-bounded-invoice-sql-paging.md
[17]: ../../../.scratch/master-plan/issues/17-refresh-invoices-only-after-relevant-changes.md
[18]: ../../../.scratch/master-plan/issues/18-optimize-customer-balances-and-buyer-lookup.md
[19]: ../../../.scratch/master-plan/issues/19-optimize-invoice-editor-typing.md
[20]: ../../../.scratch/master-plan/issues/20-render-dashboard-sections-lazily.md
[21]: ../../../.scratch/master-plan/issues/21-reuse-catalog-paging-generations.md
[22]: ../../../.scratch/master-plan/issues/22-reuse-customer-and-ledger-paging-generations.md
[23]: ../../../.scratch/master-plan/issues/23-correct-catalog-refresh-anchors.md
[24]: ../../../.scratch/master-plan/issues/24-correct-invoice-refresh-anchors.md
[25]: ../../../.scratch/master-plan/issues/25-correct-party-refresh-anchors.md
[26]: ../../../.scratch/master-plan/issues/26-correct-ledger-refresh-anchors.md
[27]: ../../../.scratch/master-plan/issues/27-correct-daybook-refresh-anchors.md
[28]: ../../../.scratch/master-plan/issues/28-correct-purchase-order-refresh-anchors.md
[29]: ../../../.scratch/master-plan/issues/29-correct-receipt-refresh-anchors.md
[30]: ../../../.scratch/master-plan/issues/30-bound-analytics-and-insights-input-data.md
[31]: ../../../.scratch/master-plan/issues/31-debounce-remaining-list-searches.md
[32]: ../../../.scratch/master-plan/issues/32-optimize-and-measure-global-search.md
[33]: ../../../.scratch/master-plan/issues/33-page-notification-history.md
[34]: ../../../.scratch/master-plan/issues/34-recover-from-notification-write-failures.md
[35]: ../../../.scratch/master-plan/issues/35-capture-real-document-raster-baselines.md
[36]: ../../../.scratch/master-plan/issues/36-bound-document-preview-memory.md
[37]: ../../../.scratch/master-plan/issues/37-verify-document-renderer-parity.md
[38]: ../../../.scratch/master-plan/issues/38-isolate-printing-and-shared-documents.md
[39]: ../../../.scratch/master-plan/issues/39-stream-csv-exports.md
[40]: ../../../.scratch/master-plan/issues/40-stream-csv-import-processing.md
[41]: ../../../.scratch/master-plan/issues/41-harden-barcode-scanning-and-photo-selection.md
[42]: ../../../.scratch/master-plan/issues/42-bound-detail-histories-and-item-pickers.md
[43]: ../../../.scratch/master-plan/issues/43-generate-financially-consistent-statements.md
[44]: ../../../.scratch/master-plan/issues/44-prevent-stale-stock-and-cost-overwrites.md
[45]: ../../../.scratch/master-plan/issues/45-preserve-invoice-identity-after-renumbering.md
[46]: ../../../.scratch/master-plan/issues/46-reject-unrepresentable-financial-values.md
[47]: ../../../.scratch/master-plan/issues/47-correct-cloud-import-and-backlog-synchronization.md
[48]: ../../../.scratch/master-plan/issues/48-correct-conflict-resolution-and-account-relinking.md
[49]: ../../../.scratch/master-plan/issues/49-improve-sync-throughput-and-battery-behavior.md
[50]: ../../../.scratch/master-plan/issues/50-bound-cloud-import-and-repair-memory.md
[51]: ../../../.scratch/master-plan/issues/51-verify-end-to-end-cloud-convergence.md
[52]: ../../../.scratch/master-plan/issues/52-introduce-evidence-backed-database-indexes.md
[53]: ../../../.scratch/master-plan/issues/53-batch-transactional-business-writes.md
[54]: ../../../.scratch/master-plan/issues/54-reduce-background-recomputation-and-resource-contention.md
[55]: ../../../.scratch/master-plan/issues/55-complete-remaining-performance-probes.md
[56]: ../../../.scratch/master-plan/issues/56-enforce-release-signing-and-manifest-safety.md
[57]: ../../../.scratch/master-plan/issues/57-attribute-startup-and-evaluate-baseline-profiles.md
[58]: ../../../.scratch/master-plan/issues/58-establish-release-size-and-split-policy.md
[59]: ../../../.scratch/master-plan/issues/59-complete-d11-hardware-design-acceptance.md
[60]: ../../../.scratch/master-plan/issues/60-complete-integrated-release-verification.md
[61]: ../../../.scratch/master-plan/issues/61-open-m25-thermal-and-label-printing.md
[62]: ../../../.scratch/master-plan/issues/62-open-m24-premium-and-billing.md
[63]: ../../../.scratch/master-plan/issues/63-open-m26-tally-import.md

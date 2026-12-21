# Provisional low-end goals (targets to validate — not release gates)

Reference low-end profile used by the audits:
2–3 GB RAM, quad Cortex-A53-class cores, 60 Hz, slow eMMC, ~192–256 MB per-app
heap, API 26–30 in scope. A RAM-constrained emulator may be used **only** as a
labelled proxy (`proxy — non-gate`); density overrides measure layout, never
performance. Adopt or adjust these only after the current-phone baseline
([02], [03]) exists; they are not release gates.

- Initial display < 1 s; sign-in submit → usable (populated) dashboard < 2 s.
- Warm Dashboard↔Invoice tab switch tap→stable content < 200 ms median.
- Applied catalog query → correct visible rows < 200 ms; typing echo < 100 ms.
- Populated Insights < 2 s; invoice list last-keystroke → correct row < 200 ms.
- < 5% late (positive-overrun) frames per journey; zero crashes/ANRs/data loss.
- Resource: flat retained heap across 10 tab ping-pong cycles (J4); page loads
  read ≈ one page of rows (counters, customer/catalog paging work — mapping in
  [audit-traceability.md](audit-traceability.md)); import/repair peak-heap
  budget to be set from the baseline / indexing fixture (Tickets 02–03, 52)
  **before** any streaming rewrite is approved (the 150 MB figure in the data
  audit is an example, not adopted).
- Report flagship and low-end results separately, always with device/API/RAM/
  refresh/thermal/font/motion/theme and compilation mode. Never subtract
  automation time — see [reporting.md](reporting.md).

[02]: ../../../.scratch/master-plan/issues/02-baseline-dashboard-and-invoice-navigation.md
[03]: ../../../.scratch/master-plan/issues/03-baseline-search-and-scrolling.md

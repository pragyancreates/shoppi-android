# M24 to M26 · Milestone requirements

## Entry points

[Plans](../README.md) · [Ticket tracker](../../../.scratch/master-plan/map.md#61-63-milestone-entry)

Tickets 61–63 cover scope and readiness. The delivery plans describe the work that follows owner approval. Milestone numbers identify products; follow ticket order for assignments.

| Milestone | Entry ticket | Status | Entry requirement | Delivery plan | Evidence |
|---|---|---|---|---|---|
| M24 Premium and billing | [62: Open M24 premium and billing](../../../.scratch/master-plan/issues/62-open-m24-premium-and-billing.md) | Deferred | Owner resumes it and the authoritative entitlement and billing contract is available | [M24.md](M24.md) | phase-24.md |
| M25 Thermal and labels | [61: Open M25 thermal and label printing](../../../.scratch/master-plan/issues/61-open-m25-thermal-and-label-printing.md) | Next feature after remediation | Ticket 60 release-verification handoff (historically QA09) and PCL-0002 review. Direct hardware needs confirmed devices. | [M25](../M25/README.md) | phase-25.md |
| M26 Tally import | [63: Open M26 Tally import](../../../.scratch/master-plan/issues/63-open-m26-tally-import.md) | Deferred | Owner resumes it and the web changelog explicitly confirms parser stability | [M26.md](M26.md) | phase-26.md |

Do not implement billing or Tally import as side effects of M25. Existing Tally-origin invoices still need truthful printing. Leave entitlement decisions out of printer code. If a resumed milestone needs a new Room version, inspect the latest accepted schema and coordinate one migration at a time. Preserve all previous upgrade paths.

For each milestone, record the dated upstream reference, unresolved decisions, supported modes, fixtures and actual tested SHA under `docs/verification/`. A missing web feature belongs in the Android port ledger for coordination. The web repository is read-only.

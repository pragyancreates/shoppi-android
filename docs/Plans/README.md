# Shoppi Android plans

**[Open the 63-ticket tracker](../../.scratch/master-plan/map.md)** to choose work. The tracker and its tickets live locally in `.scratch/master-plan/`. Each ticket owns its prerequisites, scope, acceptance criteria and completion evidence. Use this directory to look up specifications and supporting evidence.

## Find a specification

| Area | Reference | Ticket coverage |
|---|---|---|
| Measurement, runtime, data safety, sync and release | [Performance and audit findings](Performance/README.md) | [01–58 and integrated checks](../../.scratch/master-plan/map.md) |
| Material 3, screens and hardware review | [Design Integration](Design%20Integration/README.md) | [59 · D11](../../.scratch/master-plan/issues/59-complete-d11-hardware-design-acceptance.md) · [60 · release](../../.scratch/master-plan/issues/60-complete-integrated-release-verification.md) |
| Thermal printing and labels | [M25](M25/README.md) | [61 · entry](../../.scratch/master-plan/issues/61-open-m25-thermal-and-label-printing.md) |
| Premium and billing | [M24](M24%20to%20M26/M24.md) | [62 · entry](../../.scratch/master-plan/issues/62-open-m24-premium-and-billing.md) |
| Tally import | [M26](M24%20to%20M26/M26.md) | [63 · entry](../../.scratch/master-plan/issues/63-open-m26-tally-import.md) |

The [milestone overview](M24%20to%20M26/README.md) explains the three product scopes. Entry tickets authorize a readiness review only. Implementation needs a separate decision.

## Work on one ticket

1. Open the ticket from the tracker. Check its blockers, owner decisions and required hardware. Follow [repository policy](../../AGENTS.md) and the [shared guidelines](Guidelines/README.md).
2. Check the current implementation, callers, mutations and tests. For behavior changes, compare the read-only web source against the [port contract](../port/README.md) and [ledger](../port/port-ledger.md). Record the web revision and any deliberate Android differences.
3. Capture the starting revision and reproduction. Verify the smallest relevant change under the [verification policy](../verification/test-workflow.md). Use hosted GitHub Actions for PC checks and APK builds. At phase boundaries review the full diff and rerun affected checks.
4. Link the evidence from the ticket. Preserve failures and retries. If a prerequisite fails, record the blocker and keep dependent work open. Leave merges to `master` to the owner.

### Handoff template

```text
Ticket / date / outcome / remaining prerequisites
Base and tested revisions / changed files / review diff
Audit finding / web references / deliberate differences
Reproduction or baseline / expected and actual results
Checks / deadlines / exit codes / counts / CI URLs / evidence paths
Remaining risks / recovery or rollback / next ticket
```

## Trace a decision

- [M0–M23 audit](../audit/m0-m23/README.md) and the December 2026 reviews: [baseline](../audit/performance-2026-12-20/baseline.md), [data](../audit/performance-2026-12-20/data.md), [device](../audit/performance-2026-12-20/device.md), [features](../audit/performance-2026-12-20/features.md), [navigation](../audit/performance-2026-12-20/navigation.md).
- [Historical CI and device evidence](History/README.md) · [baseline ledger](../verification/audit-baseline.md) · [performance ledger](../verification/audit-performance.md). Historical observations apply to the recorded revisions and conditions.

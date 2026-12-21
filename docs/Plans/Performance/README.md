# Performance and audit remediation

[Plans](../README.md) · [Ticket tracker](../../../.scratch/master-plan/map.md) · [Shared rules](../Guidelines/README.md)

Use the tracker for priorities and completion. The numbered files group specifications by subject. Their headings and checkboxes describe the original audit requirements.

| Specification | Related tickets |
|---|---|
| [01 · Baseline](01-baseline.md) | [01–03](../../../.scratch/master-plan/map.md#01-03-baselines), [57](../../../.scratch/master-plan/issues/57-attribute-startup-and-evaluate-baseline-profiles.md), [60](../../../.scratch/master-plan/issues/60-complete-integrated-release-verification.md) |
| [02 · Runtime](02-runtime.md) | [12–34](../../../.scratch/master-plan/map.md#12-34-runtime), [35–42](../../../.scratch/master-plan/map.md#35-42-documents), [52–55](../../../.scratch/master-plan/map.md#52-55-resource-use) |
| [03 · Data and sessions](03-data.md) | [04–11](../../../.scratch/master-plan/map.md#04-11-recovery-and-sync), [43–46](../../../.scratch/master-plan/map.md#43-46-business-rules) |
| [04 · Cloud and sync](04-sync.md) | [06](../../../.scratch/master-plan/issues/06-serialize-concurrent-sync-passes.md), [07](../../../.scratch/master-plan/issues/07-protect-local-edits-during-cloud-pulls.md), [47–51](../../../.scratch/master-plan/map.md#47-51-cloud) |
| [05 · Release and platform](05-release.md) | [34](../../../.scratch/master-plan/issues/34-recover-from-notification-write-failures.md), [35–42](../../../.scratch/master-plan/map.md#35-42-documents), [56–60](../../../.scratch/master-plan/map.md#56-60-release) |

## Audit evidence

The [December 19 optimization review](optimization-plan.md) records the original device observations and hypotheses. Use the following table to find the underlying audit and required evidence.

| Review scope | Task ownership | Closing evidence |
|---|---|---|
| [Design D1–D7](../../audit/m0-m23/design.md) | [UI01–UI10](../Design%20Integration/README.md) | Integrated D11 and module matrix |
| [Runner, benchmarks and release](../../audit/m0-m23/platform.md) | [B01–B04](01-baseline.md), [QA08–QA09](05-release.md) | Runner transcripts, APK checks, benchmark traces |
| [PERF-1 to PERF-3](../../audit/m0-m23/performance.md) | [PF01–PF05](02-runtime.md) | Ordered results, paging tests, heap and frame deltas |
| PERF-4, PERF-5, PERF-6 | [QA01](05-release.md), [PF06–PF07](02-runtime.md) | Bounded provider, query counts and migration plans |
| PERF-7, PERF-8 | [PF09–PF10](02-runtime.md), [QA07](05-release.md), [B03–B04](01-baseline.md) | Inbox, search and comparable low-end evidence |
| [Five recovery and session findings](../../audit/m0-m23/session-data.md) | [DA01–DA05](03-data.md) | Interruption, role, time and retry fixtures |
| [Four business findings](../../audit/m0-m23/business.md) | [DA06–DA09](03-data.md) | Transaction and boundary cases |
| [Cloud findings 1–11](../../audit/m0-m23/cloud-sync.md) | [SY01–SY09](04-sync.md) | Conflict, restart, backlog and live convergence reports |
| [Five document findings](../../audit/m0-m23/documents.md) | [PF08](02-runtime.md), [QA02–QA04](05-release.md) | Layout, shares, spooler and export bytes |
| [Camera and photo findings](../../audit/m0-m23/platform.md) | [QA05–QA06](05-release.md) | Photo provider and physical scanner checks |
| Whole integrated branch | [QA09](05-release.md) | Release recommendation and residual risks |

For performance results record the journey, device, fixture, before/after SHAs, number of iterations, median, p95, heap, query count, correctness assertions and raw trace paths. Explain measurement noise and any accepted tradeoff.

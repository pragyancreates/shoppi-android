# Global constraints (apply to every work item)

Use these rules with the [ticket tracker](../../../.scratch/master-plan/map.md)
and [repository policy](../../../AGENTS.md).

1. **Animation and appearance are unchanged.** Preserve the identical slide,
   fade, spring specs, durations, travel distances, layout, spacing, copy,
   colours and paper geometry on every tab and nested destination. Optimise
   only the work behind the transition (queries, recomputation, recomposition,
   loader windows). No fade-only substitution, no shortened or dropped
   animation, no visual redesign — if a work item cannot be done without one,
   stop and escalate. Existing reduced-motion behaviour (`snap()` at animator
   scale 0) is likewise preserved.

2. **Proven vs. suspected discipline.** *Measured* = a recording/log/CI run at
   a named SHA exists. *Code-literal mechanism, runtime unmeasured* = query
   counts/shapes read from source (most data/features findings). *Suspected* =
   static hypothesis awaiting the navigation probes (H1–H7; see
   [audit-traceability.md](audit-traceability.md)). Never quote an estimate
   ("multi-second", "hundreds of MB") as a measurement. See
   [reporting.md](reporting.md).

3. **Safety invariants outrank speed.** No work item may weaken authentication,
   role checks, company isolation, Argon2 parameters, encrypted-store handling,
   transaction/outbox semantics, paise/milli-unit arithmetic, or paper geometry.
   Performance changes land in separate commits from correctness changes
   (for example refresh-anchor corrections vs. paging-generation reuse — ticket
   mapping in [audit-traceability.md](audit-traceability.md)).

4. **Owner pauses and deferred scope.** Design acceptance (UI09/D11, UI10) is
   paused by the owner until the performance/safety work closes — resumed with
   [59] and [60]. M24 (premium/billing) and M26 (Tally import) remain deferred
   behind explicit owner/upstream gates ([62], [63]); M25 follows QA09 ([60],
   entry [61]). Master merges stay with the owner. Push only to an authorized
   branch. Use synthetic fixtures; exclude live cloud writes and customer data.
   Follow the device-specific permissions and stop safeguards in
   [AGENTS.md](../../../AGENTS.md) and the [test workflow](../../verification/test-workflow.md).

5. **Web citation / parity gates.** Every behaviour-affecting work item cites
   the read-only web counterpart (path + SHA, rechecked against
   [port-ledger.md](../../port/port-ledger.md) / web `docs/port-changelog.md` at
   execution time; last consolidated reference `d722949`) and passes its named
   parity tests before timing is credited — catalog scoring order, customer
   spend predicates, CSV bytes, document geometry, and Argon2 parameters are
   parity/security surfaces, not tuning knobs. Deliberate Android deviations
   are recorded in the item's ledger row, never silent.

6. **Evidence recording.** Append results to the owning ledger
   ([audit-baseline.md](../../verification/audit-baseline.md),
   [audit-performance.md](../../verification/audit-performance.md); create
   `audit-data.md`, `audit-sync.md`, `audit-release.md` when their work starts —
   all three are currently missing under `docs/verification/`). Record journey,
   device, fixture, before/after SHAs, APK hashes, compilation mode, iterations,
   median/range, pooled frame p50/p90/p95/p99, overrun share, heap/GC, SQL
   counts, correctness asserts and raw trace paths. A plan checkbox alone is
   never evidence. Field-by-field conventions: [reporting.md](reporting.md).

[59]: ../../../.scratch/master-plan/issues/59-complete-d11-hardware-design-acceptance.md
[60]: ../../../.scratch/master-plan/issues/60-complete-integrated-release-verification.md
[61]: ../../../.scratch/master-plan/issues/61-open-m25-thermal-and-label-printing.md
[62]: ../../../.scratch/master-plan/issues/62-open-m24-premium-and-billing.md
[63]: ../../../.scratch/master-plan/issues/63-open-m26-tally-import.md

# Reporting and evidence rules

Use the [handoff template](../README.md#handoff-template) and link results from the owning ticket.

## Evidence classes (quote only the class you actually have)

- **Measured** — a recording, log, or CI run at a named SHA exists.
- **Code-literal mechanism, runtime unmeasured** — query counts/shapes read
  from source (most data/features findings).
- **Suspected** — a static hypothesis awaiting probes (e.g. navigation H1–H7;
  ticket mapping in [audit-traceability.md](audit-traceability.md)).
- Never quote an estimate ("multi-second", "hundreds of MB") as a measurement.

## Verification gate

- Identify the exact revision, checks and outcomes behind each claim. Use
  [repository policy](../../../AGENTS.md) and the ticket's acceptance criteria.
  Record skipped, missing and failed checks separately.
- The original [B01/B02 gate](../Performance/01-baseline.md) required all three
  successor jobs (JVM, expressive screenshots and benchmark APKs) plus the
  Python runner suite at the same revision. See [CI history](../History/README.md).

## What goes in the ledger

Append to the owning ledger
([audit-baseline.md](../../verification/audit-baseline.md),
[audit-performance.md](../../verification/audit-performance.md); create
`audit-data.md`, `audit-sync.md`, `audit-release.md` when their work starts).
Record: journey, device, fixture, before/after SHAs, APK hashes, compilation
mode, iterations, median/range, pooled frame p50/p90/p95/p99, overrun share,
heap/GC, SQL counts, correctness asserts and raw trace paths. A plan checkbox
alone is never evidence. Commit performance changes separately from
correctness changes.

## Condition-and-caveat rule

Historical numbers are a **condition + caveat pair**: never re-quote a figure
without its device, fixture, SHA, runner, compilation mode, and the caveat it
carried. See [historical-results.md](historical-results.md) and
[targets.md](targets.md).

## Separation and labelling

- Report flagship and low-end results **separately**, always with
  device/API/RAM/refresh/thermal/font/motion/theme and compilation mode.
- Never pool tiers (flagship/low-end, SMOKE/BASELINE, None/profile); never pool
  separately recorded guarded windows into one baseline.
- An emulator or constrained proxy used for diagnostics is labelled
  `proxy — non-gate` and never substitutes for physical gate evidence;
  physical low-end phone and tablet are release gates.
- Runner-side `recordLatency` is reported separately as automation-inclusive;
  **never subtract automation time** from a reported latency.
- Every pacing claim must **name its clock** (device ND1 request gaps vs host
  dispatch-start gaps); the two must never be mixed.

## Honesty limits on "pass" and "speedup"

- A strict verdict (e.g. paired ND1 PASS) applies **only** to the runs it
  judged; it is not a baseline, a gate closure, or production acceptance.
- Filtered/isolated direct transcripts, fake-filesystem prototypes, validation
  branches and operator-reported-only events credit no full gate and are not
  extrapolated to production.
- No significance claim from two runs per tier. Differences of 0–2 ms with
  reversed order are **no consistent speedup**; do not infer display
  presentation when refresh was not locked and frames are pooled aggregates.
- Frame counters from a single aggregate window cannot measure tap-to-content
  latency or exclude perceived stalls; a guard proves foreground state before
  a tap, not which tab was showing.

## Worktree and environment hygiene

Protected pre-existing hunks (e.g. in `WorkloadBenchmark.kt` /
`AnalyticsViewModel.kt`) are recorded by diff hash and dispositioned per hunk;
no work item overwrites or claims them. No credentials or live customer data in
reports. All PC test execution and APK builds run on hosted GitHub Actions per
`AGENTS.md`; these Guidelines authorize none.

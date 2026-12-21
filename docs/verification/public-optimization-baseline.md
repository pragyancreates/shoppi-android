# Public optimization baseline

2026-12-20 - Migration and evidence handoff

## Migration and branch mapping

Verified live public heads with `git ls-remote --heads origin`. The tested
integration heads are `master` `e776c5c` and `codex/expressive-integration`
`6ffca9c`. Validation branch heads and their private-archive revision labels
(the suffixes in the branch names) map as follows. Each delta is a public-tree
comparison against its corresponding integration, not a claim of shared Git
ancestry; public migration commits are snapshot commits.

| Validation branch (public head) | Archive revision label | Integration comparison and delta |
|---|---:|---|
| `customer-summary-0b666a2` (`428da2a`) | `0b666a2` | vs `master`: 190 files differ |
| `da01-decision-5944018` (`cf3bcb2`) | `5944018` | vs `master`: 177 files differ |
| `da05-startup-5944018` (`084b990`) | `5944018` | vs `master`: 171 files differ |
| `dashboard-coalesce-5944018` (`531d024`) | `5944018` | vs `codex/expressive-integration`: 3 files, +939/-58 lines |
| `dashboard-po-f1b90a3` (`d9e0766`) | `f1b90a3` | vs `codex/expressive-integration`: 3 files, +1,191/-59 lines |
| `invoice-autocomplete-e7e47eb8` (`a9d59b8`) | `e7e47eb8` | vs `codex/expressive-integration`: 27 files, +4,430/-244 lines |
| `invoice-paging-5944018` (`0473950`) | `5944018` | vs `codex/expressive-integration`: 16 files, +3,069/-108 lines |

DA/customer-summary comparisons are against the public master integration;
dashboard/invoice comparisons are against the expressive integration. These
counts establish explicit deltas only; they do not assert the full integration
tree is task-specific. The archive revision labels are short identifiers only.
No private archive contents, locations, or metadata are included here.

## CI and evidence limits

- Public `JVM tests` run `50638189709` - `master` at `e776c5c`, success:
  https://github.com/pragyancreates/shoppi-android/actions/runs/50638189709
- Public `JVM tests` run `50639128156` - `codex/expressive-integration` at
  `6ffca9c`, success:
  https://github.com/pragyancreates/shoppi-android/actions/runs/50639128156
- Public workflow is manual (`workflow_dispatch`), Ubuntu 24.04 / Java 21,
  Android SDK 37.1 and Build Tools 36.0.0, and runs
  `:core:model:test testDebugUnitTest` with no build/configuration cache.
  This differs from historical private validation workflow evidence: public
  runs attest only to the exact public snapshot SHAs above, not private branch
  SHAs or uncommitted probes. JVM CI does not cover device tests, screenshots,
  or benchmark/runtime behavior.
- Optimization probes currently uncommitted are not covered by either run.
  No probe result should be represented as a CI pass.

## Host-only invoice query-plan probe

`%TEMP%/opencode/invoice-eqp-27` records disposable synthetic SQLite evidence
only: SQLite 3.45.1, schema version 11, 20,000 synthetic invoices and 40,000
synthetic lines. For unfiltered, search, status, and combined cases, host
`EXPLAIN QUERY PLAN` used the company/date/invoice-number index and the
invoice-line invoice/position index; each showed a temporary B-tree for the
right part of `ORDER BY`. This is synthetic host evidence, not Room/Android
runtime or device evidence, and does not establish representative latency.

## Next gate

Step 2 (runtime performance) remains open. The target is 60 Hz, i.e. a
16.67 ms frame budget; establish comparable on-device baseline and trace
evidence before claiming improvement. Host EQP is supporting diagnostic
evidence only, not a substitute for that gate.

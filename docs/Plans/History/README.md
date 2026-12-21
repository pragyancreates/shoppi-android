# History — retained CI / device evidence index

[Ticket tracker](../../../.scratch/master-plan/map.md) · [Audit IDs](../Guidelines/audit-traceability.md) · [Results and caveats](../Guidelines/historical-results.md)

These records describe the revisions tested on December 20, 2026. The line
numbers and step labels preserve the original references.

## Index

| File | Historical source lines | Topic |
|---|---|---|
| [current-status.md](current-status.md) | 33–124 | Governing status; broken `bce2594`, successor `d959cac`, benchmark commit `5944018` |
| [ci-gate-and-build.md](ci-gate-and-build.md) | 125–150, 151–162, 192–202, 203–209, 210–222, 223–240 | §0 template, both CI attempts, successor and benchmark-commit runs |
| [device-navigation-baseline.md](device-navigation-baseline.md) | 163–191, 241–276, 277–316, 317–371 | 20-tap series; addenda 3–9 aborts, trace-free run, guarded `gfxinfo` windows |
| [paired-nd1-reviews.md](paired-nd1-reviews.md) | 566–613, 627–656, 749–777 | Paired ND1 addenda 10–12: PASS/REJECT verdicts, frozen-v5 comparison |
| [restore-and-startup-probes.md](restore-and-startup-probes.md) | 372–395, 396–416, 417–443, 464–473, 474–496, 497–525, 526–545, 546–565, 614–626, 657–677 | DA01 transcripts/decision/proof; DA05 v1–v3 and `runCurrent` fix |
| [validation-branches.md](validation-branches.md) | 444–463, 678–694, 695–716, 717–731, 732–748, 778–805 | Dashboard-coalesce, PO/invoice paging, customer summary, autocomplete, 44/44 transcript |

## Later evidence

- CI greens (`d959cac`/run 50584325823, `5944018`/run 50586075368) produced no
  accepted baseline; every device entry here ends with no green device gate.
- Ticket 01 verification landed at `1e8e53c` per the
  [verification record](../../../.scratch/master-plan/01-verification.md).
  It passed selector-reachability gates only — no frame timing, baseline or
  speed claim, no broader B03/B04 acceptance.
- `bb21b29` integrated only PO refresh ordering and single-pass
  adjustment detection; invoice paging and legacy search were never integrated.
- Isolated transcripts and JVM-only validation were never wired to production;
  historical failures stand.


# Explicitly not in this plan

- No implementation, benchmark execution, CI trigger, or phone work is
  authorized by this document itself.
- No animation or appearance change is authorized by any work item (see
  [global-constraints.md](global-constraints.md), item 1).
- **M27 does not exist.**
- Resolve scheduling conflicts using the [ticket tracker](../../../.scratch/master-plan/map.md)
  and its tickets. Earlier sequences are historical.

## Related boundaries

- Deferred / owner-gated items: M24 [62], M26 [63], M25 [61], and design
  acceptance [59]/[60] — see [global-constraints.md](global-constraints.md),
  item 4.
- Release gates vs. diagnostic proxies: physical low-end phone and tablet are
  release gates; an emulator/constrained proxy is `proxy — non-gate` — see
  [reporting.md](reporting.md) and [device history](../History/README.md).
- Tests/builds: no PC-local tests or APK builds; all through hosted GitHub
  Actions per `AGENTS.md`. These Guidelines authorize none.

[59]: ../../../.scratch/master-plan/issues/59-complete-d11-hardware-design-acceptance.md
[60]: ../../../.scratch/master-plan/issues/60-complete-integrated-release-verification.md
[61]: ../../../.scratch/master-plan/issues/61-open-m25-thermal-and-label-printing.md
[62]: ../../../.scratch/master-plan/issues/62-open-m24-premium-and-billing.md
[63]: ../../../.scratch/master-plan/issues/63-open-m26-tally-import.md

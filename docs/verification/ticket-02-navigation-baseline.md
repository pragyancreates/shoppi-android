# Ticket 02 — Dashboard and Invoice navigation baseline

**Disposition: incomplete; no performance baseline accepted.** This report
records the independently attempted pinned journeys and why they cannot be
accepted. Ticket closure and any gate decision remain with the controller.

## Revision and environment

- Ticket worktree: `ticket/02-navigation`, based on and currently equal to
  `integration/02-navigation` at `65d80d58edc57f7bc1f3c9ba2b11226565ca7226`.
- Pinned Android target: `350404318cc911be3d1e1008f37f55a0ddaa62e5`,
  SHA-256 `9bd0b600764fe2ddc69fee9edc371d02233c42708a819dd654f8076f891b4619`.
- Pinned benchmark runner: `1e8e53c1fb336a61249d637930ed26661c161969`,
  SHA-256 `19843cfc03d53ddacea886c71683965bffe737677170c059f3c94b89838e8f10`.
  The matching APKs came from hosted run
  [50730894264](https://github.com/pragyancreates/shoppi-android/actions/runs/50730894264).
  Both installed APKs were checked by the existing guarded runner before each
  attempt; no install or replacement was performed.
- Device: authorized Samsung SM-J810G, serial `5db0e007`, Android 10 / API 29,
  build `QP1A.190711.020.J810GDDU6CWH2`, 3,626,844 kB reported RAM,
  720×1480 at density 280. Battery was full and reported 23.5 °C.
- Current display mode was not locked to 60 Hz (system vote permitted up to
  120 Hz). Brightness setting was 2; animator/transition/window scale queries
  returned `null`, so 1.0 is not evidenced. Font scale was 1.1 and secure
  night-mode setting returned `2`; theme interpretation was not independently
  confirmed. These conditions do not match the complete protocol.
- Fixture requested by the navigation runner: synthetic `BASELINE`, 2,000
  items / 50,000 movements / 500 orders; zero invoices. Compilation mode was
  `None`; the runner requests exactly five measured iterations.

## Journey outcomes

| Journey / attempt | Result | Evidence and limits |
|---|---|---|
| Dashboard endpoint selector diagnostic | Passed once | The pinned diagnostic reported `OK (1 test)` and the bounded guard accepted its terminal result. This proves selector reachability in that diagnostic setup only; it is not a frame sample or J1 baseline. |
| J2 warm Dashboard → Invoice | Failed twice | Both pinned `warmDashboardToInvoiceFrames` attempts stopped in setup before measurement: the Dashboard settled-content endpoint (count + trend + greeting + label) did not appear within 45 s. No frame samples were produced. |
| J3 warm Invoice → Dashboard | Failed once | Pinned `warmInvoiceToDashboardFrames` stopped in setup for the same missing Dashboard settled-content endpoint within 45 s. No frame samples were produced. |
| J1 cold → populated Dashboard | Not run | No guarded invocation for this exact J1 endpoint is exposed by the pinned host runner. The available cold Dashboard/Invoice round-trip is not equivalent: it traces tab navigation and its Dashboard readiness contract is not the J1 endpoint. |
| J4 ten Dashboard ↔ Invoice round trips | Not run | No ten-cycle J4 method is exposed by the pinned runner. The available round-trip benchmark measures one pair, not ten. |

The first attempted run used artifacts from host run `50732230914`; its APK
hashes did not match the already installed pinned pair. The guard refused before
instrumentation. That refusal is not a device test. The exact pinned artifact
was then used for all attempts above.

Each executed instrumentation command was bounded (900 s for frame methods,
180 s for the selector diagnostic). Raw console logs remain local under the
ignored `benchmark/build/device-test-logs/` directory and are not included in
this commit. The runner returned terminal `INSTRUMENTATION_CODE: -1`; the two
frame attempts contain a JUnit failure, not a pass. After the last attempt,
`dumpsys activity processes` showed no active instrumentation. No frame JSON,
trace-derived distribution, heap/PSS series, or per-cycle metric is claimed.

## Acceptance gaps and follow-up

- The pinned frame attempts are setup failures; therefore no per-run frame
  values, pooled p50/p90/p95/p99, overrun share, latency, or cycle-1→10 heap
  evidence exists. Exactly five iterations requested by code is not evidence
  that five samples completed.
- The current directional setup uses one discarded two-transition prime per
  measured iteration. That does not establish the protocol's two discarded
  warm-up cycles. It must be corrected or explicitly dispositioned before a
  result can satisfy the ticket.
- No baseline-arm alternation, full light/dark matrix, or verified 60 Hz /
  animation-scale-1.0 condition was collected.
- H1–H7 remain **open**: these runs generated no accepted trace/counter evidence
  to promote or falsify the hypotheses. Their existing status remains
  suspected/open; no causal attribution is made.
- Empty, populated, item-isolation and movement-isolation fixture comparisons,
  PO-count/Needs Attention whole-screen readiness, instrumentation counters,
  and low-end/tablet comparisons remain outstanding. The `BASELINE` fixture
  here has zero invoices, so the J3 endpoint is the verified empty state only.
- No product UI, behavior, or motion was changed. This is a measurement/report
  update only; no local PC tests or APK builds were run.

The tracked acceptance checklist in ticket 02 remains unchecked. Do not infer
baseline acceptance or close the shared Step 2 gate from the selector diagnostic
or these failed setup attempts.

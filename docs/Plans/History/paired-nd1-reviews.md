# Paired ND1 reviews (device.md addenda 10–12)

> **Historical archive — not execution guidance.** Verbatim extraction; source
> line numbers are historical archive coordinates, not an execution order.
> Step labels ("Step N", "above"/"below") are historical labels resolved in
> [audit-traceability.md](../Guidelines/audit-traceability.md); quote numbers with
> the conditions and caveats in [historical-results.md](../Guidelines/historical-results.md).
> [Index](README.md).
>
> **Outdated results:** paired-run verdicts only. run5/full10 were REJECT, the
> two-clock attribution issue stays open, and the frozen-v5 comparison shows
> 0–2 ms differences with reversed order — no speedup, baseline or gate closure.

Dated update — paired ND1 addendum 10: smoke3 PASS, empty run4 PASS
reproduced, populated run5 REJECT; no gate closure (2026-12-20;
[device.md](../../audit/performance-2026-12-20/device.md) addendum 10,
later than the updates above, which are retained): offline review of
the `paired-*` folders at base `5944018…` only — no device commands,
builds, installs, or CI for this review, and no sensitive identifiers
recorded. **Matched v4 builds/hashes, host v3:** identical attestation
across smoke3/run4/run5 — target `471829e4…172b3`, existing runner
`FF35662B…6083` (addendum-7 pin, operator-verified externally),
patch `1ff593d3…bd36`; judge `host-nd1-strict-v3` with vendored
parser v5 (`42188C35…D658`) and capture v2. **Excluded:** smoke1/2
(reasons in device.md) — unknown input origin, credited nothing and
counted nowhere. Staging reports end at the foreign-sheet refusal
after sign-in; the guarded Back is recorded per operator report
(outside the staging report — no Back/keyevent record in any paired
file), after which prime snapshots verified a ready Dashboard.
**Smoke3 PASS** (BASELINE, prime legs 1–2 only, no window/frames;
overall 14,187 ms; capture 131,704 ms under its 600 s ceiling).
**Empty run4 PASS, independently reproduced** from its capture log:
22 matched legs (2 prime + 20 measured), all outgoing disposals
before the next request; primary `dashboard_metrics` qualified
11/11 including prime (10/10 measured) — **unchanged**; **secondary
`dashboard_four_tracked` corrected to 8/10 measured, 9/11 including
prime** (rejected on measured legs 12 and 16), still never primary.
Measured device-clock legs: Dashboard→Invoice request→content
median 63.5 ms (57–87), →draw 71 ms (64–96); Invoice→Dashboard
→content median 58 ms (37–82), →draw 92.5 ms (69–120). Its gfxinfo
aggregate (2,054 frames, 1 janky, 15/19/25/34 ms, overall 43,297 ms)
remains pooled/not per-switch. **Populated run5 REJECT**: judge v3
`ND1_OUTGOING_DISPOSAL` (leg 9), widened by independent capture
review — leg 9's outgoing disposal late (seq 168, after requests
154/161) and leg 11's outgoing disposal missing entirely (21
disposals for 22 legs); its file gfxinfo aggregate is rejected-run
evidence only, credited with nothing. Scope throughout: seq-based
boundary, no host–device clock subtraction, fresh guard per tap,
1,200 ms interval, 3 s tail. **No CI update and no gate closure** —
PASS here is the paired strict verdict for those runs only; no
baseline is accepted, no Step 2/6 set is satisfied, Steps 2 and 6
remain Open. Run5 timing note (same files): the window-tap-7 guard
took 1,922 ms immediately before the leg-9 request, after which
navigate-request gaps compress to 372 ms (leg 9→10) and 419 ms
(leg 10→11) under the 1,200 ms schedule (catch-up pattern); the
ambiguous reused-visit handling around visit 11 is not proven to
be a delay. Run6 (`paired-full-f1b90a3-populated-run6`) produced
no measurement: optimized staging refused pre-login with
`BAD_EXPECTED_COMMIT`, the capture has no ND1 lines (host-v3
`REJECT`/`ND1_EMPTY_CAPTURE`), and it is credited with nothing.

Dated update — paired ND1 addendum 11: optimized v4 empty PASS,
populated full guard-abort, seed failure operator-reported, host
tools paused unproven on phone (2026-12-20;
[device.md](../../audit/performance-2026-12-20/device.md) addendum 11,
later than the updates above, retained): offline review only, base
`f1b90a3…`, identical optimized attestation (target `85205e5a…9c88`,
runner `FF35662B…6083`, patch `1bc888c4…97ae`), host judge v4.
**Smoke7 PASS** (empty, prime only) and **full8 PASS** (empty,
22 qualified legs; primary `dashboard_metrics` 11/11 unchanged;
**secondary `dashboard_four_tracked` 4/10 measured, 5/11 including
prime**). The **independent run8 review is completed**: rejudge v4
PASS with totals identical and legs identical modulo `request_t`;
it corrects pacing gaps into two separate clocks that must never be
mixed — device-request gaps 1,035–1,290 ms and host dispatch-start
gaps 1,062–1,281 ms, both inside the predeclared [1,000, 1,400] ms
range — so the **attribution issue remains open** as a reporting
rule (every pacing claim must name its clock). **Populated smoke9
PASS** (prime only; guarded Back now file-attested with booleans
only); **populated full10 REJECT** — guard abort
(`PACING_GUARD_TOO_LONG`, 2,000 ms > 600 ms v4 limit) after 7/20
window taps, only 9 requests (`ND1_REQUEST_COUNT`). A later seed
failure at 1,230.868 s with SystemUI failure is **operator-reported
only**: no matching transcript was found in the Temp/worktree
evidence searched (zero hits for `1230.868`), so it is attributed
to no file and credited with nothing. **Host fixture v2 (46 fake
tests) and paired-diag v5 batch (137 tests) are unproven on phone
and paused** — offline-prepared folders only, no device claim taken
from either. Still no accepted baseline and no gate closure;
Steps 2 and 6 remain Open.

Dated update — paired ND1 addendum 12: populated frozen-v5 full
runs all strict PASS, no consistent speedup (2026-12-20;
[device.md](../../audit/performance-2026-12-20/device.md) addendum 12,
later than the updates above, retained): independently reviewed
offline — optimized `f1b90a3` full runs 12/17 and baseline
`5944018` full runs 14/15, POPULATED, frozen paired-diag v5 batch
transport under strict-v4 judge, each **2 primes + 20 measured,
strict PASS**. Pooled raw measured medians (n=20/direction/build,
device ND1 ms): Dashboard→Invoice content/draw baseline
**61/77** vs optimized **59/77**; Invoice→Dashboard baseline
**56/90.5** vs optimized **54/89**. **1 janky frame per window**
(frames baseline 2,092/2,106, optimized 2,088/2,100). Primary
`dashboard_metrics` applies to **Invoice→Dashboard legs only:
20/20 measured pooled per build**; primary invoice first-page rows
apply to **Dashboard→Invoice legs only: 20/20 measured pooled per
build**. Secondary `dashboard_four_tracked` (Invoice→Dashboard
legs only) **19/20 measured pooled per build**, still never
primary. Insight skips **0 in both baseline runs vs 13/14 per
optimized run** (event-count difference only). Differences are
0–2 ms with order reversed — **no consistent speedup claimed and
no display-presentation inference** (refresh not locked, frames
pooled aggregates). Baseline run15 followed smoke13 (no separate
smoke15) but ran its **own new batch preflight inside the run15
evidence folder (20/20 guards PASS**, read-only). No later paging
changes were measured in these runs. The populated comparison is
**accepted as reviewed paired evidence**; the overall baseline
gate remains incomplete — **no accepted Step 2 baseline and no
gate closure**; Steps 2 and 6 remain Open.


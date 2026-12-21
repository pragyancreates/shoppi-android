# Ticket 03 — search and scrolling · 2026-12-21

**Open.** The pinned preflight and authorized successor are separate.
Samsung SM-J810G `5db0e007` (API 29). Read-only preflight:
`pm path` followed by `sha256sum` on each returned APK path matched
[Ticket 02's 415c66e pair](https://github.com/pragyancreates/shoppi-android/blob/ec06555/docs/verification/ticket-02-navigation-baseline.md#j2-isolation-reruns--415c66ec4019d776783e21399c8ec4668bd9f6b0):
target `ba3a79add2ecab57bae3657d8b3204a943f22e3260176af7315cc0a1233e2880`,
runner `4e6ed51b5e1551144fd3b7965af87de242a67c7fb7e5549897411d1d0986f823`.
Neither matches Android `350404318cc911be3d1e1008f37f55a0ddaa62e5`.
No installation, product change or settings change.

## Independent eligibility checks

Host `1e8e53c1fb336a61249d637930ed26661c161969`, `scripts/run-benchmark-diagnostic.ps1:9–10`,
allows four diagnostics and two directional frame methods. Inspection of
the pinned Android sources gives these separate blockers:

| Journey | Evidence | Accepted samples |
|---|---|---|
| J5 | `WorkloadBenchmark.invoiceLineTyping` targets an editor suggestion. No list focus/IME segment, six keystrokes or verified final invoice row. | 0/5 |
| J6 | `catalogBeyondTwentyPages` scrolls catalog products. No five-page invoice fling, detail return, restored anchor or refresh checks. | 0/5 |
| J7 | `BenchmarkFixture` seeds the admin. No denied `VIEW_ANALYTICS` role or ten-cycle denied J4 in `TabNavigationBenchmark`. | 0/5 per control |

No journeys attempted; no failed samples, warmups, frame distributions,
overrun shares, automation timings, fallback or settled heap/GC values here.
Suppliers reference separately missing: no composed-node count or first paint.

## Attribution limits

`InvoiceListPerfTrace.publishQuery` and `InvoiceRepository.kt:1422–1435`
provide publication, attempt, returned-row and outcome probes. No trace
connects these to an input string or transition here. Returned rows cannot
establish rows scanned. The query to explain is `InvoiceDao.listForListQuery`
(nullable status/pattern, header LIKE and line EXISTS, descending date/id),
distinct from global search. No device `sqlite3` executable on PATH or
guarded plan export. No runtime query plan claimed.

The linked 415c66e J2 runs report CPU p95 48.580 ms (2,000 items /
2,000 movements) and 95.101 ms (200 / 50,000). Both counts changed;
neither is permission-off. Keep these outside pinned results.

All hypotheses remain untested here: H1 lacks CPU overlap with transitions;
H2 lacks RenderThread attribution; H3 lacks matched denied-role composition
traces; H4 lacks cycle 1/10 heap and GC correlation; H5 lacks shell
recomposition counts; H6 lacks IME layout segments; H7 lacks matched
compilation modes. See [navigation audit](../audit/performance-2026-12-20/navigation.md).

## Successor protocol (owner approved separately)

Base `ec06555`, web `d722949cc40852b50b463e843f49600ef3fd2cfd`.
No changes to business rules, visible content or animation. The query text
used by Room is shared with the benchmark's `EXPLAIN QUERY PLAN`. Logs
contain plan details and counts, excluding bind values. No local PC tests
or builds. [Skipped jobs](https://github.com/pragyancreates/shoppi-android/actions/runs/50756943089)
excluded. The J5 guard test failed parameter validation in
[job 156627318597](https://github.com/pragyancreates/shoppi-android/actions/runs/50757125068/job/156627318597)
before the new method was allowed; the overall run was cancelled.

`20b5d138adc72f3515bef704c36ef164b918de1f`:
[performance](https://github.com/pragyancreates/shoppi-android/actions/runs/50757771856)
and [JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/50757792951)
passed. Idle checked; removed only the prior synthetic pair, then verified
fresh installation with the guarded installer. Target SHA-256
`4f77321212c2c305e740dea8cad3d67f22f844ca2a17834d87724f6d8e407b2f`,
runner `242c75618d8f8b4f712b253a23c914f9fba9e3c2737f547ed5fb61ec5cbf6288`.
Do not use this build for J7: the off fixture omitted large documents.

Device preflight: USB power, 100%, 24.3 °C battery, thermal status 0,
720×1480 / 280 dpi / 60 Hz, portrait, night mode on, Samsung keyboard.
Window and transition scales 1.0; animator setting unset. No changes.
Anchor 2026-12-21. AndroidX `CompilationMode.None`, five requested samples.
Only API 29 CPU duration is available. No frame-overrun share can be
derived from CPU duration. Runner wall times include polling/input.

- J5/J6 use POPULATED (1,000 invoices). Suppliers uses BASELINE. Each series
  discards two full journeys, then samples first actions in five fresh app
  processes after login and verified setup. These are not repeated in-process
  warm interactions. J5 sends six hardware key events with the IME visible;
  keyboard opening is its own measurement. The unique match is `BINV-0042`.
- J6 verifies progress on each of five fling gestures and the selected row
  after back. A gesture is not a database page. Unchanged and edited returns
  must be distinguished; only unchanged returns are exercised here.
- Both `Role.ADMIN` and `Role.INVENTOR` have `VIEW_ANALYTICS`. J7 simulates
  denial at the benchmark Dashboard permission mapping, leaving the role,
  navigation and other permissions intact. The Dashboard readiness tag
  checks the effective permission. This control tests the Dashboard gate
  only. It cannot establish the behavior of a real restricted account.

## Samsung successor evidence — 853404f

`853404f986e3921eb122ffe1fc5d778c36a1e77e` passed
[performance verification](https://github.com/pragyancreates/shoppi-android/actions/runs/50759864467)
and [JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/50759886446).
Guarded fresh install: target `237b5d35aad4ce7157c9d4747651e154fb2b61b072f267ad47e3785fcf274365`,
runner `332acb72a8ad3f460f752eab4c46edc7e4bb25f02f5f24c33267f071ab09f50a`.
Battery 24.8 °C at install, thermal status 0. Earlier `20b5d13` typing
diagnostic excluded because the IME readiness check changed.

AndroidX interpolated percentiles of pooled CPU durations within each cell, in milliseconds
with three decimals. Links contain the individual frame values.

| J5 | Frames per run | p50 / p90 / p95 / p99 (ms) | Automation-inclusive ms, in order |
|---|---|---|---|
| [Keyboard](search-853404f/J5-ime.json) | 21,21,23,22,22 | 10.831 / 16.523 / 22.216 / 25.247 | [1484,1768,1425,1464,1439](search-853404f/J5-ime.txt) |
| [Typing](search-853404f/J5.json) | 34,34,34,30,30 | 17.140 / 55.078 / 103.550 / 125.492 | [5331,5293,5110,3639,3674](search-853404f/J5.txt) |

Last key through verified row and field: 2529,2494,2061,1527,1537 ms,
included in typing. Between each `begin=sample-search` and `end=sample-search`:
six publications, ten successful `loadAll` calls, fetched
1000,1000,1000,1000,999,999,99,99,10,1 (6207 total), returned
25 × 8,10,1 (211 total). These are materialized result rows, including
repeats. SQLite page reads and time attributable to SQL remain unknown.

Both [query plans](search-853404f/J5.txt) use
`index_invoices_company_id_invoice_date_invoice_no` on company ID,
a correlated scalar subquery using `index_invoice_lines_invoice_id_position`
on invoice ID, and a temporary B-tree for the last ordering term.
The filtered plan shows no additional search-key constraint. Step 28
can compare fetched rows per page and sort work against this evidence.

## Failed attempts and remaining checks

### Samsung follow-up, 2026-12-21

Same fresh pair, conditions and hashes as [ticket 02](ticket-02-navigation-baseline.md#resumed-samsung-measurements--2026-12-21)
at `bdd5632`. [Raw logs and CPU samples](phone-bdd5632/). Two primes, five
iterations per completed cell. Permission-on runs preceded permission-off
runs; order and thermal effects remain possible. API 29 has no overrun series.

| J7 control | On CPU p50/p90/p95/p99 ms | Off CPU p50/p90/p95/p99 ms |
|---|---|---|
| J2 return | 8.670/41.515/80.777/220.988 | 9.610/25.576/42.645/104.990 |
| J4 ten cycles | 8.901/26.535/46.042/170.985 | 9.703/25.542/37.637/76.150 |

Both off runs have lower tail CPU and higher median CPU. This warrants
investigating analytics work (H3), but permission changes both rendering
and computation. These data cannot isolate dispatcher effects.

J6 `ec380317` failed in discard after detail return: `BINV-0968` never
regained stable bounds. Suppliers `1c97d478` failed during drawer selection
in discard. The phone hierarchy placed Suppliers below the viewport; a
manual swipe inside the drawer exposed its clickable parent. Neither failed
attempt supplies timing samples. The older attempts below remain separate.

### Detail return fix · `b5d0228`

[Hosted checks and APKs](https://github.com/pragyancreates/shoppi-android/actions/runs/50821478253)
and [JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/50821501319)
passed. Fresh verified target `9f0c0df76600b141a3ee5398235df6c08df47de1b015f8907a9d0b4d4a922eb9`,
runner `54d99c353d32f8400664fdd5a3aea2411fec52fa1502fc30d2ea5391d266be26`.
Same Samsung and anchor, POPULATED, None. The first refresh after opening
detail now requests the loaded range to avoid clamping the saved position
to page one. New filters resume normal paging. This native restoration
retains the mandatory fresh snapshot and changes no financial rules.

[J6](phone-b5d0228/J6.json) completed two discards and five measured runs.
All seven [anchor displacements](phone-b5d0228/J6.log) were zero pixels.
CPU ms p50/90/95/99: 8.940/16.337/22.350/56.209. Automation-inclusive
five flings plus detail and Back: 10512,9908,9920,10153,10625 ms.
No successful before timing exists. [Suppliers](phone-b5d0228/Suppliers.log)
reached content in discard one but failed drawer selection in discard two;
exclude both from the reference.

### Suppliers reference · `6e71a24`

[Hosted build](https://github.com/pragyancreates/shoppi-android/actions/runs/50825233829),
fresh verified target `6f21c583ad535bdf88a49b4224669a59d723c50d65bee5a601a963f186a70d07`,
runner `f9090641ab7456e53e1aaef7eb20b3ac99a08859b8d38e6ba19fe224d71c9905`.
Same Samsung and anchor, BASELINE, None. After two discards, five
[first draws](phone-6e71a24/Suppliers.log) took 195.035, 195.620, 189.899,
207.710 and 204.266 ms from composition start (median 195.620 ms).
One supplier row, 77 attached content nodes each time. This small reference
does not measure large supplier lists. [Whole journey](phone-6e71a24/Suppliers.json)
CPU p50/90/95/99 ms 10.398/13.628/17.487/74.333 includes drawer gestures.
Web reference `d722949cc40852b50b463e843f49600ef3fd2cfd`; no presentation changes.

- [J6](search-853404f/J6.txt), guard `85f89284`: first discard failed
  on Back acknowledgement. Two additional 1000-row fetches followed
  `detail-return`. Anchor restoration was never established. `920daea`
  checks detail disappearance, settled list and row displacement instead.
- [Suppliers](search-853404f/Suppliers.txt), guard `008dde71`: first
  discard failed with `Drawer row did not settle: Suppliers`. No content
  measurement. The runner now attempts to reveal an offscreen destination
  in the scrollable drawer. The cause remains unconfirmed. For Ticket 55,
  retain `contentNodes` (attached active layout nodes), `supplierRows` and
  `firstContentDrawNs` separately. The latter measures composition start
  through content draw, excluding drawer navigation and node traversal.
- J7 has no measured pairs. Alternate BASELINE and ANALYTICS_OFF on one
  verified build for `warmInvoiceToDashboardFrames` and
  `dashboardInvoicePingPongFrames`. Require five iterations per cell,
  verified Dashboard permission and ten fixed-settle heap samples per
  J4 iteration. Keep [J2 isolation](ticket-02-navigation-baseline.md)
  separate: its two fixtures change both item and movement counts.
- J6 unchanged and edited returns, Suppliers, J7, and matched fixture
  reruns are **deferred — pending device availability**. The edited case
  still needs a locally editable invoice fixture. H1–H7 remain open under
  the discriminators above: repeated materialization alone cannot establish
  H1 overlap, and separate IME timing cannot establish H6 layout counts.
  No fallback aggregates. Step 2 remains open.

`920daeab37feeee9abb9ca5857832b25a3f43cbc` passed
[performance](https://github.com/pragyancreates/shoppi-android/actions/runs/50763554469)
and [JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/50763585522).
The reconciled `9ec61f6a0f8c3bc171759cb07bd3d84385ed59af` passed
[JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/50779612842);
its only differences from `920daea` are workflow commentary and agent rules.
`d29b35d` adds the phone pause. These results predate the drawer and
evidence checks in this branch.

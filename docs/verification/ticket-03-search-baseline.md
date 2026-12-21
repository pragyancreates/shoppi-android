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

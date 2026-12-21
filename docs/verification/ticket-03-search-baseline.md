# Ticket 03 — search and scrolling · 2026-12-21

**Open.** Samsung SM-J810G `5db0e007` (API 29). Read-only preflight:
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

# Ticket 12 — Dashboard and Analytics dispatcher verification

2026-12-21 · **No speedup established.** Physical checks are deferred — pending device availability. No application code, appearance or motion changed.

Android `e86c217ec595153854da0e0ef74c0220546a6fc8` passed the
[hosted JVM suite](https://github.com/pragyancreates/shoppi-android/actions/runs/50807624115).
`AnalyticsViewModelTest` covers rapid category changes with tab selection,
company replacement during supplier refresh and independent section failures.
The test scheduler verifies resulting state without measuring elapsed latency.

| Journey | What prevents a comparison |
| --- | --- |
| J1 cold Dashboard and J2 warm return | [Ticket 02 recordings](ticket-02-navigation-baseline.md) at `0332207` already include the dispatcher changes. The `415c66e` isolation runs vary the fixture. Neither provides a pre-change control. Whole-iteration CPU samples cannot isolate the first 600 ms of J2. |
| Analytics filter | Historical iQOO `7b6e5b4` sampling missed some recomputations. Separate frame histograms include a host pause and possible popup teardown. Neither links input to the first rendered result. |
| Rapid Home and return | On that iQOO build, the launcher retained focus after shell launches reported success. Tapping the actual tile restored populated content, but launcher search and hierarchy checks delayed return. Rapid focus recovery is unmeasurable with those controls. |

## Remaining paired measurements

Once ticket 02 has a baseline, pin identical instrumentation on a candidate
and a control differing only in the dispatcher change under test. Record both
SHAs, APK hashes, fixture anchor, role, device, display and compilation mode.
Collect five iterations per cell. Separate cold readiness (metrics, attention
and PO counts) from second and third warm returns. Check stable counts and
spinner flashes. Alternate 30/90 days and correlate input, worker start/end,
publication and first rendered result by generation. Report cancellations and
missing markers separately. Pre-position the launcher tile and verify both
focus transitions. Preserve raw traces, latency median/range, pooled frame
percentiles, supported overrun metrics, heap/GC and SQL counts.

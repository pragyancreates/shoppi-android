# Ticket 12 — Dashboard and Analytics dispatcher verification

2026-12-21 · **Default improved warm Dashboard return on this Samsung.**
Cold launch results were mixed. Neither range showed lower median elapsed
latency on Default. Keep the worker dispatcher to avoid blocking Main.

## Samsung comparison

SM-J810G API 29, USB power, night setting on, 2026-12-21 BASELINE
(2,000 items, 50,000 movements, 500 orders), fresh hash-verified pairs.
Benchmark only: `log.tag.ShoppiMain=VERBOSE` selects Main for Dashboard
insights and stock derivation; unset selects Default. The log tag was
restored. Threads are recorded in the logs. This isolates scheduling on
one revision per comparison, without recreating older unrelated changes.

### Dashboard · `185da99`

[Build](https://github.com/pragyancreates/shoppi-android/actions/runs/50827598065)
and [JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/50827661606)
passed. Target `416809dbbb785922d4f2fffb33204f32ca582a5443feabbe05657c21679aa7a3`,
runner `f33e7b0dc6214fa804d69544b5dbabcc4cbca11153e9ce27e7f343c14b5a7b62`.
[Frames and markers](phone-185da99/), None, two discarded primes, five
iterations per cell, in run order. Whole-iteration CPU percentiles in ms.

| Journey | p50 / p90 / p95 / p99 | Automation-inclusive observations ms |
|---|---|---|
| J2 Default | 8.636 / 39.869 / 74.578 / 247.957 | 1178,891,835,849,856 |
| J2 Main | 26.020 / 113.095 / 194.995 / 323.916 | 4125,3952,3916,3847,3832 |
| J1 Main | 6.367 / 11.210 / 16.883 / 30.690 | 26780,22651,22928,22421,26608 |
| J1 Default | 6.307 / 11.616 / 20.378 / 30.964 | 22946,22309,22276,26656,21964 |

Warm median observation fell from 3916 to 856 ms. Cold median fell from
22928 to 22309 ms but p95 rose. Run order, battery temperature (23.9–25.8 °C),
sign-in and polling limit interpretation. API 29 lacks frame overrun.
No FPS, app-only launch latency, GC, heap or SQL attribution inferred.

### Analytics and focus · `3fd2506`

Opening Analytics on `185da99` crashed with `NoSuchFieldError: BigInteger.TWO`.
Using `BigInteger.valueOf(2L)` preserves the arithmetic on Android 10.
Web reference `d722949cc40852b50b463e843f49600ef3fd2cfd`. No appearance
or motion changes. [Build](https://github.com/pragyancreates/shoppi-android/actions/runs/50833538867)
passed; [JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/50833536186)
passed on retry after Kotlin plugin resolution failed before tests.
Target `74bcf424e11b965e7033857dfc31afe21d1f8f7dbe6df70004851e55ec9ba031`,
runner `56daf346ffb2b5745514b9ff319e2ebc9caa9dec8110a09c967d8b0dc9218c63`.

[Device logs](phone-3fd2506/): J2-check seeded BASELINE and completed five
iterations. Separate warm UI series in one process, no compilation reset
between arms. Alternate 90/30 days; discard two pairs per arm. Default
generations 5–14 and Main 19–28 in `Main.log` (contains both arms).
Verified selected range and 2,000 SKUs. Median selection callback to first
ready content draw (range), ms, excluding menu interaction and presentation:

| Days | Default | Main |
|---|---|---|
| 30 | 6685 (6645–6874) | 6620 (6601–6708) |
| 90 | 6790 (6757–6810) | 6784 (6708–6815) |

For example, generation 14 started its final worker computation at 5907 ms,
published at 6852 ms and drew at 6874 ms. Investigate movement loading before
changing the dispatcher again. These sequential measurements do not isolate
database time or measure filter frame deadlines.

Both the [delayed control](phone-3fd2506/home-control.log) and
[rapid return](phone-3fd2506/home-rapid.log) verified launcher then Shoppi
window focus. The latter requested return 877 ms after starting Home,
including the focus query and no intentional delay. Total SKUs, 2000 and
Needs Attention were visible afterward. One pair cannot rule out rare ANRs.

## Earlier evidence review (before phone reconnection)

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

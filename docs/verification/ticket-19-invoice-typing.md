# Ticket 19 — invoice editor, 2026-12-22

Base `fcd741a`, web reference `d722949cc40852b50b463e843f49600ef3fd2cfd`.
The [initial regression](https://github.com/pragyancreates/shoppi-android/actions/runs/50987457723)
failed as expected. [JVM at 69329ca](https://github.com/pragyancreates/shoppi-android/actions/runs/50994377183)
passed including exact prices, payment input and draft serialization.

Samsung SM-J810G, [debug APK at 5e10a20](https://github.com/pragyancreates/shoppi-android/actions/runs/50995240161),
SHA-256 `B1F689FDD082A76F59A4167299D6CC8AF69308EDC151C69A0F69C4CDFE62D809`.
Seven editor checks passed (description, pick, quantity, model, barcode,
save and phone panel), plus three navigation checks (editor recreation,
Back persistence, detail recreation). The initial detail fixture seeded
a different database from paging. Back timed out in grouped runs at
`bd3bc24` and `69329ca`; final verification observes committed Room data
with a 45 s bound. The 500 ms debounce is verified separately in virtual time.

One synthetic 1,000-item run. Timings in nanoseconds:

| Query | Compose replacement to idle | Synchronous panel search action |
| --- | ---: | ---: |
| M | 1033995364 | 2685886 |
| M9 | 552888437 | 2671458 |
| M99 | 297474271 | 2421250 |
| M999 | 217880625 | 2152344 |

Median 425.18 ms to Compose idle (includes automation and rendering);
2.546 ms for lookup including validation and state publication. No paired
baseline, frame, heap, GC or SQL measurements. These samples cannot establish
a speedup or physical keyboard latency.

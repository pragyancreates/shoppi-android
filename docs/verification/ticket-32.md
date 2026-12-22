# PF07 — Global search, 2026-12-22

Base `1dd2e0a`, web `d722949cc40852b50b463e843f49600ef3fd2cfd`.
Android scheduling only. All permitted reads start before awaiting the combined
state. The 300 ms debounce, latest-query cancellation, section error handling,
eight-hit limits, visual design and motion are unchanged. Both current roles
allow all five sections; denied branches were reviewed statically.

The [blocked-items regression failed](https://github.com/pragyancreates/shoppi-android/actions/runs/51100221317)
on `0770d0b`. At `8d3930120d38e253754b6fb43bcb325d8dec915a`,
[JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/51102646020) and
[debug instrumentation build](https://github.com/pragyancreates/shoppi-android/actions/runs/51101634897)
passed. Fresh install on Samsung J810G `5db0e007`, APK SHA256
`19660CD7A771CBF0641977E3D972F0B3275D08C4C16BB0798952A5964533D6E9`.
GlobalSearchRepositoryTest: OK (11 tests), 121.744 s.
[Post-merge JVM passed](https://github.com/pragyancreates/shoppi-android/actions/runs/51103894721)
at `2b111fe4ef65337e9980b77338f4a2d04688c5cc`.

## Measured repository budgets

[EXPLAIN plans and raw microseconds](ticket-32-pf07.log). Added 10,000 records
per section to the small fixture, linked invoices and orders, reopened encrypted
Room with a query callback. Five alternating paired rounds per input, same APK
serial control versus concurrent reads. Each broad match returned eight per
section; misses returned zero. Each settled nonblank input used five search
SELECTs (one per permitted section). Blank and coalesced inputs skip reads.

| Input | Serial median [range] ms | Concurrent median [range] ms |
| --- | ---: | ---: |
| probe | 1508 [1504–1715] | 608 [557–17858] |
| missing | 1557 [1544–1760] | 652 [641–664] |

Concurrent section median ms, in log order (overlapping durations):

| Section | probe | missing |
| --- | ---: | ---: |
| Items | 162 | 223 |
| Customers | 314 | 360 |
| Invoices | 549 | 538 |
| Suppliers | 310 | 288 |
| Purchase orders | 605 | 649 |

Use the observed medians and SELECT counts as comparison budgets on this
fixture. The first concurrent probe took 17.858 s even after isolated reads.
Cause unresolved; repeat first-use measurements before setting a tail target.
All plans use company indexes and temporary sorting, with party primary-key
lookups for documents. No FTS decision. These timings include callback and
scheduling overhead and exclude debounce and rendering. No frame, heap, GC,
or end-to-end UI measurements.

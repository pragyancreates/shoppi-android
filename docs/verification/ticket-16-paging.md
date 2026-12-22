# Ticket 16 · Invoice SQL paging · 2026-12-22

Merge `1d0f8f7c6796fc77101d34fdb21e893c12a61593`:
[hosted JVM/Robolectric passed](https://github.com/pragyancreates/shoppi-android/actions/runs/50964839923).

Base `f6ee259c23ba93f34331b9fba4a88c2127c13548`; Samsung candidate
`80e4e837b9f4e2ca6f9114f01900f1c366067419` ([hosted APK](https://github.com/pragyancreates/shoppi-android/actions/runs/50963589244), success).
The [superseded build](https://github.com/pragyancreates/shoppi-android/actions/runs/50963277233)
was cancelled. APK SHA-256 `8DC6E1615CB95A76DDDCF9841B666218B8FA0CECC98788E3DAF37CE868059E0B`.

Web reference `d722949cc40852b50b463e843f49600ef3fd2cfd`, `useInvoices.ts`.
The DAO shares the original search, company, live-row and derived payment predicates
and orders by invoice date and ID descending. Each source counts once. Each load
uses a Room writer transaction to keep the revision, count and page consistent.
This serializes loads with writes. Temporary triggers on invoices and invoice lines
invalidate offsets at the next load, including writes for other companies. External
commits can also invalidate via `data_version`. No schema migration. Prepend uses
an exclusive boundary so different load sizes cannot overlap. Refresh anchor,
cache limits, appearance and motion unchanged. No J4 retained-heap claim.

## T2 · fresh debug instrumentation

Samsung SM-J810G API 29, 3,626,844 KiB reported, 60 Hz, battery 20.9 °C at
preflight, font 1.1, night mode yes, animator setting unset. No forced compilation.
Direct AndroidJUnitRunner `com.shoppi.data.invoice.InvoiceDeleteAndReadsTest`:
16/16 passed in 109.905 s, including equal-count reorder, exact end, line-only
search change, prepend, concurrent insert, status and search. The race accepts
either the old snapshot or invalidation; scheduler overlap is not guaranteed.
Local logs `%TEMP%/opencode/t16-50963589244/{device,timing}.log`.

## SQLCipher diagnostic

200 synthetic invoices, unfiltered, five sequential iterations in the same APK.
Full DAO reference returned 200 entities; refresh and append returned 20 each,
matching ordered IDs. Tail DAO query used offset 180. Times in microseconds:

| Operation | Samples in order | Median | Range |
|---|---|---:|---|
| Full DAO | 23526,22864,22273,19745,18357 | 22273 | 18357–23526 |
| Refresh including count | 22172,15097,16392,15516,17893 | 16392 | 15097–22172 |
| Append | 15072,13062,13138,16679,14631 | 14631 | 13062–16679 |
| Standalone count | 4356457,3190,3241,3849,3575 | 3575 | 3190–4356457 |
| Tail DAO | 12684,9625,7966,7876,7972 | 7972 | 7876–12684 |
| 20 updates before triggers | 44281,41399,42636,41367,40078 | 41399 | 40078–44281 |
| 20 updates after triggers | 47674,45404,43369,42917,45931 | 45404 | 42917–47674 |

The first standalone count coincided with a database keying log; attribution
is uncertain. Median batch writes took 4.005 ms longer after installation.
Fixed order, warmup and connection setup limit causal inference. Counts describe
materialized results. SQLite can still scan for COUNT, filtering, sorting and
OFFSET. Internal row visits, disk reads, frames, heap/GC, tablet and end-to-end
performance were unmeasured. No overall speedup claimed.

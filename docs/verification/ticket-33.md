# PF09 — Notification history, 2026-12-22

[Post-merge JVM suite passed](https://github.com/pragyancreates/shoppi-android/actions/runs/51113682694)
on `master` at `f8457336d08fc3d119c768dc14d232069020fb5b`.

Base `be2b2bfd408bf5d833e42658f9735a0e67bb8f51`. Web reference
`d722949cc40852b50b463e843f49600ef3fd2cfd`, `NotificationCenter.tsx` TAB_FILTER.
The four filters, company badge, single empty state, row appearance and motion
are unchanged. Room owns ordered pages (40 rows, initial request 120, cache
target 200); the selected tab keeps one cached generation until switched.
Room invalidates on writes. The company unread count is independent. No
retention, generation, index or schema change.

## Physical checks

Samsung SM-J810G `5db0e007`, fresh debug instrumentation installs, one class at
a time. At `efb160c`, [JVM passed](https://github.com/pragyancreates/shoppi-android/actions/runs/51108794798)
and the [APK build](https://github.com/pragyancreates/shoppi-android/actions/runs/51106987110)
passed on retry after plugin resolution failed. Initial device runs failed
one tail assertion (Room backfills a refresh) and three screen waits. The
tail now requests five rows; UI checks await asynchronous content with a
30-second bound. The host also observes the cache identity across rapid tab switches.

- `781773d0a20f731405881817c5dafce7ba83e7d2` [data APK](https://github.com/pragyancreates/shoppi-android/actions/runs/51109987267)
  SHA256 `213BC158EEEC99CD4C0D4A655207C604D29F74C679949EA1CED56F06E48A20D0`.
  NotificationRepositoryTest 9/9, 73.696 s. Data code unchanged through merge.
- `89e91d823f2e865e9576dceb412f0b69b7a7fdd2` [dashboard APK](https://github.com/pragyancreates/shoppi-android/actions/runs/51111600743)
  SHA256 `753E59606DA4E8816899CA362E73DDA1906C1A08C2B1382140830C13F76D2D12`.
  NotificationsScreenTest 7/7, 118.84 s. Tabs, empty state, badge, mark-all,
  navigation, dismissal, preferences and retry semantics passed.

## Measured limits

Encrypted fixture: 10,000 same-time system rows, half unread, four generated
stock/PO alerts. Verified descending insertion order across the first 80,
oldest five retained, concurrent deduplication, one regenerated alert after
mark-read, 5,004 unread and empty Unread after mark-all.

One passing run, logcat `Ticket33`: `twoPagesNs=4684790102 markNs=4760052 regenNs=36428281`.
The 4.685 s measures two fresh DAO refreshes (offsets 0 and 40), including
source creation and counts. It does not measure a warm append or screen latency.
Large-history reads remain expensive; profile sorting and counts before
choosing an index. No matched baseline, speedup claim, frame trace, heap/GC,
SQL statement trace or screenshot comparison. Local instrumentation output:
`%TEMP%\opencode\t33\data2.txt` and `ui2.txt`.

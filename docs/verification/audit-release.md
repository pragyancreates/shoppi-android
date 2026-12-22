# Release verification

## QA07 — Notification writes (ticket 34), 2026-12-22

Base `89d6cddf13a87206fe4d5f748f71c63f1be7b6dd`. Web
`d722949cc40852b50b463e843f49600ef3fd2cfd`: `NotificationCenter.tsx`
routes immediately; `NotificationPreferences.tsx` saves explicitly. Android
retains its existing immediate per-toggle save and success copy. The extra
Room read before each save protects unrelated fields after a failed edit.
Retry repeats the write only. Errors wait in the ViewModel while the host
is away. [PF09](ticket-33.md) paging, count, generation, row styling and
motion are unchanged.

At `f92e5da9c814c87bc62662e58028312d407859d3`, the initial [APK](https://github.com/pragyancreates/shoppi-android/actions/runs/51117371152)
(`F4417167DBE3E8BB390B0FF32DCC41E732F7E0C4B99C450095E36B350D71B5F0`)
passed 8/8 in 127.359 s. [JVM failed](https://github.com/pragyancreates/shoppi-android/actions/runs/51118860938)
on the raw dialog rule. Switched to ShoppiAlertDialog with its own polite region.

At `3a73f427899d67c6921623d32feec2185eacf7f4`:

- [JVM passed](https://github.com/pragyancreates/shoppi-android/actions/runs/51128130565).
  Injected read, mark-all, dismiss and save failures; checked retry, immediate
  navigation without replay, generation count, delayed FIFO saves, rollback,
  mixed success and failure, and a new ViewModel over the same fake store.
- [Debug APK](https://github.com/pragyancreates/shoppi-android/actions/runs/51126854668)
  SHA256 `3F511F35EB615BFD68907853CD793D31574A4421067C542309F9FDFF9E924121`.
  Samsung J810G `5db0e007`, fresh install each run, encrypted five-row fixture,
  `NotificationsScreenTest` 8/8 in 153.575 s. Includes one polite region on
  injected dismiss failure, successful retry, navigation and sheet reopen.
  Local logs: `%TEMP%\opencode\qa34{,b}\device.log`.

Limits: no full OS process-kill test, manual TalkBack audio check, visual
baseline comparison or performance measurement. Pending writes are scoped
to the ViewModel; only committed settings survive process death.

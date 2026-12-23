# Ticket 53 — transactional business writes

Post-merge `6005feab48059650ad9ee490bb9e3ac987eaa418` (includes ticket 48):
[integrated gate passed](https://github.com/pragyancreates/shoppi-android/actions/runs/51348248207).
GitHub Actions built the data and database instrumentation APKs and passed
`:core:model:test testDebugUnitTest :app:check`.

## Samsung follow-up — 2026-12-23

On J810G `5db0e007`, `6005fea` passed 7 DAO tests but failed 1 of 183
data tests: a PO edit returned the old 5,000 paise instead of 3,500.
`7549a406d2904482adeeb72fc85241deaa8b153f` flushes the new, edited and
removed lines before reading active totals. It adds a hosted regression
test. [Integrated gate passed and built both APKs](https://github.com/pragyancreates/shoppi-android/actions/runs/51357020901).

Fresh installs of those APKs, sequential AndroidJUnitRunner groups, **190/190**:
PO write/receive 33, invoice 44, receipt 30, party 43, category/voucher 33,
PO DAO 7. Checked connection, wakefulness and idle state before runs and
verified the runner exited. Raw logs and XML derived from per-test runner
statuses are local in `.scratch/t53-phone-7549a40/`. This is targeted device
coverage; statement counts below are hosted measurements.

Measured on hosted GitHub Actions at `911f222d1e21138499f7d3b4d1c83e93f083570e`
([JVM suite passed](https://github.com/pragyancreates/shoppi-android/actions/runs/51345985511)).
`BusinessWriteTest` uses Robolectric API 34 and in-memory Room. Each cell counts
application SQL executions including Room `SELECT changes()` probes, excluding
transaction control, invalidation bookkeeping, setup and verification. The last
column counts business reads (including WITH) at each size.

| Operation | 1 | 10 | 50 | 200 | Business reads |
|---|---:|---:|---:|---:|---:|
| Invoice save | 18 | 54 | 214 | 814 | 6 |
| Invoice delete | 16 | 34 | 114 | 414 | 6 |
| Receipt create | 19 | 55 | 215 | 815 | 10 |
| Receipt reverse | 14 | 41 | 161 | 611 | 6 |
| PO create | 9 | 27 | 107 | 407 | 5 |
| PO receive | 25 | 88 | 368 | 1,418 | 8 |

Invoices use one tracked item repeated with one serial per line; receipts
allocate across distinct one-line invoices; PO lines repeat one item at
different costs. The outbox fixture has no cloud-company provider. Room list
writes reuse statements but execute once per row. The `changes()` counts are
one per invoice operation, N per receipt operation, zero for PO create and
N+2 for PO receive. Reads split above 900 distinct keys for SQLite bind limits.
These are post-change counts; no baseline timing or SQLCipher speedup is claimed.

Checks cover forced late outbox failure and rollback, stock restoration,
allocation reversal, last-cost wins, outbox counts, the first gap in a set
of 1,000 occupied numbers, padding across 999, malformed PO numbers and
server restamping. Category and supplier cascades use list updates in their
original transactions.
No UI, motion or schema changes.

Web reference `2533a26c11167bf1182f448e7d65c46a3e982e55`, migrations
00042–43 and 00046–47. Android keeps local-first allocation under the
transaction lock: invoice/receipt numbers skip occupied candidates from
the stored sequence using one recursive query. PO allocation reads the live
maximum each time so server changes take effect immediately. It accepts the
existing Android parser's optional `/Rdigits` suffix for compatibility;
the web PO header RPC counts plain `PO/n` numbers. Outbox order and full
snapshots remain available for replay.

Earlier runs: [APK only](https://github.com/pragyancreates/shoppi-android/actions/runs/51342857715)
and [intermediate JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/51343358552)
were superseded and cancelled. [Integrated run](https://github.com/pragyancreates/shoppi-android/actions/runs/51343940300)
at `cd65680` built both instrumentation APKs and failed two assertions that
counted Room `changes()` probes as table reads. The passing revision records
both categories separately and includes both in totals.

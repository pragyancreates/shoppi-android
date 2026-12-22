# Ticket 18 — customer balances and buyer lookup

Base: `266fe54d2662847127bcc11db79a7ef35435c499`. The grouped candidate adapts
`e7e47eb8` from the earlier validation checkout. Its historical compile run
provides no measurements here. Ticket 03's historical baseline and API 31+
frame overrun comparisons remain open.

## Behavior decision

Read-only web revision `d722949cc40852b50b463e843f49600ef3fd2cfd`:

- Migration 00030 sums positive linked invoice balances. Android keeps
  collectable app invoices separate from imported Tally history. Only
  live opening allocations on live receipts reduce opening debt, floored at zero.
- Migration 00056 and `app.customers.tsx` join stats by normalized buyer
  name, with a current-balance fallback. Following the existing Android
  section 11 contract, linked sales follow the party ID through renames;
  only unlinked sales use matching stored name keys. All sources contribute
  spend and order count. Missing sales yield zero. This avoids assigning
  somebody else's linked sales to a reused name or treating debt as spending.
- Customers retains `rankCustomers` and default spend ordering.
  `ReceiptForm.tsx` uses name/phone substrings capped at 20. Both Android
  fields update immediately; only the latest edit applies after 275 ms.
  No production composable, animation, or theme changes.

## Verification scope

Count SQL statements on a fresh in-memory Room connection using a synchronous
callback around invoice customer lookup. Count the list separately, and use
`customerById` as a positive control for individual queries. Compare directory,
paging and lookup summaries on a separate encrypted store. The static-data
comparison does not cover writes between statements. Party observation still
refreshes on party changes; receipt-only changes may require a fresh load.
Each page still processes the full candidate list.

Screen checks use real ViewModels with synthetic data and Compose semantics.
Elapsed times include automation and idle waits. They cannot isolate keyboard,
frame or database time. Virtual time checks isolate the application delay.

## Run history — Samsung SM-J810G, API 29

- `9efceea3c8a48a2ddef30573563207625ae64eb3`: [cancelled APK build](https://github.com/pragyancreates/shoppi-android/actions/runs/50976366632);
  [retry failed](https://github.com/pragyancreates/shoppi-android/actions/runs/50976967698)
  compiling the new grouped DAO assertion before implementation. The original
  four reads per customer (8,000 at 2,000) remain a source count.
- `01b4f2c0c4f046b6a101fd6cbc8060af1c566c7e`: [both search timing tests failed](https://github.com/pragyancreates/shoppi-android/actions/runs/50976547641)
  on immediate application, as expected.
- `21dce593ba6a30582ed7a1d1a6fbc1ba8a3cd0c4`: [APK built](https://github.com/pragyancreates/shoppi-android/actions/runs/50976591148).
  Fresh install, `PartyInvoiceDebtTest`: 8/9 passed, including encrypted
  agreement. Count test failed: one list and three grouped queries at both
  sizes, plus four unclassified callbacks at 10 and three at 2,000. The
  revised counter excludes transaction control and Room invalidation tracking
  and still fails on unknown application reads.
- `435cfd83d21682d41773f75a87a52a6bdd32bed2`: [JVM passed](https://github.com/pragyancreates/shoppi-android/actions/runs/50976852841);
  [feature APKs built](https://github.com/pragyancreates/shoppi-android/actions/runs/50976853090).
  Each of three Samsung runs passed with a fresh install. At 2,000 synthetic
  customers the elapsed times from Compose text replacement through the
  field assertion and then the displayed target were 2,050 / 2,083 ms
  (`directorySearchAtScale`) and 1,648 / 1,679 ms (`paymentSearchAtScale`).
  One sample each; the assertions can run after the results have applied.
  `searchMarksOnlyTheSimilarMatch` also passed. No instant pixel response
  or measured speedup is inferred. The hosted scheduler tests check the
  immediate state update, unchanged results through 250 ms and latest-only
  publication by 300 ms; the configured delay is 275 ms.
- `de02c5aaf8c083aade682831189328d9699f5420`: [JVM passed](https://github.com/pragyancreates/shoppi-android/actions/runs/50977946536);
  [data APK built](https://github.com/pragyancreates/shoppi-android/actions/runs/50977946464).
  Fresh Samsung install: `PartyInvoiceDebtTest` passed 9/9 in 73.46 s,
  including linked/unlinked encrypted agreement and the individual-read
  control. Room callback results:

  | Customers | List | Opening | Invoice debt | Spend + orders | Individual | Other | Total |
  |---:|---:|---:|---:|---:|---:|---:|---:|
  | 10 | 1 | 1 | 1 | 1 | 0 | 0 | 4 |
  | 2,000 | 1 | 1 | 1 | 1 | 0 | 0 | 4 |

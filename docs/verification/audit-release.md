# Release verification

## QA04 · ticket 35 · physical document baseline

Measured 2026-12-22. Use [the archived set](qa04/) for tickets 36/37.
Production base `f49570cfe2bf54ea438da3d094370b5d8ef8fc68`; test harness
`0e293d8a4467387a746adf999d2d5afe56683809`; raw capture commit
`b631a1ce0a6d0ca218628d55ed48cf011b86c9ed`. Web HEAD
`d722949cc40852b50b463e843f49600ef3fd2cfd` (reference only).
No product logic, preview, appearance or motion changes.

Samsung SM-J810G `5db0e007`, API 29, font scale 1.1, fresh debug installs,
default compilation, Asia/Kolkata fixture timezone. One direct AndroidJUnitRunner
run of `com.shoppi.app.documents.DocumentRasterTest`, exit 0,
[OK (1 test)](qa04/device.log), runner idle afterward.
[Hosted APKs](https://github.com/pragyancreates/shoppi-android/actions/runs/51132173884/attempts/2)
passed on retry after Kotlin plugin resolution failed.
[JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/51132562495)
passed on the harness SHA.

SHA-256:

- app `da3c403132295241baf41ea4e2c24c069f862837eb41ad41c6302fdd30c925e7`
- androidTest `7ad448f39fc1c89dc0cebaced4f9ccb1426588a075d088ae9c594af305739062`

Each pair below is fixture 0 (small) / 1 (long and crossing page boundaries).
Totals are INR read from the generated PDFs. PNG suffixes start at page 1.

| Prefix | Pages | Totals | Stress case |
|---|---|---|---|
| invoice | 1 / 5 | 9,439.50 / 94,399.50 | 30 multiline rows, long address |
| receipt | 1 / 2 | 1,000.00 / 340.00 | 34 allocations, long customer, blank contact fields |
| statement | 1 / 3 | 1,250.00 / 54,700.00 | opening only / 60 invoices including 64-character number |
| purchase | 1 / 2 | 118.00 / 1,00,04,602.00 | 40 rows, long SKU and names |
| daybook | 1 / 2 | debit 1,180.00 / 1,00,09,922.50; credit 0.00 / 19,005.00 | 44 vouchers, long particulars |

Android PdfRenderer display mode, white background, two pixels per point.
Receipt 420 × 595 pt; others 595 × 842 pt.
[Hosted extraction](https://github.com/pragyancreates/shoppi-android/actions/runs/51134389793)
verified dimensions, text presence and nonblank raster coverage. [Bounds](qa04/bounds/)
contain Poppler word boxes in points from top left and SHA256SUMS for the
original PDFs and PNGs. Some currency glyphs extract as `?`; use PNGs for glyph
appearance. Compare new captures separately against the pinned images, page
sequence, totals and boxes. Preserve these originals even for known defects.
PDF metadata may vary across captures.

This records current output on one phone. It does not certify clipping-free
layout, preview parity, print spooler behavior or performance. No timing,
memory or frame comparison. Robolectric intercepted requests and closed-document
errors contribute no evidence to this set.

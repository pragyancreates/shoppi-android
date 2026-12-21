## Ticket 15 — Invoice search, 2026-12-22

From `ee8ca24`, production change `cab1ee6`. Web `d722949cc40852b50b463e843f49600ef3fd2cfd`
(`app.invoices.tsx`) echoes text and filters resident rows. Android keeps the
echo synchronous and delays starting storage work by 300 ms. No changes to
matching, order, visuals, motion, resume policy or SQL. The paging cache now
shares the latest flow so abandoned pagers can stop.

Hosted JVM: [b462a32 plugin resolution failure](https://github.com/pragyancreates/shoppi-android/actions/runs/50866684739);
[4f5bffa both regressions reproduced](https://github.com/pragyancreates/shoppi-android/actions/runs/50866981206);
[cab1ee6 passed](https://github.com/pragyancreates/shoppi-android/actions/runs/50868460260);
[630ce0f passed including late page and displayed order](https://github.com/pragyancreates/shoppi-android/actions/runs/50871855093).
[First APK dispatch skipped](https://github.com/pragyancreates/shoppi-android/actions/runs/50868460363).
Temporary branch allowlist and probe changes reverted.

Samsung SM-J810G API 29, fresh verified pairs, POPULATED 1,000 invoices,
anchor 2026-12-21, CompilationMode.None, IME open before timing. Two discards
then five fresh-process samples per successful series. Both passed AndroidJUnitRunner
`OK (1 test)` and ended idle. Every measured endpoint verified `v-0042` and
only `BINV-0042`. Times include automation. CPU frame percentiles are pooled
p50/p90/p95/p99 in ms. Overrun unavailable; heap/GC, physical reads, per-key
render latency and visual comparison unmeasured. Local Perfetto traces under
`%TEMP%\opencode\ticket15\{paced,burst-traces}`. APK hashes below: target / runner.

- [1e8c2e8 standard J5](https://github.com/pragyancreates/shoppi-android/actions/runs/50869851988)
  [counters](ticket-15-paced.txt), [frames](ticket-15-paced.json).
  5273,3818,4842,5292,5279 ms (median 5273, range 3818–5292);
  CPU 16.809/44.548/50.032/110.337. UiDevice pauses allow 6,5,6,6,6
  settled publications and 10,9,10,10,10 loadAll calls including additional
  pages for broad matches. [853404f reference](ticket-03-search-baseline.md)
  had six publications and ten loads each. No general speedup claimed.
  `0d4892f808c53c6423fc733b9b80919f899ec91e26fd1726f6ec0feca9ebd4fa` /
  `74030a7bc1c7c875ca624959c63d5ff8ca6cd35484c1c73a7d36414f491ece49`.
- [da0afa8 asynchronous key injection](https://github.com/pragyancreates/shoppi-android/actions/runs/50873340807)
  failed in discard: no target row within 30 s, zero samples accepted.
  `7b5c48a65cd1a77404b2f16451b05286d0aeba06595d4addee87a29433dd0afa` /
  `b173f76574963ca662c7805b14fe5b94c1f5ef059f44f749cb965739c22e9302`.
- [3ea9574 burst J5](https://github.com/pragyancreates/shoppi-android/actions/runs/50875511656)
  [counters](ticket-15-burst.txt), [frames](ticket-15-burst.json).
  Android `input text v-0042` avoids inter-key idle waits. **One publication,
  one loadAll, one fetched and returned row in every burst**. 1922,3005,2058,
  1920,1980 ms (median 1980, range 1920–3005); CPU 14.993/43.436/47.274/49.617.
  Different input cadence precludes direct timing comparison. Ticket 03 remains open.
  `94a40b723155d1267670e3e53d0e6634ac88834321b0d5674ece5093c8ecd445` /
  `fd4e3dd8cb529aeda93dbe9387aea696124774d54c10f213e3fbd39139f8c9d0`.

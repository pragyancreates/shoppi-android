# Ticket 13 — Dashboard and Invoices warm returns

Base `f43077f`, candidate `2f51ec1d6c595a6546509658ec7d9f6b9fd5f47b`.
Hosted `:core:model:test testDebugUnitTest` on 2026-12-21:

- [9b54694 failed](https://github.com/pragyancreates/shoppi-android/actions/runs/50840857950):
  the original refresh dropped ready counts during a suspended read.
- [ff67f17 failed](https://github.com/pragyancreates/shoppi-android/actions/runs/50842151541):
  content was absent after one scheduler frame. The revised test checks the
  first committed composition and separately checks settled semantics.
- [2f51ec1 passed](https://github.com/pragyancreates/shoppi-android/actions/runs/50843617199):
  both loading labels during unresolved access, content on the first composition
  after disposal with a retained account, retained then refreshed counts, and no
  new insight clock read on unchanged dismissal unions. Room and scope tests
  cover inactive, deleted, wrong-user, changed-role and wrong-company cases.

Web `d722949cc40852b50b463e843f49600ef3fd2cfd`, `src/hooks/useDismissedInsights.ts`:
preserve user/company/kind scoping and additive dismissals. Android observes
the active account and first live company together for the unlocked shell so
revocation or reassignment invalidates retained access. A mismatch locks the
session; after two retries an observer failure leaves the tabs unavailable
until shell recreation. This stricter company check prevents a moved user
from inheriting the previous company's data. Feature loading, shimmer and
navigation motion code are unchanged.

**Deferred — pending device availability:** actual J2/J3 navigation, visual
and motion verification and matched first-600-ms frames. Robolectric exercises
the shared gate with synthetic content. [Ticket 02](ticket-02-navigation-baseline.md)
has whole-iteration successor samples only. No new APK, traces, frame/overrun,
heap/GC or SQL measurements. H1 remains untested.

# Contributing

Thanks for considering a contribution. Keep changes focused, follow the existing Kotlin and Compose conventions, and include tests for behavior changes where practical. Avoid unrelated cleanup and do not commit generated build output, local configuration, credentials, or private/user data.

## Local setup and checks

Use the setup in [README.md](README.md). Before proposing a change, run relevant checks locally, for example:

```shell
./gradlew :core:model:test testDebugUnitTest
```

On Windows, use `gradlew.bat`. The repository's GitHub Actions JVM workflow is manually dispatched; do not assume that pushing a change runs CI. Screenshot baselines are absent from this snapshot, so visual checks requiring them are not currently reproducible from the repository alone. State clearly which checks you did and did not run; do not claim unverified checks passed.

## Proposing a change

Use the repository's GitHub pull-request flow if one is enabled for your copy. Explain the problem, summarize the change, and provide relevant test results. Keep reports and examples sanitized: never include access tokens, passwords, signing material, real customer data, or private identifiers.

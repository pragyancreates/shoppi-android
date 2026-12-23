# Ticket 46 — integrated verification

Tested `master` at `9fc645aeb76c52a3559e61de48f078bbd29cd602` on 2026-12-23.
[Hosted run 51316498611](https://github.com/pragyancreates/shoppi-android/actions/runs/51316498611)
passed `:core:model:test testDebugUnitTest :app:check` and built both debug
instrumentation APKs with `integrated_gate=true`.

Samsung SM-J810G `5db0e007`, fresh installs, one full run per package.
The hosted builds replaced the local Gradle build step. Used `adb -s 5db0e007
shell am instrument -w <package>/androidx.test.runner.AndroidJUnitRunner`
directly. Logs are local under `%TEMP%/opencode/t46-master/`.

| Package | Result | Runner seconds | Log |
| --- | --- | ---: | --- |
| `com.shoppi.database.test` | 74 passed | 142.326 | `database.log` |
| `com.shoppi.data.test` | 667 passed | 5,332.293 | `data.log` |

Both runs continued beyond their foreground shell waits and returned `OK`.
No active instrumentation remained afterward. APK SHA256:

- Database: `9068E94DFF061A2CFA5DB318585357F90F6F3C3ADF7FE4795A529CA25993CB21`
- Data: `E6FFC5F3DA3E4F540400D3DDF26B195C7E73E54F0F8BC96EAFA2222A0D5FD9E3`

See [DA09](audit-data.md#da09--financial-value-limits-ticket-46) for the
fixtures, web revision and limits of this verification.

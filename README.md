# Shoppi for Android (In Active Development Phase)

Shoppi is a native Android application written in Kotlin with Jetpack Compose. This repository is a sanitized source snapshot; it may not include internal planning material, configuration, or visual test baselines.

## Build locally

Install Android Studio with an Android SDK, Git, and a compatible JDK (21 is used by the repository's JVM workflow). Open this directory in Android Studio or use the Gradle wrapper. On Windows PowerShell:

```powershell
$env:JAVA_HOME = "<path-to-your-jdk>"
# If Gradle cannot find the Android SDK, create local.properties in the repository root:
# sdk.dir=<path-to-your-android-sdk>
.\gradlew.bat :app:assembleDebug
```

On macOS/Linux, use `./gradlew` (make it executable with `chmod +x gradlew` if needed). Do not commit `local.properties` or put credentials in source control. Features requiring service configuration may not work without separately authorized local configuration; do not add secrets to this snapshot.

## Tests

Run JVM tests locally with `./gradlew :core:model:test testDebugUnitTest` (use `gradlew.bat` on Windows). The included GitHub Actions JVM workflow is manual-dispatch only; a push does not automatically run it. Screenshot/visual baselines are not included, so screenshot verification may require separately approved setup and regeneration.

## Contributing and security

See [CONTRIBUTING.md](CONTRIBUTING.md) for change and testing guidance and [SECURITY.md](SECURITY.md) for safe reporting. No license has been selected for this repository; do not assume these files grant permission to redistribute or reuse the code.

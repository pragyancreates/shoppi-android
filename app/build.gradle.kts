import org.gradle.api.tasks.testing.Test
import java.util.Properties

// M22 T1: cloud config is read defensively from the gitignored root
// local.properties. Missing file/keys yield empty strings (fail-closed).
// No real values are ever hardcoded here or printed by the build.
val cloudLocalProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
fun cloudProperty(key: String): String = (cloudLocalProperties.getProperty(key) ?: "").trim()
fun buildConfigString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.roborazzi)
}

// Real release signing: never fall back to the debug key for production builds.
// Credentials are read from Gradle properties (-P...) first, then env vars.
fun signingValue(name: String): String? =
    (project.findProperty(name) as? String)?.takeIf { it.isNotBlank() }
        ?: System.getenv(name)?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingValue("SHOPPI_RELEASE_STORE_FILE")
val releaseStorePassword = signingValue("SHOPPI_RELEASE_STORE_PASSWORD")
val releaseKeyAlias = signingValue("SHOPPI_RELEASE_KEY_ALIAS")
val releaseKeyPassword = signingValue("SHOPPI_RELEASE_KEY_PASSWORD")
val hasReleaseSigning = listOf(
    releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword
).all { it != null }

// Only require credentials when a release build/bundle task is actually requested,
// so local debug and benchmark builds keep working without any secrets.
val releaseTaskRequested = gradle.startParameter.taskNames.any { taskName ->
    val simple = taskName.substringAfterLast(":")
    (simple.startsWith("assemble") || simple.startsWith("bundle") ||
        simple.startsWith("install") || simple.startsWith("publish")) &&
        simple.contains("Release", ignoreCase = true)
}

if (releaseTaskRequested && !hasReleaseSigning) {
    throw GradleException(
        "Release signing credentials missing. Provide SHOPPI_RELEASE_STORE_FILE, " +
            "SHOPPI_RELEASE_STORE_PASSWORD, SHOPPI_RELEASE_KEY_ALIAS and " +
            "SHOPPI_RELEASE_KEY_PASSWORD as Gradle properties (-P) or environment " +
            "variables to build a release variant. Debug and benchmark builds do " +
            "not require release signing credentials."
    )
}

if (hasReleaseSigning && !file(releaseStoreFile!!).exists()) {
    throw GradleException(
        "Release signing keystore not found at: $releaseStoreFile. Check " +
            "SHOPPI_RELEASE_STORE_FILE."
    )
}

android {
    sourceSets["test"].kotlin.srcDir("src/documentFixtures/java")
    sourceSets["androidTest"].kotlin.srcDir("src/documentFixtures/java")
    namespace = "com.shoppi.app"
    compileSdk = 37
    compileSdkMinor = 1

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword!!
                keyAlias = releaseKeyAlias!!
                keyPassword = releaseKeyPassword!!
            }
        }
    }

    defaultConfig {
        applicationId = "com.shoppi.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "SUPABASE_URL", buildConfigString(cloudProperty("SUPABASE_URL")))
        buildConfigField("String", "SUPABASE_ANON_KEY", buildConfigString(cloudProperty("SUPABASE_ANON_KEY")))
        // M22 T8: public OAuth Web Client ID. Blank default hides the Google
        // button (fail-closed); never hardcode a real value here or in sources.
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", buildConfigString(cloudProperty("GOOGLE_WEB_CLIENT_ID")))
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Signed only with the real release config (never the debug key).
            // The config exists only when all release credentials were supplied.
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // Release optimization with a separate Android sandbox and no live cloud credentials.
        create("benchmark") {
            initWith(getByName("release"))
            applicationIdSuffix = ".benchmark"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            buildConfigField("String", "SUPABASE_URL", "\"\"")
            buildConfigField("String", "SUPABASE_ANON_KEY", "\"\"")
            buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"\"")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

dependencies {
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:data"))
    implementation(project(":core:database"))
    implementation(project(":core:scanner"))
    implementation(project(":feature:auth"))
    implementation(project(":feature:onboarding"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:catalog"))
    implementation(project(":feature:parties"))
    implementation(project(":feature:invoices"))
    implementation(project(":feature:receipts"))
    implementation(project(":feature:ledgers"))
    implementation(project(":feature:daybook"))
    implementation(project(":feature:purchaseorders"))
    implementation(project(":feature:dashboard"))
    implementation(project(":feature:analytics"))
    implementation(project(":feature:cloud"))
    implementation(libs.datastore.preferences)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    ksp(libs.kotlin.metadata.jvm)
    implementation(libs.hilt.navigation.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.profileinstaller)
    // M23 T8: WorkManager background sync (version pinned in libs.versions.toml).
    implementation(libs.androidx.work.runtime.ktx)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(project(":feature:auth"))
    testImplementation(project(":feature:onboarding"))
    testImplementation(project(":feature:settings"))
    testImplementation(project(":feature:catalog"))
    testImplementation(project(":feature:dashboard"))
    testImplementation(project(":feature:analytics"))
    testImplementation(project(":feature:cloud"))
    testImplementation(project(":core:scanner"))
    testImplementation(libs.androidx.paging.compose)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.turbine)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.work.testing)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.truth)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
}

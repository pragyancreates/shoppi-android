plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.shoppi.feature.dashboard"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        // The app benchmark variant selects this build type directly. Keep
        // probes out of both ordinary debug builds and production release.
        create("benchmark") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "DASHBOARD_PERF_PROBES", "true")
        }
        debug {
            buildConfigField("boolean", "DASHBOARD_PERF_PROBES", "false")
        }
        release {
            buildConfigField("boolean", "DASHBOARD_PERF_PROBES", "false")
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
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // api: DashboardViewModel's public constructor exposes
    // DashboardRepository/NotificationRepository; the app graph wires
    // against them (daybook/purchaseorders precedent).
    api(project(":core:data"))
    // CompanyCustomPresetEntity surfaces via CustomPresetRepository
    // in DashboardHost (daybook precedent).
    implementation(project(":core:database"))
    // T9 insight cards (ReorderSuggestionCard/AnomalyAlertCard) hosted
    // by the dashboard sections; analytics must not depend back.
    implementation(project(":feature:analytics"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.paging.compose)
    androidTestImplementation(libs.androidx.paging.testing)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.android)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.turbine)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.compose.bom))

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.datastore.preferences)
    androidTestImplementation(libs.truth)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}

plugins {
    alias(libs.plugins.android.library)
    // M22 T3: cloud DTOs use @Serializable (PostgREST numerics-as-strings + jsonb).
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.shoppi.data"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        create("benchmark") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "INVOICE_PAGING_PERF_PROBES", "true")
        }
        debug {
            buildConfigField("boolean", "INVOICE_PAGING_PERF_PROBES", "false")
        }
        release {
            buildConfigField("boolean", "INVOICE_PAGING_PERF_PROBES", "false")
        }
    }

    buildFeatures {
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
    implementation(project(":core:model"))
    implementation(project(":core:database"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.argon2kt)
    implementation(libs.kotlinx.serialization.json)
    // Existing catalog dep (also used by :core:database): compile classpath
    // for DataStoreBackupNoticeStore in :core:data main (M20 T2).
    implementation(libs.datastore.preferences)
    // Existing catalog dep: dedicated raw SQLCipher connection for backup
    // export in :core:data main (M20 T2 spike: Room pooled connections are
    // unreliable for ATTACH-scoped statements under concurrent writers).
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.paging.common)
    implementation(libs.androidx.paging.common.ktx)

    // M22 T1: supabase-kt (Auth + PostgREST) pinned via BOM in libs.versions.toml.
    // The Ktor Android engine is required by supabase-kt 3.x on Android.
    implementation(platform(libs.supabase.bom))
    implementation(libs.supabase.auth)
    implementation(libs.supabase.postgrest)
    implementation(libs.ktor.client.android)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.truth)
    // JVM engine for the Task-1 client-construction compile spike.
    testImplementation(libs.ktor.client.okhttp)

    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.datastore.preferences)
    // Existing catalog dep: raw SQLCipher opens of extracted backup DBs in tests (M20 T2).
    androidTestImplementation(libs.sqlcipher.android)
    androidTestImplementation(libs.truth)
    androidTestImplementation(libs.androidx.paging.testing)
}

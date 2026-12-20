package com.shoppi.data.cloud

/**
 * Build-time Supabase configuration. Values come from gitignored
 * `local.properties` -> `BuildConfig`; absent/blank values fail closed so the
 * local-only app is unaffected and cloud entry points stay hidden (spec §6.1).
 *
 * Instances are constructed in `:app` `AppGraph`; the SDK client must only be
 * built when [isConfigured] is true.
 */
data class CloudConfig(val url: String, val anonKey: String) {
    val isConfigured: Boolean get() = url.isNotBlank() && anonKey.isNotBlank()
}

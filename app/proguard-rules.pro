# Shoppi release keeps (M21 T5, spec section 7). Enumerated/minimal only:
# each block names the verified surface it protects. Library consumer rules
# were inspected in the AAR/jar artifacts; gaps are noted per block.

# SQLCipher: JNI-bound classes + native methods. The sqlcipher-android 4.21.0
# AAR consumer rules (proguard.txt) already keep net.zetetic.database.** and
# native members (verified); repeated explicitly here because the backup path
# (BackupRepository sqlcipher_export + raw SQLiteDatabase opens in
# :core:data/:core:database) bypasses Room and is the highest R8 risk
# (spec section 7 smoke step 5).
-keep,includedescriptorclasses class net.zetetic.database.sqlcipher.** { *; }
-keep,includedescriptorclasses interface net.zetetic.database.sqlcipher.** { *; }
-keepclasseswithmembernames class net.zetetic.database.sqlcipher.** {
    native <methods>;
}

# Room: NO explicit keep added. room-runtime 2.8.5 consumer rule verified:
# "-keep class * extends androidx.room.RoomDatabase { void <init>(); }"
# keeps ShoppiDatabase and its generated *_Impl names (Room locates the impl
# reflectively by class name + "_Impl"); DAO impls are constructor-reachable
# from that impl. Adding a broader Room keep would be blanket.

# kotlinx-serialization: NO broad keep added. kotlinx-serialization-core
# 1.13.0 consumer rules verified (META-INF/proguard/kotlinx-serialization-
# common.pro: @Serializable Companion/serializer()/INSTANCE keepclassmembers,
# $$serializer descriptor keep, dontnote). The two enumerated production
# surfaces below are kept explicitly because their names are load-bearing
# beyond direct call sites:

# BackupManifest (core:model): encoded/decoded in BackupRepository via
# BackupManifestJson.encodeToString/decodeFromString (backup export/inspect);
# JSON field names come from the generated serializer descriptor.
-keep class com.shoppi.model.backup.BackupManifest { *; }

# ShellDestination (app shell): @Serializable sealed hierarchy used as
# Navigation Compose type-safe destinations; route identity derives from
# the nested class names, so keep the sealed interface and its objects.
-keep class com.shoppi.app.shell.ShellDestination { *; }
-keep class com.shoppi.app.shell.ShellDestination$* { *; }

# Argon2Kt: intentionally no keep in this first build. Its AAR ships no
# consumer rules (verified), so R8 usage/mapping output is inspected for
# Argon2Jni/native-name stripping first (brief: add only on shown risk);
# onboarding account creation (smoke step 2) exercises Argon2Kt.hash via
# Argon2PasswordHasher on-device as the empirical check.

# ---- M22 cloud (T9): enumerated keeps, no blanket rules ----
# supabase-kt 3.9.0. auth-kt.aar / postgrest-kt.aar / supabase-kt.aar ship NO
# consumer proguard.txt (verified in the cached AARs), unlike Ktor and
# kotlinx-serialization. The two installed plugins are located through the
# SDK's own plugin registry and the session DTO is JSON round-tripped through
# EncryptedSessionManager, so keep only the modules this build actually uses
# (Auth + Postgrest + the core client). Realtime/Storage/Functions/etc. from
# the same BOM are NOT used and stay shrinkable — this is deliberately not a
# `-keep class io.github.jan.supabase.**` blanket rule.
-keep class io.github.jan.supabase.SupabaseClient { *; }
-keep class io.github.jan.supabase.auth.** { *; }
-keep class io.github.jan.supabase.postgrest.** { *; }

# Cloud DTOs (17 @Serializable classes in core:data CloudDtos.kt): decoded by
# PostgREST via reified `decodeList<T>()` serializers. kotlinx-serialization
# 1.13.0 consumer rules already keep Companion/serializer()/$$serializer
# members, so no `kotlinx.serialization.**` blanket keep is added; this narrow
# keep protects the app's own DTO class names and their descriptors only.
-keep class com.shoppi.data.cloud.Cloud*Dto { *; }

# Google ID token (T8 production path): googleid 1.2.1 ships no consumer
# proguard rules, and GoogleIdTokenCredential.createFrom() rebuilds the
# credential from a Bundle. Keep the credential class and its nested types;
# androidx.credentials itself is explicitly "safe to shrink" (empty consumer
# rules) and credentials-play-services keeps its own Play Services impl.
-keep class com.google.android.libraries.identity.googleid.GoogleIdTokenCredential { *; }
-keep class com.google.android.libraries.identity.googleid.GoogleIdTokenCredential$* { *; }

# Deliberately NOT added (with reasons, verified in the cached artifacts):
# - `-keep class io.ktor.**` / io.ktor.client.** — ktor-utils 3.6.0 ships
#   META-INF/proguard/ktor.pro, which keeps service-loaded engine containers
#   (`io.ktor.client.engine.** implements HttpClientEngineContainer`, covers
#   the Android engine) and volatile fields. OkHttp is test-only (JVM spike),
#   never in the release runtime.
# - `kotlinx.serialization.**` / `kotlinx.datetime.**` — full consumer rules
#   exist and cover @Serializable companions/serializers/descriptors;
#   kotlinx-datetime's only rule is a -dontwarn for optional serialization.
# - `co.touchlab.kermit.**` — no reflective use evidenced; SDK logging only.
# - `androidx.credentials.**` — consumer rules cover the service-loaded
#   implementation; the library marks itself safe to shrink.

# ML Kit component registrars (S11). These class names appear only as string
# values in com.google.firebase.components meta-data inside the merged
# manifest, so R8 sees no code reference and may strip them. Keep the four
# enumerated surfaces only — no blanket com.google.mlkit.** keep. Barcode
# decoding is the bundled on-device model; removing INTERNET/
# ACCESS_NETWORK_STATE affects DataTransport telemetry upload, not decoding.
-keep class com.google.mlkit.vision.barcode.internal.BarcodeRegistrar { *; }
-keep class com.google.mlkit.vision.common.internal.VisionCommonRegistrar { *; }
-keep class com.google.mlkit.common.internal.CommonComponentRegistrar { *; }
-keep class com.google.mlkit.common.internal.MlKitComponentDiscoveryService { *; }

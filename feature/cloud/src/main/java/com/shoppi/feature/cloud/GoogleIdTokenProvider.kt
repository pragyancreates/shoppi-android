package com.shoppi.feature.cloud

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential

/**
 * Platform-neutral marker for the UI context needed to launch the system
 * credential picker. Kept free of Android types so JVM ViewModel tests can
 * pin the seam without Robolectric.
 */
interface GoogleSignInUiContext

/** Production wrapper for the Compose host's Activity-backed LocalContext. */
data class AndroidGoogleSignInUiContext(val context: Context) : GoogleSignInUiContext

/**
 * M22 T8 seam between the system credential picker and the cloud ViewModel.
 * Production uses Credential Manager; JVM/Compose tests fake this interface.
 * A null token means the picker was cancelled or no account was available -
 * the ViewModel then stays on SignIn silently (no error).
 */
interface GoogleIdTokenProvider {
    suspend fun requestIdToken(uiContext: GoogleSignInUiContext): String?
}

/**
 * Production provider: Credential Manager + Google ID.
 *
 * Fix round 1: CredentialManager.create may use the application context, but
 * getCredential launches selector UI and must receive an Activity-based
 * context. The Compose sign-in screen supplies LocalContext via the event,
 * and [findActivityContext] unwraps it to the host Activity; an application
 * context is rejected (null) rather than risking the documented
 * "Failed to launch the selector UI ... Activity-based context" exception.
 *
 * Web parity for the web app's forced account choice (prompt=select_account
 * in src/lib/auth-providers.ts): setFilterByAuthorizedAccounts(false)
 * includes Google accounts that have not previously authorized this app, and
 * setAutoSelectEnabled(false) prevents a silent single-account sign-in, so
 * the system account picker is always shown. Credential Manager has no OAuth
 * prompt parameter (Android "Implement Sign in with Google" guide).
 *
 * The Web Client ID is a public identifier supplied by BuildConfig; it is
 * never hardcoded or logged. A blank ID returns null (fail-closed).
 */
class CredentialManagerGoogleIdTokenProvider(
    context: Context,
    private val webClientId: String,
) : GoogleIdTokenProvider {

    private val appContext = context.applicationContext
    private val credentialManager = CredentialManager.create(appContext)

    override suspend fun requestIdToken(uiContext: GoogleSignInUiContext): String? {
        if (webClientId.isBlank()) return null
        val activity = (uiContext as? AndroidGoogleSignInUiContext)
            ?.context?.findActivityContext() ?: return null
        val option = GetGoogleIdOption.Builder()
            .setServerClientId(webClientId)
            .setFilterByAuthorizedAccounts(false)
            .setAutoSelectEnabled(false)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(option)
            .build()
        return try {
            val result = credentialManager.getCredential(activity, request)
            val credential = result.credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                GoogleIdTokenCredential.createFrom(credential.data)
                    .idToken.takeIf { it.isNotBlank() }
            } else {
                null
            }
        } catch (_: GetCredentialCancellationException) {
            null
        } catch (_: NoCredentialException) {
            null
        }
    }
}

/** Unwrap a Compose LocalContext to the Activity that hosts the composition. */
internal fun Context.findActivityContext(): Activity? {
    var current: Context = this
    while (true) {
        if (current is Activity) return current
        current = (current as? ContextWrapper)?.baseContext ?: return null
    }
}
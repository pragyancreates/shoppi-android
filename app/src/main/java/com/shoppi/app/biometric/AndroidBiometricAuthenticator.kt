package com.shoppi.app.biometric

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.shoppi.data.auth.BiometricAuthenticator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Pure availability mapping: only [BiometricManager.BIOMETRIC_SUCCESS]
 * means a prompt can be presented right now.
 */
internal fun biometricAvailable(canAuthenticateResult: Int): Boolean =
    canAuthenticateResult == BiometricManager.BIOMETRIC_SUCCESS

/**
 * Real platform biometric prompt behind the M3 [BiometricAuthenticator]
 * contract. Android-native behavior with no web equivalent: the web login
 * (src/routes/login.tsx / src/lib/auth-providers.ts) is password/Google
 * only, so this prompt is a deliberate platform deviation. Password
 * fallback semantics match the contract: the negative button reads
 * "Use password", and cancel/error resolve to false rather than
 * throwing; a single unrecognized attempt (onAuthenticationFailed) is
 * retryable and does not by itself resolve the prompt.
 *
 * The activity is resolved through [activityProvider] on every call
 * instead of being captured at construction: a retained login
 * ViewModel would otherwise keep an authenticator bound to a destroyed
 * activity across rotation (and leak it). A null provider result means
 * no live activity: unavailable, and authenticate returns false at once.
 * Availability uses BIOMETRIC_WEAK so face unlock / fingerprint qualify;
 * [authenticate] is single-flight (a concurrent call returns false at
 * once), maps every platform setup/prompt failure to false (rethrowing
 * only real coroutine cancellation), and cancels the platform prompt
 * when the coroutine is cancelled.
 */
class AndroidBiometricAuthenticator(
    private val activityProvider: () -> FragmentActivity?,
) : BiometricAuthenticator {

    private val promptInFlight = AtomicBoolean(false)

    override fun isAvailable(): Boolean {
        val activity = activityProvider() ?: return false
        return isAvailableFor(activity)
    }

    private fun isAvailableFor(activity: FragmentActivity): Boolean = try {
        biometricAvailable(
            BiometricManager.from(activity)
                .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK),
        )
    } catch (_: Exception) {
        false
    }

    override suspend fun authenticate(): Boolean {
        // Resolve once so availability and the prompt target the same
        // live activity; a provider swap mid-call cannot retarget us.
        val activity = activityProvider() ?: return false
        if (!isAvailableFor(activity)) return false
        if (!promptInFlight.compareAndSet(false, true)) return false
        return try {
            suspendCancellableCoroutine { continuation ->
                // The whole setup (prompt construction, PromptInfo.build,
                // authenticate call) is inside the try: platform setup
                // failures resume false instead of escaping, because
                // callers (LoginViewModel) do not catch. Only real
                // coroutine cancellation is rethrown.
                try {
                    val prompt = BiometricPrompt(
                        activity,
                        ContextCompat.getMainExecutor(activity),
                        object : BiometricPrompt.AuthenticationCallback() {
                            override fun onAuthenticationSucceeded(
                                result: BiometricPrompt.AuthenticationResult,
                            ) {
                                if (continuation.isActive) continuation.resume(true)
                            }

                            override fun onAuthenticationError(
                                errorCode: Int,
                                errString: CharSequence,
                            ) {
                                // Covers cancel and the negative
                                // ("Use password") button: fall back to
                                // password sign-in instead of throwing.
                                if (continuation.isActive) continuation.resume(false)
                            }

                            override fun onAuthenticationFailed() {
                                // Unrecognized attempt; the prompt stays up
                                // for retries and eventually reports via
                                // onAuthenticationError (lockout/cancel).
                            }
                        },
                    )
                    val promptInfo = BiometricPrompt.PromptInfo.Builder()
                        .setTitle("Unlock Shoppi")
                        .setNegativeButtonText("Use password")
                        .setAllowedAuthenticators(
                            BiometricManager.Authenticators.BIOMETRIC_WEAK,
                        )
                        .build()
                    continuation.invokeOnCancellation {
                        prompt.cancelAuthentication()
                    }
                    prompt.authenticate(promptInfo)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (continuation.isActive) continuation.resume(false)
                }
            }
        } finally {
            promptInFlight.set(false)
        }
    }
}

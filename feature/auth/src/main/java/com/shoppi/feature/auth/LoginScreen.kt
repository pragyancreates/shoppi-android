package com.shoppi.feature.auth

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shoppi.data.clock.Clock
import com.shoppi.data.clock.WallClock
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiPasswordField
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.Geist
import com.shoppi.designsystem.theme.ShoppiBrandGreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Route entry point: collects the ViewModel state and shows [LoginScreen]. */
@Composable
fun LoginRoute(
    viewModel: LoginViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LoginScreen(
        state = state,
        onEvent = viewModel::onEvent,
        clock = viewModel.clock,
        modifier = modifier,
    )
}

/**
 * Local login form, matching the website login: Shoppi wordmark, title,
 * email/username and password fields, sign-in button, inline error, and
 * a biometric button only when available. No Google sign-in in v1.
 *
 * While [LoginUiState.lockedUntilMillis] is set the submit button is
 * disabled and the lock-until time is shown. A ticker re-checks the
 * injected [clock] at most [LOCKOUT_TICK_MILLIS] apart and sends
 * [LoginEvent.LockoutExpired] at the deadline, so the lockout UI clears
 * without the user typing. The effect is keyed on the deadline and stops
 * on expiry, on lockout change, and on disposal.
 */
@Composable
fun LoginScreen(
    state: LoginUiState,
    onEvent: (LoginEvent) -> Unit,
    clock: Clock = WallClock,
    modifier: Modifier = Modifier,
) {
    val lockedUntilMillis = state.lockedUntilMillis
    val isLocked = lockedUntilMillis != null

    // Countdown is owned by the composition, not by user input. One effect
    // per deadline; it exits on expiry and is cancelled on dispose/change.
    LaunchedEffect(lockedUntilMillis) {
        val until = lockedUntilMillis ?: return@LaunchedEffect
        while (isActive) {
            val remaining = until - clock.nowMillis()
            if (remaining <= 0L) {
                onEvent(LoginEvent.LockoutExpired)
                break
            }
            delay(remaining.coerceAtMost(LOCKOUT_TICK_MILLIS))
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 448.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Shoppi",
                fontFamily = Geist,
                fontWeight = FontWeight.Bold,
                fontSize = 32.sp,
                lineHeight = 40.sp,
                color = ShoppiBrandGreen,
            )

            Spacer(modifier = Modifier.height(24.dp))

            ShoppiCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Welcome back",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Sign in with your email or username and password.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    ShoppiTextField(
                        value = state.identifier,
                        onValueChange = { onEvent(LoginEvent.IdentifierChanged(it)) },
                        label = "Email or username",
                        placeholder = "you@example.com",
                        modifier = Modifier.fillMaxWidth().testTag("identifierField"),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Email,
                            imeAction = ImeAction.Next,
                        ),
                    )

                    ShoppiPasswordField(
                        value = state.password,
                        onValueChange = { onEvent(LoginEvent.PasswordChanged(it)) },
                        label = "Password",
                        placeholder = "Password",
                        modifier = Modifier.fillMaxWidth().testTag("passwordField"),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (!state.loading && !isLocked) {
                                    onEvent(LoginEvent.Submit)
                                }
                            },
                        ),
                    )

                    if (state.error != null) {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.error.copy(alpha = 0.10f),
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.error.copy(alpha = 0.20f),
                            ),
                            modifier = Modifier.fillMaxWidth().testTag("loginError"),
                        ) {
                            Text(
                                text = state.error,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }

                    if (lockedUntilMillis != null) {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.error.copy(alpha = 0.10f),
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.error.copy(alpha = 0.20f),
                            ),
                            modifier = Modifier.fillMaxWidth().testTag("lockoutMessage"),
                        ) {
                            Text(
                                text = "Too many failed attempts. Try again after " +
                                    formatLockedUntil(lockedUntilMillis) + ".",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }

                    ShoppiButton(
                        text = if (state.loading) "Signing in…" else "Sign in",
                        onClick = { onEvent(LoginEvent.Submit) },
                        enabled = !state.loading && !isLocked,
                        modifier = Modifier.fillMaxWidth().testTag("signInButton"),
                    )

                    if (state.biometricAvailable) {
                        ShoppiOutlinedButton(
                            text = "Use fingerprint",
                            onClick = { onEvent(LoginEvent.Biometric) },
                            enabled = !state.loading,
                            modifier = Modifier.fillMaxWidth().testTag("biometricButton"),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "Local sign-in. Your shop data stays on this device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Poll granularity while locked; bounds both the UI lag and test wait. */
private const val LOCKOUT_TICK_MILLIS = 250L

private fun formatLockedUntil(untilMillis: Long): String =
    SimpleDateFormat("d MMM yyyy, h:mm:ss a", Locale.US).format(Date(untilMillis))
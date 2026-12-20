package com.shoppi.feature.cloud

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiPasswordField
import com.shoppi.designsystem.components.ShoppiTextField

/**
 * Cloud email/password form (spec §6.3, web `useRoleSession.ts:258-289`:
 * email identifiers only — a bare username is rejected before any network
 * call, and one generic inline error is shown for all credential failures).
 * M22 T8: the Google button is emitted only when state.googleAvailable is
 * true (non-blank Web Client ID), matching web's hidden-when-disabled rule.
 */
@Composable
fun CloudSignInScreen(
    state: CloudUiState,
    onEvent: (CloudEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Captured in composable scope; the click lambda itself is not @Composable.
    val uiContext = LocalContext.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 448.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ShoppiCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Sign in to Shoppi Cloud",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Use the email and password for your Shoppi store account.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    ShoppiTextField(
                        value = state.email,
                        onValueChange = { onEvent(CloudEvent.EmailChanged(it)) },
                        label = "Email",
                        placeholder = "you@example.com",
                        modifier = Modifier.fillMaxWidth().testTag("cloudEmailField"),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Email,
                            imeAction = ImeAction.Next,
                        ),
                    )

                    ShoppiPasswordField(
                        value = state.password,
                        onValueChange = { onEvent(CloudEvent.PasswordChanged(it)) },
                        label = "Password",
                        placeholder = "Password",
                        modifier = Modifier.fillMaxWidth().testTag("cloudPasswordField"),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { if (!state.loading) onEvent(CloudEvent.SubmitSignIn) },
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
                            modifier = Modifier.fillMaxWidth().testTag("cloudSignInError"),
                        ) {
                            Text(
                                text = state.error,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }

                    ShoppiButton(
                        text = if (state.loading) "Signing in…" else "Sign in",
                        onClick = { onEvent(CloudEvent.SubmitSignIn) },
                        enabled = !state.loading,
                        modifier = Modifier.fillMaxWidth().testTag("cloudSignInButton"),
                    )

                    if (state.googleAvailable) {
                        Text(
                            text = "or",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("cloudGoogleDivider"),
                        )
                        ShoppiOutlinedButton(
                            text = "Continue with Google",
                            // Fix round 1: LocalContext in a real Activity-hosted
                            // composition is Activity-backed; the provider unwraps it.
                            onClick = {
                                onEvent(
                                    CloudEvent.GoogleSignIn(
                                        AndroidGoogleSignInUiContext(uiContext),
                                    ),
                                )
                            },
                            enabled = !state.loading,
                            modifier = Modifier.fillMaxWidth().testTag("cloudGoogleSignInButton"),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "This downloads your store once, then keeps it in sync with " +
                    "Shoppi Cloud while the tablet works offline.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

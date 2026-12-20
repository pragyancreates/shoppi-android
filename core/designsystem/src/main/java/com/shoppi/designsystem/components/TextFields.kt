package com.shoppi.designsystem.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation

/**
 * Stateless outlined text field.
 *
 * Multi-line usage (web textarea parity) is [singleLine] = false.
 * The field [label] replaces web Label/FormLabel wrappers; validation and
 * supporting/error copy are caller-owned via [isError] and [supportingText].
 *
 * No visual-transformation parameter is exposed: no consumer needs a
 * custom transformation (login/onboarding use plain + password only),
 * and the deprecated VisualTransformation type must not leak into the
 * public API. Password obscuring is contained in the private internal
 * field below.
 */
@Composable
fun ShoppiTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    isError: Boolean = false,
    supportingText: String? = null,
    leadingIcon: ImageVector? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = true,
    placeholder: String? = null,
    shape: Shape? = null,
    containerColor: Color? = null,
) {
    ShoppiTextFieldInternal(
        value = value,
        onValueChange = onValueChange,
        label = label,
        modifier = modifier,
        enabled = enabled,
        readOnly = readOnly,
        isError = isError,
        supportingText = supportingText,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        placeholder = placeholder,
        shape = shape,
        containerColor = containerColor,
    )
}

// BOM 2026.12.00 deprecates VisualTransformation /
// PasswordVisualTransformation in favor of state-based
// OutputTransformation / secure fields, which are not drop-in for the
// String API. Migration trigger: redesign to the state-based secure
// fields when that migration is scheduled; until then the deprecated
// password transformation is contained privately here, at this single
// suppressed site, and never appears in a public signature.
@Suppress("DEPRECATION")
@Composable
private fun ShoppiTextFieldInternal(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier,
    enabled: Boolean,
    readOnly: Boolean,
    isError: Boolean,
    supportingText: String?,
    leadingIcon: ImageVector?,
    trailingIcon: (@Composable () -> Unit)?,
    obscured: Boolean = false,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    singleLine: Boolean,
    placeholder: String? = null,
    shape: Shape? = null,
    containerColor: Color? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        readOnly = readOnly,
        isError = isError,
        label = { Text(text = label) },
        placeholder = placeholder?.let { text -> { Text(text = text) } },
        supportingText = supportingText?.let { text -> { Text(text = text) } },
        leadingIcon = leadingIcon?.let { icon -> { Icon(imageVector = icon, contentDescription = null) } },
        trailingIcon = trailingIcon,
        visualTransformation = if (obscured) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        shape = shape ?: MaterialTheme.shapes.small,
        // Customize fill only. Material's focus, error and disabled outlines
        // remain visible, including when keyboard traversal focuses a field.
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = containerColor ?: Color.Unspecified,
            unfocusedContainerColor = containerColor ?: Color.Unspecified,
            errorContainerColor = containerColor ?: Color.Unspecified,
        ),
    )
}

/**
 * Password field with a built-in visibility toggle
 * ("Show password" / "Hide password"). The value is never logged.
 * The toggle is gated by [enabled], like the field itself.
 * [readOnly] forwards to the underlying field (default allows editing).
 */
@Composable
fun ShoppiPasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    isError: Boolean = false,
    supportingText: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    placeholder: String? = null,
    shape: Shape? = null,
    containerColor: Color? = null,
) {
    var visible by remember { mutableStateOf(false) }
    ShoppiTextFieldInternal(
        value = value,
        onValueChange = onValueChange,
        label = label,
        modifier = modifier,
        enabled = enabled,
        readOnly = readOnly,
        isError = isError,
        supportingText = supportingText,
        leadingIcon = null,
        trailingIcon = {
            IconButton(onClick = { visible = !visible }, enabled = enabled) {
                Icon(
                    imageVector = if (visible) ShoppiIcons.VisibilityOff else ShoppiIcons.Visibility,
                    contentDescription = if (visible) "Hide password" else "Show password",
                )
            }
        },
        obscured = !visible,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = true,
        placeholder = placeholder,
        shape = shape,
        containerColor = containerColor,
    )
}

/**
 * Search field with a leading search icon and a clear affordance that only
 * appears when [value] is non-empty; clearing invokes onValueChange("").
 *
 * An optional [trailingIcon] (e.g. a scan button) renders after the
 * clear affordance in the trailing slot; null preserves the
 * clear-only slot exactly.
 *
 * The IME search action invokes [onSearch]. Debouncing/filtering stays
 * caller-owned: this component only reports value changes and search submits.
 */
@Composable
fun ShoppiSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onSearch: () -> Unit = {},
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        placeholder = { Text(text = placeholder) },
        leadingIcon = {
            Icon(imageVector = ShoppiIcons.Search, contentDescription = null)
        },
        trailingIcon = {
            if (trailingIcon != null) {
                Row {
                    if (value.isNotEmpty()) {
                        IconButton(onClick = { onValueChange("") }) {
                            Icon(imageVector = ShoppiIcons.Close, contentDescription = "Clear search")
                        }
                    }
                    trailingIcon()
                }
            } else if (value.isNotEmpty()) {
                IconButton(onClick = { onValueChange("") }) {
                    Icon(imageVector = ShoppiIcons.Close, contentDescription = "Clear search")
                }
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        singleLine = true,
        shape = MaterialTheme.shapes.small,
    )
}

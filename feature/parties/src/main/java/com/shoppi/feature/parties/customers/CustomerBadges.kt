package com.shoppi.feature.parties.customers

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.model.Money

/**
 * Pure port of web src/lib/customer-address.ts sanitizeAddress:
 * strip <ADDRESS...> tags and None tokens, trim, trim edge
 * characters in [,\\s-], empty renders an em dash.
 */
fun sanitizeAddress(addr: String?): String {
    if (addr.isNullOrEmpty()) return "\u2014"
    var clean = addr
        .replace(Regex("<\\/?ADDRESS[^>]*>", RegexOption.IGNORE_CASE), "")
        .replace(Regex("None", RegexOption.IGNORE_CASE), "")
        .trim()
    clean = clean.replace(Regex("^[,\\s-]+|[,\\s-]+$"), "")
    return clean.ifEmpty { "\u2014" }
}

/** Web B2B/B2C pin (app.customers.tsx): B2B iff GSTIN present. */
fun customerTypeLabel(gstin: String?): String =
    if (!gstin.isNullOrBlank()) "B2B" else "B2C Consumer"

/**
 * Directory debt column (web app.customers.tsx Ledger Balance):
 * positive debt renders the ₹ amount with Dr; zero renders Nil.
 */
fun formatDebtText(totalDebtPaise: Long): String =
    if (totalDebtPaise > 0) {
        Money(totalDebtPaise).formatInr().removeSuffix(".00") + " Dr"
    } else {
        "Nil"
    }

/** Outstanding split amounts: ₹ with whole-rupee trimming (₹0 renders as ₹0). */
fun formatOutstandingPaise(paise: Long): String =
    Money(paise).formatInr().removeSuffix(".00")

@Composable
fun CustomerTypeBadge(gstin: String?, modifier: Modifier = Modifier) {
    val isBusiness = !gstin.isNullOrBlank()
    ShoppiBadge(
        text = customerTypeLabel(gstin),
        tone = if (isBusiness) ShoppiBadgeTone.Info else ShoppiBadgeTone.Neutral,
        modifier = modifier,
    )
}

/** Fuzzy-match badge (web "Similar", app.customers.tsx ranked rows). */
@Composable
fun SimilarBadge(modifier: Modifier = Modifier) {
    ShoppiBadge(
        text = "Similar",
        tone = ShoppiBadgeTone.Warning,
        modifier = modifier,
    )
}
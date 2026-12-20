package com.shoppi.model.gst

import com.shoppi.model.Money
import java.util.Locale

/** One of the standard GST slabs, in whole percent (18 means 18%). */
data class GstRate(val percent: Int) {
    init {
        require(percent in ALLOWED) { "Unsupported GST rate: $percent" }
    }

    companion object {
        val ALLOWED: Set<Int> = setOf(0, 5, 12, 18, 28)
    }
}

enum class TaxStatus { INTRA, INTER, UNKNOWN }

data class TaxContext(
    val sellerState: IndianState?,
    val buyerState: IndianState?,
    val placeOfSupply: IndianState?,
    val status: TaxStatus,
    val interState: Boolean,
)

data class TaxContextInput(
    val sellerStateCode: String? = null,
    val sellerState: String? = null,
    val sellerGstin: String? = null,
    val buyerStateCode: String? = null,
    val buyerState: String? = null,
    val buyerGstin: String? = null,
    val placeOfSupplyCode: String? = null,
    val placeOfSupply: String? = null,
)

data class StoredInvoiceTaxContextInput(
    val context: TaxContextInput = TaxContextInput(),
    val cgstTotal: Money? = null,
    val sgstTotal: Money? = null,
    val igstTotal: Money? = null,
)

data class GstinStateHint(
    val gstinState: IndianState?,
    val buyerMismatch: Boolean,
    val placeOfSupplyMismatch: Boolean,
)

/** State from a code, then a GSTIN, then a state name; null when none match. */
private fun resolveState(code: String?, gstin: String?, name: String?): IndianState? {
    if (!code.isNullOrEmpty()) {
        IndianStates.stateForCode(code)?.let { return it }
    }
    if (!gstin.isNullOrEmpty()) {
        val gstinCode = IndianStates.gstinStateCode(gstin)
        if (gstinCode != null) {
            IndianStates.stateForCode(gstinCode)?.let { return it }
        }
    }
    if (!name.isNullOrEmpty()) {
        val nameCode = IndianStates.codeForState(name)
        if (nameCode != null) {
            return IndianStates.stateForCode(nameCode)
        }
    }
    return null
}

private fun draftContext(input: TaxContextInput): TaxContext {
    val sellerState = resolveState(input.sellerStateCode, input.sellerGstin, input.sellerState)
    val buyerState =
        resolveState(input.buyerStateCode, input.buyerGstin, input.buyerState) ?: sellerState
    val placeOfSupply =
        resolveState(input.placeOfSupplyCode, null, input.placeOfSupply) ?: buyerState ?: sellerState

    var status = TaxStatus.UNKNOWN
    if (sellerState != null && placeOfSupply != null) {
        status = if (sellerState.code == placeOfSupply.code) TaxStatus.INTRA else TaxStatus.INTER
    }
    return TaxContext(sellerState, buyerState, placeOfSupply, status, status == TaxStatus.INTER)
}

fun resolveTaxContext(input: TaxContextInput): TaxContext = draftContext(input)

fun resolveStoredInvoiceTaxContext(input: StoredInvoiceTaxContextInput): TaxContext {
    val draft = draftContext(input.context)
    // Stored tax heads win over the place-of-supply text: they are what was charged.
    if ((input.igstTotal?.paise ?: 0) > 0) {
        return draft.copy(status = TaxStatus.INTER, interState = true)
    }
    if ((input.cgstTotal?.paise ?: 0) > 0 || (input.sgstTotal?.paise ?: 0) > 0) {
        return draft.copy(status = TaxStatus.INTRA, interState = false)
    }
    return draft
}

fun gstinStateHint(
    gstin: String,
    buyerStateCode: String? = null,
    placeOfSupplyCode: String? = null,
): GstinStateHint {
    val gstinState = IndianStates.gstinStateCode(gstin)?.let { IndianStates.stateForCode(it) }
        ?: return GstinStateHint(null, buyerMismatch = false, placeOfSupplyMismatch = false)
    val buyerState = buyerStateCode?.let { IndianStates.stateForCode(it) }
    val placeOfSupplyState = placeOfSupplyCode?.let { IndianStates.stateForCode(it) }
    return GstinStateHint(
        gstinState = gstinState,
        buyerMismatch = buyerState != null && buyerState.code != gstinState.code,
        placeOfSupplyMismatch =
            placeOfSupplyState != null && placeOfSupplyState.code != gstinState.code,
    )
}

fun nextPlaceOfSupply(
    currentPlaceOfSupplyCode: String,
    previousBuyerStateCode: String,
    nextBuyerStateCode: String,
    placeOfSupplyTouched: Boolean,
): String {
    if (placeOfSupplyTouched) return currentPlaceOfSupplyCode
    return IndianStates.stateForCode(nextBuyerStateCode)?.code ?: currentPlaceOfSupplyCode
}

enum class InvoiceTaxPolicy { INTER, INTRA, BLOCKED }

data class InvoiceTaxPolicyInput(
    val context: TaxContextInput = TaxContextInput(),
    /** True when a buyer state is expected even though the code may be blank. */
    val buyerHasState: Boolean = false,
)

/** The literal scheme label the GSTIN field invites for walk-in sales; not a GSTIN. */
private const val B2C_GSTIN_LABEL = "B2C"

private data class BuyerGstinAssessment(
    val present: Boolean,
    val state: IndianState?,
    val resolves: Boolean,
)

/**
 * Assess a buyer GSTIN as a state source: blank and the B2C scheme label
 * count as absent; a GSTIN-shaped value resolves only when its state code
 * is a known GST state; any other non-blank value does not resolve.
 */
private fun assessBuyerGstin(gstin: String?): BuyerGstinAssessment {
    val normalized = gstin?.trim()?.uppercase(Locale.ROOT) ?: ""
    if (normalized.isEmpty() || normalized == B2C_GSTIN_LABEL) {
        return BuyerGstinAssessment(present = false, state = null, resolves = true)
    }
    val code = IndianStates.gstinStateCode(normalized)
    val state = code?.let { IndianStates.stateForCode(it) }
    return BuyerGstinAssessment(present = true, state = state, resolves = state != null)
}

/** Resolved tax states shared by the policy, the validator, and previews. */
data class ResolvedInvoiceStates(
    val sellerState: IndianState?,
    val buyerState: IndianState?,
    val buyerPresent: Boolean,
    val placeOfSupplyState: IndianState?,
    val placePresent: Boolean,
    /** Non-blank buyer GSTIN that is not the B2C scheme label. */
    val buyerGstinPresent: Boolean,
    val buyerGstinState: IndianState?,
    val buyerGstinResolves: Boolean,
)

/**
 * The single shared resolution of seller/buyer/place-of-supply states and
 * the buyer GSTIN, so B2C/GSTIN handling cannot drift between callers.
 */
fun resolveInvoiceStates(input: InvoiceTaxPolicyInput): ResolvedInvoiceStates {
    val context = input.context
    val sellerState = resolveState(context.sellerStateCode, context.sellerGstin, context.sellerState)
    val gstin = assessBuyerGstin(context.buyerGstin)
    val buyerState = resolveState(context.buyerStateCode, context.buyerGstin, context.buyerState)
    val buyerPresent = input.buyerHasState ||
        !context.buyerStateCode.isNullOrBlank() ||
        !context.buyerState.isNullOrBlank() ||
        buyerState != null
    val placePresent = !context.placeOfSupplyCode.isNullOrBlank() || !context.placeOfSupply.isNullOrBlank()
    val placeOfSupplyState = resolveState(context.placeOfSupplyCode, null, context.placeOfSupply)
    return ResolvedInvoiceStates(
        sellerState = sellerState,
        buyerState = buyerState,
        buyerPresent = buyerPresent,
        placeOfSupplyState = placeOfSupplyState,
        placePresent = placePresent,
        buyerGstinPresent = gstin.present,
        buyerGstinState = gstin.state,
        buyerGstinResolves = gstin.resolves,
    )
}

/**
 * True when an unresolved buyer GSTIN is blocking: the GSTIN would be the
 * source of the buyer state (no independently resolved buyer or
 * place-of-supply state). When buyer/place resolves on its own, a malformed
 * GSTIN is only a warning and never blocks the tax decision.
 */
fun buyerGstinBlocksSave(states: ResolvedInvoiceStates): Boolean =
    states.buyerGstinPresent &&
        !states.buyerGstinResolves &&
        states.buyerState == null &&
        states.placeOfSupplyState == null

/**
 * Save-time tax decision: "blocked" instead of silently defaulting when the
 * seller state does not resolve, a present buyer state or place of supply
 * does not resolve, or an unresolved buyer GSTIN is the only would-be
 * buyer-state source. An absent buyer state is a walk-in sale and uses the
 * seller state (intra-state). The place of supply still drives the tax type
 * when present, matching [resolveTaxContext].
 */
fun invoiceTaxPolicyFromStates(states: ResolvedInvoiceStates): InvoiceTaxPolicy {
    val sellerState = states.sellerState ?: return InvoiceTaxPolicy.BLOCKED
    if (states.buyerPresent && states.buyerState == null) return InvoiceTaxPolicy.BLOCKED
    if (states.placePresent && states.placeOfSupplyState == null) return InvoiceTaxPolicy.BLOCKED
    if (buyerGstinBlocksSave(states)) return InvoiceTaxPolicy.BLOCKED
    val supplyState = states.placeOfSupplyState ?: states.buyerState ?: sellerState
    return if (supplyState.code == sellerState.code) InvoiceTaxPolicy.INTRA else InvoiceTaxPolicy.INTER
}

fun resolveInvoiceTaxPolicy(input: InvoiceTaxPolicyInput): InvoiceTaxPolicy =
    invoiceTaxPolicyFromStates(resolveInvoiceStates(input))

fun gstRateLabel(rate: GstRate, interState: Boolean): String {
    if (rate.percent == 0) return "0% (Exempt)"
    if (interState) return "${rate.percent}% (IGST)"
    val half = if (rate.percent % 2 == 0) "${rate.percent / 2}" else "${rate.percent / 2}.5"
    return "${rate.percent}% ($half% + $half%)"
}

package com.shoppi.model.gst

import java.util.Locale

data class IndianState(val name: String, val code: String)

object IndianStates {
    val all: List<IndianState> = listOf(
        IndianState("Jammu and Kashmir", "01"),
        IndianState("Himachal Pradesh", "02"),
        IndianState("Punjab", "03"),
        IndianState("Chandigarh", "04"),
        IndianState("Uttarakhand", "05"),
        IndianState("Haryana", "06"),
        IndianState("Delhi", "07"),
        IndianState("Rajasthan", "08"),
        IndianState("Uttar Pradesh", "09"),
        IndianState("Bihar", "10"),
        IndianState("Sikkim", "11"),
        IndianState("Arunachal Pradesh", "12"),
        IndianState("Nagaland", "13"),
        IndianState("Manipur", "14"),
        IndianState("Mizoram", "15"),
        IndianState("Tripura", "16"),
        IndianState("Meghalaya", "17"),
        IndianState("Assam", "18"),
        IndianState("West Bengal", "19"),
        IndianState("Jharkhand", "20"),
        IndianState("Odisha", "21"),
        IndianState("Chhattisgarh", "22"),
        IndianState("Madhya Pradesh", "23"),
        IndianState("Gujarat", "24"),
        IndianState("Dadra and Nagar Haveli and Daman and Diu", "26"),
        IndianState("Maharashtra", "27"),
        IndianState("Karnataka", "29"),
        IndianState("Goa", "30"),
        IndianState("Lakshadweep", "31"),
        IndianState("Kerala", "32"),
        IndianState("Tamil Nadu", "33"),
        IndianState("Puducherry", "34"),
        IndianState("Andaman and Nicobar Islands", "35"),
        IndianState("Telangana", "36"),
        IndianState("Andhra Pradesh", "37"),
        IndianState("Ladakh", "38"),
    )

    fun stateForCode(code: String): IndianState? {
        val normalized = code.trim().padStart(2, '0')
        return all.find { it.code == normalized }
    }

    fun codeForState(name: String): String? {
        val normalized = name.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return null
        return all.find { it.name.lowercase(Locale.ROOT) == normalized }?.code
    }

    private val gstinPattern = Regex("^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$")

    fun gstinStateCode(gstin: String): String? {
        val normalized = gstin.trim().uppercase(Locale.ROOT)
        return if (gstinPattern.matches(normalized)) normalized.substring(0, 2) else null
    }

    fun hasValidGstinChecksum(gstin: String): Boolean {
        val normalized = gstin.trim().uppercase(Locale.ROOT)
        if (!gstinPattern.matches(normalized)) return false
        var sum = 0
        var factor = 2
        for (i in 13 downTo 0) {
            var digit = factor * gstinCheckChars.indexOf(normalized[i])
            digit = digit / 36 + digit % 36
            sum += digit
            factor = if (factor == 2) 1 else 2
        }
        return gstinCheckChars[(36 - sum % 36) % 36] == normalized[14]
    }

    private const val gstinCheckChars = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
}

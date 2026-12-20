package com.shoppi.model.party

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PartyKeysTest {

    @Test
    fun `partyNameKey trims ends and lowercases`() {
        assertThat(partyNameKey("  Jiban Das ")).isEqualTo("jiban das")
    }

    @Test
    fun `partyNameKey preserves internal whitespace`() {
        assertThat(partyNameKey("Jiban  Das")).isEqualTo("jiban  das")
    }

    @Test
    fun `normalizePartyName trims collapses inner runs and lowercases`() {
        assertThat(normalizePartyName("  Acme\t Stores\u00A0 Ltd ")).isEqualTo("acme stores ltd")
        assertThat(normalizePartyName(null)).isEmpty()
        assertThat(normalizePartyName("Rene")).isNotEqualTo(normalizePartyName("Ren\u00E9"))
    }

    @Test
    fun `normalizePartyName blank input becomes empty`() {
        assertThat(normalizePartyName("")).isEmpty()
        assertThat(normalizePartyName(" \t\u00A0 ")).isEmpty()
    }

    @Test
    fun `normalizePartyName collapses doubled spaces and BOM runs`() {
        assertThat(normalizePartyName("Acme\uFEFF  Stores")).isEqualTo("acme stores")
    }

    @Test
    fun `phoneNormalized returns last 10 digits for 10 or more digits`() {
        assertThat(phoneNormalized("+91-98765 43210")).isEqualTo("9876543210")
        assertThat(phoneNormalized("9876543210")).isEqualTo("9876543210")
    }

    @Test
    fun `phoneNormalized returns null for fewer than 10 digits`() {
        assertThat(phoneNormalized("12345")).isNull()
    }

    @Test
    fun `phoneNormalized returns null for null empty and digit-free input`() {
        assertThat(phoneNormalized(null)).isNull()
        assertThat(phoneNormalized("")).isNull()
        assertThat(phoneNormalized("+91-")).isNull()
    }
}
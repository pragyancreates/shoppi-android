package com.shoppi.scanner

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PhotoGuardTest {

    private val tenMb = 10L * 1024 * 1024

    @Test
    fun `allowed mime types pass`() {
        assertThat(photoGuardError("image/jpeg", tenMb)).isNull()
        assertThat(photoGuardError("image/png", tenMb)).isNull()
        assertThat(photoGuardError("image/webp", tenMb)).isNull()
    }

    @Test
    fun `disallowed and null mime types get the mime copy`() {
        assertThat(photoGuardError("image/gif", 1L)).isEqualTo(ScannerCopy.photoMime)
        assertThat(photoGuardError("text/plain", 1L)).isEqualTo(ScannerCopy.photoMime)
        assertThat(photoGuardError(null, 1L)).isEqualTo(ScannerCopy.photoMime)
    }

    @Test
    fun `size at exactly 10 MB passes and 10 MB plus one byte gets the size copy`() {
        assertThat(photoGuardError("image/jpeg", tenMb)).isNull()
        assertThat(photoGuardError("image/jpeg", tenMb + 1)).isEqualTo(ScannerCopy.photoSize)
    }

    @Test
    fun `bad mime takes precedence over bad size`() {
        assertThat(photoGuardError("image/gif", tenMb + 1)).isEqualTo(ScannerCopy.photoMime)
    }

    @Test
    fun `null size skips the size check`() {
        assertThat(photoGuardError("image/jpeg", null)).isNull()
        assertThat(photoGuardError("image/gif", null)).isEqualTo(ScannerCopy.photoMime)
    }
}

package com.shoppi.app.documents

import android.content.Context
import android.graphics.pdf.PdfDocument
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.OutputStream

import org.junit.Assert.assertThrows
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

private class PageRequested(val info: PdfDocument.PageInfo) : RuntimeException()

/** Robolectric has no working native PDF writer. Observe the renderer's request before drawing. */
@Implements(PdfDocument::class)
class PageGeometryShadow {
    @Implementation
    fun startPage(info: PdfDocument.PageInfo): PdfDocument.Page = throw PageRequested(info)
}

internal fun assertPdfGeometry(
    pages: Int,
    width: Int,
    height: Int,
    write: (Context, OutputStream, List<Int>) -> Unit,
) {
    repeat(pages) { index ->
        val info = assertThrows(PageRequested::class.java) {
            write(ApplicationProvider.getApplicationContext(), ByteArrayOutputStream(), listOf(index))
        }.info
        assertThat(info.pageNumber).isEqualTo(index)
        assertThat(info.pageWidth).isEqualTo(width)
        assertThat(info.pageHeight).isEqualTo(height)
    }
}

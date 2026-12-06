package com.sahl.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfToolsTest {

    @Test
    fun parsePageRanges_basicAndReversed() {
        assertEquals(listOf(0, 1, 2, 4, 6, 7), PdfTools.parsePageRanges("1-3, 5, 7-8", 10))
        assertEquals(listOf(4, 3, 2), PdfTools.parsePageRanges("5-3", 10))
    }

    @Test
    fun parsePageRanges_dedupAndBounds() {
        assertEquals(listOf(0, 1, 9), PdfTools.parsePageRanges("0, 1, 1-2, 2, 10, 11, abc", 10))
        assertEquals(emptyList<Int>(), PdfTools.parsePageRanges("", 10))
        assertEquals(emptyList<Int>(), PdfTools.parsePageRanges("1-3", 0))
    }

    @Test
    fun parsePageRanges_hugeInvertedAndOutOfBoundsDoNotHang() {
        assertEquals(listOf(0, 1, 2, 3, 4), PdfTools.parsePageRanges("1-999999999", 5))
        assertEquals(listOf(4, 3, 2), PdfTools.parsePageRanges("999999999-3", 5))
        assertEquals(emptyList<Int>(), PdfTools.parsePageRanges("1000000-999999999", 10))
        assertEquals(emptyList<Int>(), PdfTools.parsePageRanges("999999999-1000000", 10))
        assertEquals(emptyList<Int>(), PdfTools.parsePageRanges("1-99999999999999999999", 10))
        assertEquals(emptyList<Int>(), PdfTools.parsePageRanges("0-0", 10))
        assertEquals(listOf(0, 1, 2), PdfTools.parsePageRanges("0-3", 10))
        assertEquals(listOf(2, 1, 0), PdfTools.parsePageRanges("3-0", 10))
    }

    @Test
    fun fitBitmapSize_capsPosterAndCadPagesWithinBudget() {
        // Normal A4 page keeps target resolution
        val (a4w, a4h) = PdfTools.fitBitmapSize(595f, 842f, 1440f, 1f, 2.5f)
        assertEquals(1440, a4h)
        assertEquals(true, a4w in 1015..1020)

        // Giant CAD/poster page (14400x10800 pt) is capped to max dim and max pixel budget
        val (cadW, cadH) = PdfTools.fitBitmapSize(14400f, 10800f, 1440f, 1f, 2.5f)
        assertEquals(true, cadW <= PdfTools.MAX_BITMAP_DIM_PX && cadH <= PdfTools.MAX_BITMAP_DIM_PX)
        assertEquals(true, cadW.toLong() * cadH.toLong() <= PdfTools.MAX_BITMAP_PIXELS + 10_000L)

        // Extreme panoramic banner (20000x500 pt) is capped to max dim
        val (panW, panH) = PdfTools.fitBitmapSize(20000f, 500f, 1440f, 1f, 2.5f)
        assertEquals(PdfTools.MAX_BITMAP_DIM_PX, panW)
        assertEquals(true, panH >= 1)
    }

    @Test
    fun compressPreset_ordersQualityAndResolution() {
        assertEquals(3, PdfTools.CompressPreset.entries.size)
        val e = PdfTools.CompressPreset.EMAIL
        val b = PdfTools.CompressPreset.BALANCED
        val h = PdfTools.CompressPreset.HIGH_QUALITY
        assertEquals(true, e.maxSidePx < b.maxSidePx && b.maxSidePx < h.maxSidePx)
        assertEquals(true, e.jpegQuality < b.jpegQuality && b.jpegQuality < h.jpegQuality)
    }
}

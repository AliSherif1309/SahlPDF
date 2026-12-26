package com.sahl.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

class EmbeddedAnnotationsTest {

    @Test
    fun toNormRect_unrotatedAndRotated() {
        // Page 100x200, annot at top-right (80..90, 160..180)
        val r0 = EmbeddedAnnotations.toNormRect(80f, 160f, 90f, 180f, 0f, 0f, 100f, 200f, 0)
        assertEquals(0.8f, r0.left, 1e-4f)
        assertEquals(0.1f, r0.top, 1e-4f)
        assertEquals(0.9f, r0.right, 1e-4f)
        assertEquals(0.2f, r0.bottom, 1e-4f)

        // 90° clockwise: (uLeft=0.8..0.9, uTop=0.1..0.2) -> left=1-0.2=0.8, right=1-0.1=0.9, top=0.8, bottom=0.9
        val r90 = EmbeddedAnnotations.toNormRect(80f, 160f, 90f, 180f, 0f, 0f, 100f, 200f, 90)
        assertEquals(0.8f, r90.left, 1e-4f)
        assertEquals(0.8f, r90.top, 1e-4f)
        assertEquals(0.9f, r90.right, 1e-4f)
        assertEquals(0.9f, r90.bottom, 1e-4f)
    }

    @Test
    fun fromNormRect_roundTripsAcrossAllRotations() {
        val box = floatArrayOf(10f, 20f, 210f, 420f)
        val src = floatArrayOf(50f, 100f, 130f, 260f)
        for (rot in listOf(0, 90, 180, 270)) {
            val norm = EmbeddedAnnotations.toNormRect(src[0], src[1], src[2], src[3], box[0], box[1], box[2], box[3], rot)
            val back = EmbeddedAnnotations.fromNormRect(norm, box[0], box[1], box[2], box[3], rot)
            assertEquals(src[0], back[0], 1e-2f)
            assertEquals(src[1], back[1], 1e-2f)
            assertEquals(src[2], back[2], 1e-2f)
            assertEquals(src[3], back[3], 1e-2f)
        }
    }

    @Test
    fun freeTextDaString_encodesRgbColor() {
        assertEquals("/Helv 12.0 Tf 1.000 0.000 0.000 rg", EmbeddedAnnotations.freeTextDaString(0xFFFF0000.toInt()))
        assertEquals("/Helv 14.0 Tf 0.000 0.502 1.000 rg", EmbeddedAnnotations.freeTextDaString(0xFF0080FF.toInt(), 14f))
    }
}

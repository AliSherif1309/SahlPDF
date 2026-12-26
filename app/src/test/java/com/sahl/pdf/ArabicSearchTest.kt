package com.sahl.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicSearchTest {

    @Test
    fun normalize_stripsTashkeelTatweelAndNormalizesLetters() {
        assertEquals("الاسلام", ArabicSearch.normalize("الإِسْــــلَام"))
        assertEquals("مكتبه هدي", ArabicSearch.normalize("مَكْتَبَةُ هُدًى"))
        assertEquals("hello world", ArabicSearch.normalize("HeLLo WoRLd"))
    }

    @Test
    fun findMatches_mapsOffsetsToOriginalTextWithDiacriticsAndSnippets() {
        val text = "بِسْمِ اللَّهِ الرَّحْمَٰنِ الرَّحِيمِ — إِقْرَأْ بِاسْمِ رَبِّكَ"
        val hits = ArabicSearch.findMatches(text, "الله")
        assertEquals(1, hits.size)
        val m = hits[0]
        assertEquals("اللَّهِ", text.substring(m.origStart, m.origEndExclusive))
        assertTrue(m.snippet.contains("اللَّهِ"))
        assertEquals("اللَّهِ", m.snippet.substring(m.matchStartInSnippet, m.matchEndInSnippet))

        val alefHits = ArabicSearch.findMatches(text, "اقرا")
        assertEquals(1, alefHits.size)
        assertEquals("إِقْرَأْ", text.substring(alefHits[0].origStart, alefHits[0].origEndExclusive))
    }

    @Test
    fun normalizeAndFindMatches_handlesArabicIndicDigits() {
        assertEquals("عام 1446 هجري 2025", ArabicSearch.normalize("عام ١٤٤٦ هجري ٢٠٢٥"))
        val text = "الصفحة ١٢٣ من الكتاب"
        val hits = ArabicSearch.findMatches(text, "123")
        assertEquals(1, hits.size)
        assertEquals("١٢٣", text.substring(hits[0].origStart, hits[0].origEndExclusive))
    }
}

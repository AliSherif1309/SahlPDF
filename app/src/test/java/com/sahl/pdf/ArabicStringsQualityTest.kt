package com.sahl.pdf

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Host JVM checks only; no Android runtime or new dependencies. */
class ArabicStringsQualityTest {
    private fun strings(locale: String): Map<String, String> {
        val path = "src/main/res/$locale/strings.xml"
        val file = listOf(File(path), File("app", path)).first { it.isFile }
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        val nodes = factory.newDocumentBuilder().parse(file).getElementsByTagName("string")
        val result = linkedMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val key = node.attributes.getNamedItem("name").nodeValue
            assertTrue("Duplicate string: $key", key !in result)
            result[key] = node.textContent
        }
        return result
    }

    private val formats = Regex("%(?:[0-9]+\\$)?[-#+ 0,(<]*[0-9]*(?:\\.[0-9]+)?(?:[tT][a-zA-Z]|[a-zA-Z%])")

    @Test fun keysAndFormatArgumentsMatch() {
        val en = strings("values")
        val ar = strings("values-ar")
        assertEquals(en.keys, ar.keys)
        for ((key, value) in en) {
            fun args(text: String) = formats.findAll(text).map { it.value }.toList()
            val expected = args(value)
            val actual = args(ar.getValue(key))
            // Only explicitly indexed arguments may safely be reordered.
            if (expected.all { Regex("%[0-9]+\\$.*").matches(it) }) {
                assertEquals(key, expected.sorted(), actual.sorted())
            } else {
                assertEquals(key, expected, actual)
            }
        }
    }

    @Test fun arabicSpellingAndPunctuation() {
        val corrections = mapOf(
            "اعدادات" to "إعدادات", "اشعارات" to "إشعارات",
            "اضافة" to "إضافة", "الغاء" to "إلغاء", "اغلاق" to "إغلاق",
            "انشاء" to "إنشاء", "ايقاف" to "إيقاف", "اظهار" to "إظهار",
            "اخفاء" to "إخفاء", "اعادة" to "إعادة", "ارسال" to "إرسال",
            "اذن" to "إذن", "امس" to "أمس", "او" to "أو",
            "اكثر" to "أكثر", "اقل" to "أقل", "افضل" to "أفضل",
            "اسبوع" to "أسبوع", "اخرى" to "أخرى", "أخري" to "أخرى",
            "الاعدادات" to "الإعدادات", "الاشعارات" to "الإشعارات",
            "اضافه" to "إضافة", "إضافه" to "إضافة", "ملاحظه" to "ملاحظة",
            "صفحه" to "صفحة", "كلمه" to "كلمة", "الى" to "إلى",
            "إلي" to "إلى", "علي" to "على"
        )
        val arabic = Regex("\\p{IsArabic}")
        val word = Regex("[\\p{IsArabic}]+")
        val errors = mutableListOf<String>()
        for ((key, value) in strings("values-ar")) {
            if (!arabic.containsMatchIn(value)) continue
            for (match in word.findAll(value)) {
                val token = match.value.replace(Regex("\\p{M}"), "")
                val candidates = listOf(token, token.drop(1).takeIf { token.startsWith("و") || token.startsWith("ف") })
                val wrong = candidates.firstOrNull { it in corrections }
                if (wrong != null) errors += "$key: $wrong → ${corrections[wrong]}"
            }
            // Latin punctuation next to Arabic prose, not numeric formats or URLs.
            if (Regex("[\\p{IsArabic}]\\s*[,;?]|[,;?]\\s*[\\p{IsArabic}]").containsMatchIn(value)) {
                errors += "$key: use Arabic punctuation (، ؛ ؟)"
            }
        }
        assertTrue(errors.joinToString("\n"), errors.isEmpty())
    }
}

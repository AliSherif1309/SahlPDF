package com.sahl.pdf

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test

class UnionParityTest {
    private fun source(path: String): File =
        listOf(File("src/main", path), File("app/src/main", path)).first { it.isFile }

    private fun strings(path: String): Map<String, List<String>> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(source(path)).getElementsByTagName("string")
        val format = Regex("%(?:[0-9]+\\$)?[sdif]")
        return (0 until nodes.length).associate { index ->
            val node = nodes.item(index)
            node.attributes.getNamedItem("name").nodeValue to
                format.findAll(node.textContent).map { it.value }.sorted().toList()
        }
    }

    @Test fun bilingualParity() {
        val en = strings("res/values/strings.xml")
        val ar = strings("res/values-ar/strings.xml")
        assertEquals(en, ar)
        assertTrue(en.containsKey("union_short_label"))
    }

    @Test fun manifestRegistersUnion() {
        val manifest = source("AndroidManifest.xml").readText()
        assertTrue(manifest.contains("com.sahl.action.UNION_APP"))
        assertTrue(manifest.contains("com.sahl.union.short_label"))
        assertTrue(manifest.contains("android:value=\"90\""))
    }
}

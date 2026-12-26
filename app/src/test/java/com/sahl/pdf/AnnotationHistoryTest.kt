package com.sahl.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnotationHistoryTest {

    @Test
    fun undoRedoAcrossAllAnnotationTypesAndClearsRedoOnNewAction() {
        val h = AnnotationHistory(maxDepth = 5)
        assertFalse(h.canUndo)
        assertFalse(h.canRedo)

        val ann = Library.AnnotationEntry("a1", 0, listOf(NormRect(0.1f, 0.1f, 0.5f, 0.2f)), "hello", "", 0xFFFFF04D.toInt(), 1L)
        val ink = Library.InkStroke("i1", 0, 0xFF000000.toInt(), 0.004f, listOf(0.1f, 0.1f, 0.2f, 0.2f))
        val shape = Library.ShapeEntry("s1", 1, "arrow", 0.1f, 0.1f, 0.4f, 0.4f, 0xFFE53935.toInt(), 0.004f)
        val sig = Library.SignaturePlacement("g1", 2, NormRect(0.2f, 0.2f, 0.4f, 0.3f), 0xFF111C18.toInt(), emptyList(), "Approved")

        h.record(AnnotationHistory.Action.AddAnnotation(ann))
        h.record(AnnotationHistory.Action.AddInk(ink))
        h.record(AnnotationHistory.Action.AddShape(shape))
        h.record(AnnotationHistory.Action.AddSignature(sig))

        assertTrue(h.canUndo)
        assertFalse(h.canRedo)
        assertEquals(4, h.undoSize)

        assertEquals(AnnotationHistory.Action.AddSignature(sig), h.popUndo())
        assertEquals(AnnotationHistory.Action.AddShape(shape), h.popUndo())
        assertTrue(h.canRedo)
        assertEquals(2, h.redoSize)

        assertEquals(AnnotationHistory.Action.AddShape(shape), h.popRedo())
        assertEquals(1, h.redoSize)

        // New action clears remaining redo stack
        h.record(AnnotationHistory.Action.RemoveInk(ink))
        assertFalse(h.canRedo)
        assertEquals(4, h.undoSize)

        h.clear()
        assertNull(h.popUndo())
        assertNull(h.popRedo())
    }

    @Test
    fun enforcesMaxDepth() {
        val h = AnnotationHistory(maxDepth = 2)
        for (i in 1..4) {
            h.record(AnnotationHistory.Action.AddInk(Library.InkStroke("i$i", 0, 0, 0.004f, listOf(0f, 0f))))
        }
        assertEquals(2, h.undoSize)
        assertEquals("i4", (h.popUndo() as AnnotationHistory.Action.AddInk).stroke.id)
        assertEquals("i3", (h.popUndo() as AnnotationHistory.Action.AddInk).stroke.id)
        assertNull(h.popUndo())
    }

    @Test
    fun notesExporterFormatsGroupedMarkdownCleanly() {
        val items = listOf(
            NotesExporter.Item(page = 4, quote = "Second quote", note = "Note on p5"),
            NotesExporter.Item(page = 1, quote = "First   quote\nwith newline", note = ""),
            NotesExporter.Item(page = 1, quote = "", note = "Sticky reminder", author = "Ali"),
        )
        val out = NotesExporter.format("Report.pdf", { p -> "Page ${p + 1}" }, items)
        assertTrue(out.startsWith("# Report\n\n## Page 2\n"))
        assertTrue(out.contains("- «First quote with newline»"))
        assertTrue(out.contains("- [Ali] Sticky reminder"))
        assertTrue(out.contains("## Page 5\n- «Second quote»\n  Note on p5"))
        assertEquals("", NotesExporter.format("Empty.pdf", { "Page ${it + 1}" }, emptyList()))
    }
}

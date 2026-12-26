package com.sahl.pdf

/**
 * Unified, pure-Kotlin undo/redo stack for all Sahl PDF annotation actions
 * (highlights/markups, sticky notes, freehand ink, shapes, free text, and signatures).
 */
class AnnotationHistory(private val maxDepth: Int = 80) {

    sealed class Action {
        data class AddAnnotation(val entry: Library.AnnotationEntry) : Action()
        data class RemoveAnnotation(val entry: Library.AnnotationEntry) : Action()
        data class AddInk(val stroke: Library.InkStroke) : Action()
        data class RemoveInk(val stroke: Library.InkStroke) : Action()
        data class AddShape(val shape: Library.ShapeEntry) : Action()
        data class RemoveShape(val shape: Library.ShapeEntry) : Action()
        data class AddSignature(val sig: Library.SignaturePlacement) : Action()
        data class RemoveSignature(val sig: Library.SignaturePlacement) : Action()
    }

    private val undoStack = ArrayDeque<Action>()
    private val redoStack = ArrayDeque<Action>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoSize: Int get() = undoStack.size
    val redoSize: Int get() = redoStack.size

    fun record(action: Action) {
        undoStack.addLast(action)
        while (undoStack.size > maxDepth) undoStack.removeFirst()
        redoStack.clear()
    }

    fun popUndo(): Action? {
        if (undoStack.isEmpty()) return null
        val act = undoStack.removeLast()
        redoStack.addLast(act)
        while (redoStack.size > maxDepth) redoStack.removeFirst()
        return act
    }

    fun popRedo(): Action? {
        if (redoStack.isEmpty()) return null
        val act = redoStack.removeLast()
        undoStack.addLast(act)
        while (undoStack.size > maxDepth) undoStack.removeFirst()
        return act
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }
}

/**
 * Pure-Kotlin formatter that exports highlights, notes, and embedded annotations into a clean,
 * shareable summary grouped by page number.
 */
object NotesExporter {

    data class Item(
        val page: Int,
        val quote: String,
        val note: String,
        val author: String = "",
    )

    fun format(docTitle: String, pageLabel: (Int) -> String, items: List<Item>): String {
        if (items.isEmpty()) return ""
        val cleanTitle = docTitle.removeSuffix(".pdf").removeSuffix(".PDF").trim()
        val sb = StringBuilder()
        if (cleanTitle.isNotEmpty()) {
            sb.append("# ").append(cleanTitle).append("\n\n")
        }
        val grouped = items.sortedBy { it.page }.groupBy { it.page }
        var firstPage = true
        for ((page, entries) in grouped) {
            if (!firstPage) sb.append('\n')
            firstPage = false
            sb.append("## ").append(pageLabel(page)).append('\n')
            for (e in entries) {
                val q = e.quote.trim().replace(Regex("\\s+"), " ")
                val n = e.note.trim()
                val authorPrefix = if (e.author.isNotBlank()) "[${e.author.trim()}] " else ""
                when {
                    q.isNotEmpty() && n.isNotEmpty() -> {
                        sb.append("- ").append(authorPrefix).append("«").append(q).append("»\n")
                        sb.append("  ").append(n.replace("\n", "\n  ")).append('\n')
                    }
                    n.isNotEmpty() -> {
                        sb.append("- ").append(authorPrefix).append(n.replace("\n", "\n  ")).append('\n')
                    }
                    q.isNotEmpty() -> {
                        sb.append("- ").append(authorPrefix).append("«").append(q).append("»\n")
                    }
                }
            }
        }
        return sb.toString().trimEnd()
    }
}

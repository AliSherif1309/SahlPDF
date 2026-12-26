package com.sahl.pdf

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** One document in the recent-files library. */
data class Book(
    val key: String,
    val uri: String,
    val name: String,
    val size: Long,
    val pages: Int,
    val page: Int,
    val opened: Long,
)

/** Recent files and reading positions, kept in private SharedPreferences. */
object Library {
    private const val PREFS = "sahl_pdf_library"
    private const val MAX = 80

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(c: Context): List<Book> {
        val raw = prefs(c).getString("books", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Book(
                    o.getString("key"), o.getString("uri"), o.optString("name"),
                    o.optLong("size"), o.optInt("pages"), o.optInt("page"), o.optLong("opened"),
                )
            }.sortedByDescending { it.opened }
        } catch (_: Exception) { emptyList() }
    }

    private fun save(c: Context, books: List<Book>) {
        val kept = books.sortedByDescending { it.opened }.take(MAX)
        val arr = JSONArray()
        kept.forEach { b ->
            arr.put(JSONObject().apply {
                put("key", b.key); put("uri", b.uri); put("name", b.name); put("size", b.size)
                put("pages", b.pages); put("page", b.page); put("opened", b.opened)
            })
        }
        prefs(c).edit().putString("books", arr.toString()).apply()
        pruneRecentDirs(c, kept)
    }

    fun get(c: Context, key: String) = all(c).firstOrNull { it.key == key }

    fun upsert(c: Context, book: Book) {
        val rest = all(c).filter { it.key != book.key && it.uri != book.uri }
        save(c, rest + book)
    }

    fun updateBookMeta(c: Context, key: String, newUri: String? = null, newSize: Long? = null) {
        val existing = get(c, key) ?: return
        val updated = existing.copy(
            uri = newUri ?: existing.uri,
            size = if (newSize != null && newSize > 0L) newSize else existing.size,
        )
        if (updated == existing) return
        val rest = all(c).filter { it.key != key && (newUri == null || it.uri != newUri) }
        save(c, rest + updated)
    }

    fun setPage(c: Context, key: String, page: Int, pages: Int) {
        val b = get(c, key) ?: return
        upsert(c, b.copy(page = page, pages = pages))
    }

    fun remove(c: Context, key: String) {
        save(c, all(c).filter { it.key != key })
        unpin(c, key)
        thumb(c, key).delete()
        recentPdfDir(c, key).deleteRecursively()
    }

    // ---- pinned / favorites ------------------------------------------------------------

    enum class SortOrder { RECENT, NAME_ASC, SIZE_DESC, PROGRESS_DESC }

    fun pinnedKeys(c: Context): Set<String> =
        prefs(c).getStringSet("pinned_keys", emptySet())?.toSet() ?: emptySet()

    fun isPinned(c: Context, key: String): Boolean = key in pinnedKeys(c)

    fun togglePin(c: Context, key: String): Boolean {
        val cur = HashSet(pinnedKeys(c))
        val added = if (cur.contains(key)) { cur.remove(key); false } else { cur.add(key); true }
        prefs(c).edit().putStringSet("pinned_keys", cur).apply()
        return added
    }

    private fun unpin(c: Context, key: String) {
        val cur = pinnedKeys(c)
        if (key !in cur) return
        val next = HashSet(cur).apply { remove(key) }
        prefs(c).edit().putStringSet("pinned_keys", next).apply()
    }

    /** Pure sort helper for unit testing and MainActivity list sorting (pinned items float first). */
    fun <T> sortItems(
        items: List<T>,
        order: SortOrder,
        isPinned: (T) -> Boolean,
        nameOf: (T) -> String,
        sizeOf: (T) -> Long,
        dateOf: (T) -> Long,
        progressOf: (T) -> Float,
    ): List<T> {
        val cmp = when (order) {
            SortOrder.RECENT -> compareByDescending<T> { isPinned(it) }.thenByDescending { dateOf(it) }
            SortOrder.NAME_ASC -> compareByDescending<T> { isPinned(it) }.thenBy { ArabicSearch.normalize(nameOf(it)) }
            SortOrder.SIZE_DESC -> compareByDescending<T> { isPinned(it) }.thenByDescending { sizeOf(it) }
            SortOrder.PROGRESS_DESC -> compareByDescending<T> { isPinned(it) }.thenByDescending { progressOf(it) }.thenByDescending { dateOf(it) }
        }
        return items.sortedWith(cmp)
    }

    fun thumb(c: Context, key: String): File {
        val dir = File(c.filesDir, "thumbs").apply { mkdirs() }
        return File(dir, sha1(key) + ".jpg")
    }

    private fun recentPdfDir(c: Context, key: String): File =
        File(File(c.filesDir, "recent_pdfs"), sha1(key))

    private fun pruneRecentDirs(c: Context, kept: List<Book>) {
        val root = File(c.filesDir, "recent_pdfs")
        val dirs = root.listFiles() ?: return
        val keepHashes = kept.mapTo(HashSet(kept.size)) { sha1(it.key) }
        for (d in dirs) {
            if (d.isDirectory && d.name !in keepHashes) {
                runCatching { d.deleteRecursively() }
            }
        }
    }

    /** Stable identity for a document: name + size when known (same file via different apps), else the uri. */
    fun keyFor(uri: Uri, name: String, size: Long) = if (size > 0 && name.isNotBlank()) "$name|$size" else uri.toString()

    internal fun keyFor(uri: String, name: String, size: Long) =
        if (size > 0 && name.isNotBlank()) "$name|$size" else uri

    private fun normalizedDocName(name: String): String =
        name.trim().lowercase().removeSuffix(".pdf").trim()

    /**
     * Resolves a stable document key against existing [books] so bookmarks, notes, and reading
     * positions are preserved across in-place edits, provider differences, or missing size metadata,
     * and duplicate Recent entries are avoided.
     */
    fun resolveKey(
        books: List<Book>,
        hintKey: String?,
        uri: String,
        name: String,
        size: Long,
        hasMetadata: (String) -> Boolean = { false },
    ): String {
        if (!hintKey.isNullOrBlank() && books.any { it.key == hintKey }) return hintKey
        val computed = keyFor(uri, name, size)
        if (books.any { it.key == computed }) return computed

        val sameUri = books.filter { it.uri == uri }
        if (sameUri.isNotEmpty()) {
            return (sameUri.firstOrNull { hasMetadata(it.key) } ?: sameUri.first()).key
        }

        val norm = normalizedDocName(name)
        if (norm.isNotEmpty()) {
            val sameName = books.filter { b ->
                normalizedDocName(b.name) == norm &&
                    (size <= 0L || b.size <= 0L || b.size == size)
            }
            sameName.firstOrNull { hasMetadata(it.key) }?.let { return it.key }
            if (sameName.size == 1) return sameName[0].key
        }
        return computed
    }

    fun hasSavedMetadata(c: Context, docKey: String): Boolean {
        val h = sha1(docKey)
        return bookmarkPrefs(c).contains(h) ||
            notePrefs(c).contains(h) ||
            inkPrefs(c).contains(h) ||
            shapePrefs(c).contains(h) ||
            sigPlacementPrefs(c).contains(h)
    }

    fun describe(c: Context, uri: Uri): Pair<String, Long> {
        var name = ""
        var size = -1L
        try {
            if (uri.scheme == "file") {
                val f = File(uri.path ?: "")
                name = f.name; size = f.length()
            } else {
                c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cur ->
                    if (cur.moveToFirst()) {
                        if (!cur.isNull(0)) name = cur.getString(0)
                        if (!cur.isNull(1)) size = cur.getLong(1)
                    }
                }
            }
        } catch (_: Exception) { }
        if (name.isBlank()) name = uri.lastPathSegment?.substringAfterLast('/') ?: "document.pdf"
        return name to size
    }

    fun keepAccess(c: Context, uri: Uri, flags: Int): Boolean {
        if (uri.scheme != "content") return false
        if (flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0) {
            try { c.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
        }
        return try {
            c.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        } catch (_: Exception) { false }
    }

    fun needsLocalCopy(
        scheme: String?,
        authority: String?,
        packageName: String,
        hasPersistablePermission: Boolean,
    ): Boolean {
        if (scheme != "content") return false
        if (hasPersistablePermission) return false
        if (authority.isNullOrBlank()) return false
        if (authority == android.provider.MediaStore.AUTHORITY) return false
        if (authority == "$packageName.scanprovider") return false
        return true
    }

    fun sanitizePdfFileName(name: String): String {
        val cleaned = name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("""[\\/:*?"<>|\u0000-\u001F]+"""), "_")
            .replace("..", "_")
            .trim()
        val base = cleaned.ifBlank { "document.pdf" }
        return if (base.lowercase().endsWith(".pdf")) base else "$base.pdf"
    }

    private const val MAX_LOCAL_COPY_BYTES = 100L * 1024L * 1024L

    fun cacheLocalCopy(c: Context, uri: Uri, key: String, displayName: String): Pair<Uri, Long>? {
        val hash = sha1(key)
        val safeName = sanitizePdfFileName(displayName)
        val dir = File(File(c.filesDir, "recent_pdfs"), hash).apply { mkdirs() }
        val dst = File(dir, safeName)
        if (dst.exists() && dst.length() > 0L) {
            return SahlFileProvider.recentPdfUriFor(c, hash, safeName) to dst.length()
        }
        val tmp = File(dir, "$safeName.tmp")
        return try {
            val inp = c.contentResolver.openInputStream(uri) ?: return null
            var total = 0L
            inp.use { src ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(32768)
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_LOCAL_COPY_BYTES) {
                            runCatching { tmp.delete() }
                            return null
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            if (total <= 0L) {
                runCatching { tmp.delete() }
                return null
            }
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) {
                tmp.inputStream().use { s -> dst.outputStream().use { o -> s.copyTo(o) } }
                runCatching { tmp.delete() }
            }
            SahlFileProvider.recentPdfUriFor(c, hash, safeName) to total
        } catch (_: Throwable) {
            runCatching { tmp.delete() }
            null
        }
    }

    // ---- bookmarks ---------------------------------------------------------------------

    data class BookmarkEntry(val page: Int, val label: String, val added: Long)

    private fun bookmarkPrefs(c: Context) = c.getSharedPreferences("sahl_pdf_bookmarks", Context.MODE_PRIVATE)

    fun bookmarks(c: Context, docKey: String): List<BookmarkEntry> {
        val raw = bookmarkPrefs(c).getString(sha1(docKey), null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                BookmarkEntry(o.getInt("page"), o.optString("label"), o.optLong("added"))
            }.sortedBy { it.page }
        } catch (_: Exception) { emptyList() }
    }

    private fun saveBookmarks(c: Context, docKey: String, list: List<BookmarkEntry>) {
        val arr = JSONArray()
        list.sortedBy { it.page }.forEach { b ->
            arr.put(JSONObject().apply {
                put("page", b.page); put("label", b.label); put("added", b.added)
            })
        }
        bookmarkPrefs(c).edit().putString(sha1(docKey), arr.toString()).apply()
    }

    fun isBookmarked(c: Context, docKey: String, page: Int): Boolean =
        bookmarks(c, docKey).any { it.page == page }

    fun toggleBookmark(c: Context, docKey: String, page: Int, label: String): Boolean {
        val current = bookmarks(c, docKey)
        return if (current.any { it.page == page }) {
            saveBookmarks(c, docKey, current.filter { it.page != page })
            false
        } else {
            saveBookmarks(c, docKey, current + BookmarkEntry(page, label, System.currentTimeMillis()))
            true
        }
    }

    fun removeBookmark(c: Context, docKey: String, page: Int) {
        saveBookmarks(c, docKey, bookmarks(c, docKey).filter { it.page != page })
    }

    // ---- highlights & notes ------------------------------------------------------------

    data class AnnotationEntry(
        val id: String,
        val page: Int,
        val rects: List<NormRect>,
        val text: String,
        val note: String,
        val color: Int,
        val added: Long,
        val style: String = "highlight",
    )

    private fun notePrefs(c: Context) = c.getSharedPreferences("sahl_pdf_notes", Context.MODE_PRIVATE)

    fun annotations(c: Context, docKey: String): List<AnnotationEntry> {
        val raw = notePrefs(c).getString(sha1(docKey), null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val ra = o.getJSONArray("rects")
                val rects = (0 until ra.length()).map { j ->
                    val r = ra.getJSONObject(j)
                    NormRect(
                        r.getDouble("l").toFloat(), r.getDouble("t").toFloat(),
                        r.getDouble("r").toFloat(), r.getDouble("b").toFloat(),
                    )
                }
                AnnotationEntry(
                    o.getString("id"), o.getInt("page"), rects,
                    o.optString("text"), o.optString("note"),
                    o.optInt("color", 0x66F5C84C), o.optLong("added"),
                    o.optString("style", "highlight"),
                )
            }.sortedBy { it.page }
        } catch (_: Exception) { emptyList() }
    }

    private fun saveAnnotations(c: Context, docKey: String, list: List<AnnotationEntry>) {
        val arr = JSONArray()
        list.sortedBy { it.page }.forEach { a ->
            val ra = JSONArray()
            a.rects.forEach { r ->
                ra.put(JSONObject().apply {
                    put("l", r.left.toDouble()); put("t", r.top.toDouble())
                    put("r", r.right.toDouble()); put("b", r.bottom.toDouble())
                })
            }
            arr.put(JSONObject().apply {
                put("id", a.id); put("page", a.page); put("rects", ra)
                put("text", a.text); put("note", a.note); put("color", a.color)
                put("added", a.added); put("style", a.style)
            })
        }
        notePrefs(c).edit().putString(sha1(docKey), arr.toString()).apply()
    }

    fun addAnnotation(
        c: Context,
        docKey: String,
        page: Int,
        rects: List<NormRect>,
        text: String,
        note: String,
        color: Int = 0x66F5C84C,
        style: String = "highlight",
    ): AnnotationEntry {
        val entry = AnnotationEntry(java.util.UUID.randomUUID().toString(), page, rects, text, note, color, System.currentTimeMillis(), style)
        saveAnnotations(c, docKey, annotations(c, docKey) + entry)
        return entry
    }

    fun updateAnnotationNote(c: Context, docKey: String, id: String, note: String) {
        saveAnnotations(c, docKey, annotations(c, docKey).map { if (it.id == id) it.copy(note = note) else it })
    }

    fun updateAnnotationColor(c: Context, docKey: String, id: String, color: Int): List<AnnotationEntry> {
        val next = annotations(c, docKey).map { if (it.id == id) it.copy(color = color) else it }
        saveAnnotations(c, docKey, next)
        return next
    }

    fun updateAnnotationStyle(c: Context, docKey: String, id: String, style: String): List<AnnotationEntry> {
        val next = annotations(c, docKey).map { if (it.id == id) it.copy(style = style) else it }
        saveAnnotations(c, docKey, next)
        return next
    }

    fun moveAnnotation(c: Context, docKey: String, id: String, rects: List<NormRect>): List<AnnotationEntry> {
        val next = annotations(c, docKey).map { if (it.id == id) it.copy(rects = rects) else it }
        saveAnnotations(c, docKey, next)
        return next
    }

    fun removeAnnotation(c: Context, docKey: String, id: String) {
        saveAnnotations(c, docKey, annotations(c, docKey).filter { it.id != id })
    }

    fun restoreAnnotation(c: Context, docKey: String, entry: AnnotationEntry): List<AnnotationEntry> {
        val cur = annotations(c, docKey)
        val next = if (cur.any { it.id == entry.id }) cur else cur + entry
        saveAnnotations(c, docKey, next)
        return next
    }

    // ---- freehand ink strokes ----------------------------------------------------------

    data class InkStroke(
        val id: String,
        val page: Int,
        val color: Int,
        val width: Float,
        val points: List<Float>, // flat [x0, y0, x1, y1, ...] in normalized [0..1] page coords
    )

    private fun inkPrefs(c: Context) = c.getSharedPreferences("sahl_pdf_inks", Context.MODE_PRIVATE)

    fun inks(c: Context, docKey: String): List<InkStroke> {
        val raw = inkPrefs(c).getString(sha1(docKey), null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val pa = o.getJSONArray("pts")
                val pts = ArrayList<Float>(pa.length())
                for (j in 0 until pa.length()) pts += pa.getDouble(j).toFloat()
                InkStroke(o.getString("id"), o.getInt("page"), o.getInt("color"), o.optDouble("w", 0.004).toFloat(), pts)
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun saveInks(c: Context, docKey: String, list: List<InkStroke>) {
        val arr = JSONArray()
        list.forEach { s ->
            val pa = JSONArray()
            s.points.forEach { pa.put(it.toDouble()) }
            arr.put(JSONObject().apply {
                put("id", s.id); put("page", s.page); put("color", s.color)
                put("w", s.width.toDouble()); put("pts", pa)
            })
        }
        inkPrefs(c).edit().putString(sha1(docKey), arr.toString()).apply()
    }

    fun addInk(c: Context, docKey: String, page: Int, color: Int, width: Float, points: List<Float>): InkStroke {
        val stroke = InkStroke(java.util.UUID.randomUUID().toString(), page, color, width, points)
        saveInks(c, docKey, inks(c, docKey) + stroke)
        return stroke
    }

    fun undoInk(c: Context, docKey: String): List<InkStroke> {
        val cur = inks(c, docKey)
        if (cur.isEmpty()) return cur
        val next = cur.dropLast(1)
        saveInks(c, docKey, next)
        return next
    }

    fun removeInk(c: Context, docKey: String, id: String): List<InkStroke> {
        val next = inks(c, docKey).filter { it.id != id }
        saveInks(c, docKey, next)
        return next
    }

    fun restoreInk(c: Context, docKey: String, stroke: InkStroke): List<InkStroke> {
        val cur = inks(c, docKey)
        val next = if (cur.any { it.id == stroke.id }) cur else cur + stroke
        saveInks(c, docKey, next)
        return next
    }

    // ---- shapes & free text ------------------------------------------------------------

    data class ShapeEntry(
        val id: String,
        val page: Int,
        val kind: String, // "rect", "circle", "arrow", "text"
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val color: Int,
        val width: Float,
        val text: String = "",
    )

    private fun shapePrefs(c: Context) = c.getSharedPreferences("sahl_pdf_shapes", Context.MODE_PRIVATE)

    fun shapes(c: Context, docKey: String): List<ShapeEntry> {
        val raw = shapePrefs(c).getString(sha1(docKey), null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                ShapeEntry(
                    o.getString("id"), o.getInt("page"), o.getString("kind"),
                    o.getDouble("x1").toFloat(), o.getDouble("y1").toFloat(),
                    o.getDouble("x2").toFloat(), o.getDouble("y2").toFloat(),
                    o.getInt("color"), o.optDouble("w", 0.004).toFloat(), o.optString("text"),
                )
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun saveShapes(c: Context, docKey: String, list: List<ShapeEntry>) {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id); put("page", s.page); put("kind", s.kind)
                put("x1", s.x1.toDouble()); put("y1", s.y1.toDouble())
                put("x2", s.x2.toDouble()); put("y2", s.y2.toDouble())
                put("color", s.color); put("w", s.width.toDouble()); put("text", s.text)
            })
        }
        shapePrefs(c).edit().putString(sha1(docKey), arr.toString()).apply()
    }

    fun addShape(
        c: Context,
        docKey: String,
        page: Int,
        kind: String,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        color: Int,
        width: Float,
        text: String = "",
    ): ShapeEntry {
        val s = ShapeEntry(java.util.UUID.randomUUID().toString(), page, kind, x1, y1, x2, y2, color, width, text)
        saveShapes(c, docKey, shapes(c, docKey) + s)
        return s
    }

    fun updateShapeText(c: Context, docKey: String, id: String, text: String): List<ShapeEntry> {
        val next = shapes(c, docKey).map { if (it.id == id) it.copy(text = text) else it }
        saveShapes(c, docKey, next)
        return next
    }

    fun moveShape(c: Context, docKey: String, id: String, x1: Float, y1: Float, x2: Float, y2: Float): List<ShapeEntry> {
        val next = shapes(c, docKey).map { if (it.id == id) it.copy(x1 = x1, y1 = y1, x2 = x2, y2 = y2) else it }
        saveShapes(c, docKey, next)
        return next
    }

    fun removeShape(c: Context, docKey: String, id: String): List<ShapeEntry> {
        val next = shapes(c, docKey).filter { it.id != id }
        saveShapes(c, docKey, next)
        return next
    }

    fun restoreShape(c: Context, docKey: String, shape: ShapeEntry): List<ShapeEntry> {
        val cur = shapes(c, docKey)
        val next = if (cur.any { it.id == shape.id }) cur else cur + shape
        saveShapes(c, docKey, next)
        return next
    }

    fun updateShapeColor(c: Context, docKey: String, id: String, color: Int): List<ShapeEntry> {
        val next = shapes(c, docKey).map { if (it.id == id) it.copy(color = color) else it }
        saveShapes(c, docKey, next)
        return next
    }

    // ---- saved signatures & per-doc placements -----------------------------------------

    data class SavedSignature(
        val id: String,
        val name: String,
        val color: Int,
        val strokes: List<List<Float>>, // each stroke is normalized [0..1] inside signature pad
    )

    data class SignaturePlacement(
        val id: String,
        val page: Int,
        val rect: NormRect,
        val color: Int,
        val strokes: List<List<Float>>,
        val stampText: String = "",
    )

    private fun sigTemplatePrefs(c: Context) = c.getSharedPreferences("sahl_pdf_signatures", Context.MODE_PRIVATE)
    private fun sigPlacementPrefs(c: Context) = c.getSharedPreferences("sahl_pdf_sig_placements", Context.MODE_PRIVATE)

    fun savedSignatures(c: Context): List<SavedSignature> {
        val raw = sigTemplatePrefs(c).getString("templates", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val sa = o.getJSONArray("strokes")
                val strokes = (0 until sa.length()).map { j ->
                    val pa = sa.getJSONArray(j)
                    (0 until pa.length()).map { k -> pa.getDouble(k).toFloat() }
                }
                SavedSignature(o.getString("id"), o.optString("name"), o.optInt("color", 0xFF111C18.toInt()), strokes)
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun saveSavedSignatures(c: Context, list: List<SavedSignature>) {
        val arr = JSONArray()
        list.forEach { s ->
            val sa = JSONArray()
            s.strokes.forEach { pts ->
                val pa = JSONArray()
                pts.forEach { pa.put(it.toDouble()) }
                sa.put(pa)
            }
            arr.put(JSONObject().apply {
                put("id", s.id); put("name", s.name); put("color", s.color); put("strokes", sa)
            })
        }
        sigTemplatePrefs(c).edit().putString("templates", arr.toString()).apply()
    }

    fun addSavedSignature(c: Context, name: String, color: Int, strokes: List<List<Float>>): SavedSignature {
        val item = SavedSignature(java.util.UUID.randomUUID().toString(), name, color, strokes)
        saveSavedSignatures(c, savedSignatures(c) + item)
        return item
    }

    fun removeSavedSignature(c: Context, id: String): List<SavedSignature> {
        val next = savedSignatures(c).filter { it.id != id }
        saveSavedSignatures(c, next)
        return next
    }

    fun signatures(c: Context, docKey: String): List<SignaturePlacement> {
        val raw = sigPlacementPrefs(c).getString(sha1(docKey), null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val r = o.getJSONObject("rect")
                val rect = NormRect(
                    r.getDouble("l").toFloat(), r.getDouble("t").toFloat(),
                    r.getDouble("r").toFloat(), r.getDouble("b").toFloat(),
                )
                val sa = o.getJSONArray("strokes")
                val strokes = (0 until sa.length()).map { j ->
                    val pa = sa.getJSONArray(j)
                    (0 until pa.length()).map { k -> pa.getDouble(k).toFloat() }
                }
                SignaturePlacement(
                    o.getString("id"), o.getInt("page"), rect,
                    o.optInt("color", 0xFF111C18.toInt()), strokes, o.optString("stamp"),
                )
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun saveSignatures(c: Context, docKey: String, list: List<SignaturePlacement>) {
        val arr = JSONArray()
        list.forEach { s ->
            val sa = JSONArray()
            s.strokes.forEach { pts ->
                val pa = JSONArray()
                pts.forEach { pa.put(it.toDouble()) }
                sa.put(pa)
            }
            arr.put(JSONObject().apply {
                put("id", s.id); put("page", s.page); put("color", s.color)
                put("stamp", s.stampText)
                put("rect", JSONObject().apply {
                    put("l", s.rect.left.toDouble()); put("t", s.rect.top.toDouble())
                    put("r", s.rect.right.toDouble()); put("b", s.rect.bottom.toDouble())
                })
                put("strokes", sa)
            })
        }
        sigPlacementPrefs(c).edit().putString(sha1(docKey), arr.toString()).apply()
    }

    fun addSignature(
        c: Context,
        docKey: String,
        page: Int,
        rect: NormRect,
        color: Int,
        strokes: List<List<Float>>,
        stampText: String = "",
    ): SignaturePlacement {
        val entry = SignaturePlacement(java.util.UUID.randomUUID().toString(), page, rect, color, strokes, stampText)
        saveSignatures(c, docKey, signatures(c, docKey) + entry)
        return entry
    }

    fun updateSignatureRect(c: Context, docKey: String, id: String, rect: NormRect): List<SignaturePlacement> {
        val next = signatures(c, docKey).map { if (it.id == id) it.copy(rect = rect) else it }
        saveSignatures(c, docKey, next)
        return next
    }

    fun removeSignature(c: Context, docKey: String, id: String): List<SignaturePlacement> {
        val next = signatures(c, docKey).filter { it.id != id }
        saveSignatures(c, docKey, next)
        return next
    }

    fun restoreSignature(c: Context, docKey: String, sig: SignaturePlacement): List<SignaturePlacement> {
        val cur = signatures(c, docKey)
        val next = if (cur.any { it.id == sig.id }) cur else cur + sig
        saveSignatures(c, docKey, next)
        return next
    }

    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }
}

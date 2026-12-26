package com.sahl.pdf

import android.content.Context
import android.graphics.Color
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLine
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquareCircle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * A native ISO 32000 annotation embedded inside the PDF file (e.g. from Xodo, Adobe Acrobat, etc.).
 */
data class EmbeddedAnnotation(
    val page: Int,
    val indexOnPage: Int,
    val subtype: String,
    val contents: String,
    val author: String,
    val bounds: NormRect,
    val snippet: String = "",
)

/**
 * A fillable AcroForm field (text field or checkbox) on a PDF page.
 */
data class FormField(
    val page: Int,
    val fieldName: String,
    val kind: String, // "text" or "checkbox"
    val value: String,
    val checked: Boolean,
    val bounds: NormRect,
)

/** Combined result of embedded annotations and AcroForm fields from a single PDF parse. */
data class LoadedEmbedded(
    val annotations: List<EmbeddedAnnotation>,
    val formFields: List<FormField>,
)

/**
 * Reads, updates, and deletes native embedded PDF annotations using Apache PDFBox-Android.
 */
object EmbeddedAnnotations {
    private val inited = AtomicBoolean(false)

    private fun ensureInit(c: Context) {
        if (inited.compareAndSet(false, true)) {
            PDFBoxResourceLoader.init(c.applicationContext)
        }
    }

    /** Converts a PDF bottom-left-origin rect to normalized [0..1] top-left-origin coordinates, honoring page rotation. */
    fun toNormRect(
        llx: Float,
        lly: Float,
        urx: Float,
        ury: Float,
        boxLlx: Float,
        boxLly: Float,
        boxUrx: Float,
        boxUry: Float,
        rotationDeg: Int,
    ): NormRect {
        val bw = (boxUrx - boxLlx).coerceAtLeast(1f)
        val bh = (boxUry - boxLly).coerceAtLeast(1f)
        val uLeft = ((llx - boxLlx) / bw).coerceIn(0f, 1f)
        val uRight = ((urx - boxLlx) / bw).coerceIn(0f, 1f)
        val uTop = ((boxUry - ury) / bh).coerceIn(0f, 1f)
        val uBottom = ((boxUry - lly) / bh).coerceIn(0f, 1f)
        val (l, t, r, b) = when (((rotationDeg % 360) + 360) % 360) {
            90 -> floatArrayOf(1f - uBottom, uLeft, 1f - uTop, uRight)
            180 -> floatArrayOf(1f - uRight, 1f - uBottom, 1f - uLeft, 1f - uTop)
            270 -> floatArrayOf(uTop, 1f - uRight, uBottom, 1f - uLeft)
            else -> floatArrayOf(uLeft, uTop, uRight, uBottom)
        }
        return NormRect(
            minOf(l, r).coerceIn(0f, 1f),
            minOf(t, b).coerceIn(0f, 1f),
            maxOf(l, r).coerceIn(0f, 1f),
            maxOf(t, b).coerceIn(0f, 1f),
        )
    }

    /** Inverse of [toNormRect] for a single normalized [0..1] point -> PDF (x, y) in page space. */
    fun fromNormPoint(
        nx: Float,
        ny: Float,
        boxLlx: Float,
        boxLly: Float,
        boxUrx: Float,
        boxUry: Float,
        rotationDeg: Int,
    ): Pair<Float, Float> {
        val bw = (boxUrx - boxLlx).coerceAtLeast(1f)
        val bh = (boxUry - boxLly).coerceAtLeast(1f)
        val cx = nx.coerceIn(0f, 1f)
        val cy = ny.coerceIn(0f, 1f)
        val (ux, uy) = when (((rotationDeg % 360) + 360) % 360) {
            90 -> cy to (1f - cx)
            180 -> (1f - cx) to (1f - cy)
            270 -> (1f - cy) to cx
            else -> cx to cy
        }
        return (boxLlx + ux * bw) to (boxUry - uy * bh)
    }

    /** Inverse of [toNormRect] -> floatArrayOf(llx, lly, urx, ury). */
    fun fromNormRect(
        nr: NormRect,
        boxLlx: Float,
        boxLly: Float,
        boxUrx: Float,
        boxUry: Float,
        rotationDeg: Int,
    ): FloatArray {
        val (x1, y1) = fromNormPoint(nr.left, nr.top, boxLlx, boxLly, boxUrx, boxUry, rotationDeg)
        val (x2, y2) = fromNormPoint(nr.right, nr.bottom, boxLlx, boxLly, boxUrx, boxUry, rotationDeg)
        return floatArrayOf(min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2))
    }

    private fun toPdColor(color: Int): PDColor {
        val r = Color.red(color) / 255f
        val g = Color.green(color) / 255f
        val b = Color.blue(color) / 255f
        return PDColor(floatArrayOf(r, g, b), PDDeviceRGB.INSTANCE)
    }

    internal fun freeTextDaString(color: Int, fontSizePt: Float = 12f): String {
        val r = ((color ushr 16) and 0xFF) / 255f
        val g = ((color ushr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        return String.format(java.util.Locale.US, "/Helv %.1f Tf %.3f %.3f %.3f rg", fontSizePt, r, g, b)
    }

    /** Loads all interactive/commented native PDF annotations and AcroForm fields in a single pass. */
    fun loadAll(c: Context, uri: Uri, password: String? = null): LoadedEmbedded {
        ensureInit(c)
        val stream = try { c.contentResolver.openInputStream(uri) } catch (_: Throwable) { null }
            ?: return LoadedEmbedded(emptyList(), emptyList())
        stream.use { ins ->
            val doc = try {
                if (password.isNullOrEmpty()) PDDocument.load(ins, MemoryUsageSetting.setupTempFileOnly())
                else PDDocument.load(ins, password, MemoryUsageSetting.setupTempFileOnly())
            } catch (_: Throwable) {
                return LoadedEmbedded(emptyList(), emptyList())
            }
            doc.use { pd ->
                return LoadedEmbedded(
                    annotations = extractAnnotations(pd),
                    formFields = extractFormFields(pd),
                )
            }
        }
    }

    /** Loads all interactive/commented native PDF annotations from [uri]. */
    fun load(c: Context, uri: Uri, password: String? = null): List<EmbeddedAnnotation> {
        ensureInit(c)
        val stream = try { c.contentResolver.openInputStream(uri) } catch (_: Throwable) { null } ?: return emptyList()
        stream.use { ins ->
            val doc = try {
                if (password.isNullOrEmpty()) PDDocument.load(ins, MemoryUsageSetting.setupTempFileOnly())
                else PDDocument.load(ins, password, MemoryUsageSetting.setupTempFileOnly())
            } catch (_: Throwable) {
                return emptyList()
            }
            doc.use { pd ->
                return extractAnnotations(pd)
            }
        }
    }

    private fun extractAnnotations(pd: PDDocument): List<EmbeddedAnnotation> {
        val out = ArrayList<EmbeddedAnnotation>()
        for (pageIdx in 0 until pd.numberOfPages) {
            val page = pd.getPage(pageIdx)
            val box = page.cropBox ?: page.mediaBox ?: continue
            val rot = page.rotation
            val annots = try { page.annotations } catch (_: Throwable) { emptyList() }
            for ((idx, a) in annots.withIndex()) {
                val sub = a.subtype ?: continue
                if (sub == "Link" || sub == "Widget" || sub == "Popup") continue
                val contents = a.contents?.trim().orEmpty()
                val author = (a as? PDAnnotationMarkup)?.titlePopup?.trim().orEmpty()
                val rect = a.rectangle ?: continue
                val norm = toNormRect(
                    rect.lowerLeftX, rect.lowerLeftY, rect.upperRightX, rect.upperRightY,
                    box.lowerLeftX, box.lowerLeftY, box.upperRightX, box.upperRightY,
                    rot,
                )
                out += EmbeddedAnnotation(pageIdx, idx, sub, contents, author, norm)
            }
        }
        return out
    }

    /** Updates [newContents] of the annotation at ([pageIdx], [annotIndex]) and writes the modified PDF to [out]. */
    fun updateContents(
        c: Context,
        srcUri: Uri,
        password: String?,
        pageIdx: Int,
        annotIndex: Int,
        newContents: String,
        out: OutputStream,
    ): Boolean {
        ensureInit(c)
        val ins = c.contentResolver.openInputStream(srcUri) ?: return false
        ins.use { stream ->
            val pd = if (password.isNullOrEmpty()) PDDocument.load(stream, MemoryUsageSetting.setupTempFileOnly())
            else PDDocument.load(stream, password, MemoryUsageSetting.setupTempFileOnly())
            pd.use { doc ->
                if (pageIdx !in 0 until doc.numberOfPages) return false
                val annots = doc.getPage(pageIdx).annotations
                if (annotIndex !in annots.indices) return false
                annots[annotIndex].contents = newContents
                doc.save(out)
                return true
            }
        }
    }

    /** Deletes the annotation at ([pageIdx], [annotIndex]) and writes the modified PDF to [out]. */
    fun deleteAnnotation(
        c: Context,
        srcUri: Uri,
        password: String?,
        pageIdx: Int,
        annotIndex: Int,
        out: OutputStream,
    ): Boolean {
        ensureInit(c)
        val ins = c.contentResolver.openInputStream(srcUri) ?: return false
        ins.use { stream ->
            val pd = if (password.isNullOrEmpty()) PDDocument.load(stream, MemoryUsageSetting.setupTempFileOnly())
            else PDDocument.load(stream, password, MemoryUsageSetting.setupTempFileOnly())
            pd.use { doc ->
                if (pageIdx !in 0 until doc.numberOfPages) return false
                val page = doc.getPage(pageIdx)
                val annots = page.annotations
                if (annotIndex !in annots.indices) return false
                val removed = annots.removeAt(annotIndex)
                // Also remove linked Popup if present
                val popup = (removed as? PDAnnotationMarkup)?.popup
                if (popup != null) annots.remove(popup)
                page.annotations = annots
                doc.save(out)
                return true
            }
        }
    }

    /**
     * Saves Sahl highlights, markups, sticky notes, ink strokes, shapes, free text, and signatures
     * as native ISO 32000 PDF annotations so they remain editable in Adobe Acrobat, Xodo, and Preview.
     */
    fun saveAnnotations(
        c: Context,
        srcUri: Uri,
        password: String?,
        annotations: List<Library.AnnotationEntry>,
        inks: List<Library.InkStroke>,
        shapes: List<Library.ShapeEntry>,
        signatures: List<Library.SignaturePlacement>,
        out: OutputStream,
    ): Boolean {
        ensureInit(c)
        val ins = c.contentResolver.openInputStream(srcUri) ?: return false
        ins.use { stream ->
            val pd = if (password.isNullOrEmpty()) PDDocument.load(stream, MemoryUsageSetting.setupTempFileOnly())
            else PDDocument.load(stream, password, MemoryUsageSetting.setupTempFileOnly())
            pd.use { doc ->
                val pageCount = doc.numberOfPages

                for (a in annotations) {
                    if (a.page !in 0 until pageCount || a.rects.isEmpty()) continue
                    val page = doc.getPage(a.page)
                    val box = page.cropBox ?: page.mediaBox ?: continue
                    val rot = page.rotation
                    val notePlain = if (a.note.isNotBlank()) NoteFormat.decode(a.note).toString().trim() else ""

                    if (a.style == "sticky") {
                        val coords = fromNormRect(a.rects.first(), box.lowerLeftX, box.lowerLeftY, box.upperRightX, box.upperRightY, rot)
                        val sticky = PDAnnotationText().apply {
                            rectangle = PDRectangle(coords[0], coords[1], max(18f, coords[2] - coords[0]), max(18f, coords[3] - coords[1]))
                            color = toPdColor(a.color)
                            contents = notePlain.ifBlank { a.text }
                            titlePopup = "Sahl PDF"
                            name = PDAnnotationText.NAME_NOTE
                        }
                        page.annotations.add(sticky)
                        continue
                    }

                    val subType = when (a.style) {
                        "underline" -> PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE
                        "strikeout" -> PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT
                        "squiggly" -> PDAnnotationTextMarkup.SUB_TYPE_SQUIGGLY
                        else -> PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT
                    }
                    val quads = FloatArray(a.rects.size * 8)
                    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
                    var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
                    for ((idx, nr) in a.rects.withIndex()) {
                        val c4 = fromNormRect(nr, box.lowerLeftX, box.lowerLeftY, box.upperRightX, box.upperRightY, rot)
                        val llx = c4[0]; val lly = c4[1]; val urx = c4[2]; val ury = c4[3]
                        minX = min(minX, llx); minY = min(minY, lly)
                        maxX = max(maxX, urx); maxY = max(maxY, ury)
                        val off = idx * 8
                        quads[off] = llx; quads[off + 1] = ury
                        quads[off + 2] = urx; quads[off + 3] = ury
                        quads[off + 4] = llx; quads[off + 5] = lly
                        quads[off + 6] = urx; quads[off + 7] = lly
                    }
                    val markup = PDAnnotationTextMarkup(subType).apply {
                        rectangle = PDRectangle(minX, minY, max(1f, maxX - minX), max(1f, maxY - minY))
                        quadPoints = quads
                        color = toPdColor(a.color)
                        if (subType == PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT) constantOpacity = 0.45f
                        contents = notePlain.ifBlank { a.text }
                        titlePopup = "Sahl PDF"
                    }
                    page.annotations.add(markup)
                }

                for (s in inks) {
                    if (s.page !in 0 until pageCount || s.points.size < 2) continue
                    val page = doc.getPage(s.page)
                    val box = page.cropBox ?: page.mediaBox ?: continue
                    val rot = page.rotation
                    val strokeArr = COSArray()
                    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
                    var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
                    for (k in 0 until s.points.size - 1 step 2) {
                        val (px, py) = fromNormPoint(s.points[k], s.points[k + 1], box.lowerLeftX, box.lowerLeftY, box.upperRightX, box.upperRightY, rot)
                        strokeArr.add(COSFloat(px))
                        strokeArr.add(COSFloat(py))
                        minX = min(minX, px); minY = min(minY, py)
                        maxX = max(maxX, px); maxY = max(maxY, py)
                    }
                    val inkList = COSArray().apply { add(strokeArr) }
                    val ink = PDAnnotationMarkup().apply {
                        cosObject.setName(COSName.SUBTYPE, PDAnnotationMarkup.SUB_TYPE_INK)
                        cosObject.setItem(COSName.INKLIST, inkList)
                        rectangle = PDRectangle(minX - 4f, minY - 4f, max(8f, maxX - minX + 8f), max(8f, maxY - minY + 8f))
                        color = toPdColor(s.color)
                        if (Color.alpha(s.color) < 220) constantOpacity = 0.4f
                        borderStyle = PDBorderStyleDictionary().apply { width = max(1.5f, s.width * box.width) }
                        titlePopup = "Sahl PDF"
                    }
                    page.annotations.add(ink)
                }

                for (sh in shapes) {
                    if (sh.page !in 0 until pageCount) continue
                    val page = doc.getPage(sh.page)
                    val box = page.cropBox ?: page.mediaBox ?: continue
                    val rot = page.rotation
                    val c4 = fromNormRect(
                        NormRect(min(sh.x1, sh.x2), min(sh.y1, sh.y2), max(sh.x1, sh.x2), max(sh.y1, sh.y2)),
                        box.lowerLeftX, box.lowerLeftY, box.upperRightX, box.upperRightY, rot,
                    )
                    val rect = PDRectangle(c4[0], c4[1], max(4f, c4[2] - c4[0]), max(4f, c4[3] - c4[1]))
                    val border = PDBorderStyleDictionary().apply { width = max(1.5f, sh.width * box.width) }
                    when (sh.kind) {
                        "rect", "circle" -> {
                            val sub = if (sh.kind == "circle") PDAnnotationSquareCircle.SUB_TYPE_CIRCLE else PDAnnotationSquareCircle.SUB_TYPE_SQUARE
                            val ann = PDAnnotationSquareCircle(sub).apply {
                                rectangle = rect
                                color = toPdColor(sh.color)
                                borderStyle = border
                                titlePopup = "Sahl PDF"
                            }
                            page.annotations.add(ann)
                        }
                        "arrow" -> {
                            val (px1, py1) = fromNormPoint(sh.x1, sh.y1, box.lowerLeftX, box.lowerLeftY, box.upperRightX, box.upperRightY, rot)
                            val (px2, py2) = fromNormPoint(sh.x2, sh.y2, box.lowerLeftX, box.lowerLeftY, box.upperRightX, box.upperRightY, rot)
                            val pad = max(12f, border.width * 4f)
                            val arrowRect = PDRectangle(
                                min(px1, px2) - pad,
                                min(py1, py2) - pad,
                                max(4f, kotlin.math.abs(px2 - px1)) + pad * 2f,
                                max(4f, kotlin.math.abs(py2 - py1)) + pad * 2f,
                            )
                            val line = PDAnnotationLine().apply {
                                rectangle = arrowRect
                                line = floatArrayOf(px1, py1, px2, py2)
                                endPointEndingStyle = PDAnnotationLine.LE_OPEN_ARROW
                                color = toPdColor(sh.color)
                                borderStyle = border
                                titlePopup = "Sahl PDF"
                            }
                            page.annotations.add(line)
                        }
                        "text" -> {
                            val ft = PDAnnotationMarkup().apply {
                                cosObject.setName(COSName.SUBTYPE, PDAnnotationMarkup.SUB_TYPE_FREETEXT)
                                cosObject.setString(COSName.DA, freeTextDaString(sh.color))
                                rectangle = rect
                                contents = sh.text
                                color = toPdColor(sh.color)
                                titlePopup = "Sahl PDF"
                            }
                            page.annotations.add(ft)
                        }
                    }
                }

                for (sig in signatures) {
                    if (sig.page !in 0 until pageCount) continue
                    val page = doc.getPage(sig.page)
                    val box = page.cropBox ?: page.mediaBox ?: continue
                    val rot = page.rotation
                    val c4 = fromNormRect(sig.rect, box.lowerLeftX, box.lowerLeftY, box.upperRightX, box.upperRightY, rot)
                    val rect = PDRectangle(c4[0], c4[1], max(12f, c4[2] - c4[0]), max(12f, c4[3] - c4[1]))
                    if (sig.stampText.isNotBlank()) {
                        val stamp = PDAnnotationMarkup().apply {
                            cosObject.setName(COSName.SUBTYPE, PDAnnotationMarkup.SUB_TYPE_FREETEXT)
                            cosObject.setString(COSName.DA, freeTextDaString(sig.color))
                            rectangle = rect
                            contents = sig.stampText
                            color = toPdColor(sig.color)
                            titlePopup = "Sahl PDF"
                        }
                        page.annotations.add(stamp)
                    } else if (sig.strokes.isNotEmpty()) {
                        val inkList = COSArray()
                        for (pts in sig.strokes) {
                            if (pts.size < 2) continue
                            val arr = COSArray()
                            for (k in 0 until pts.size - 1 step 2) {
                                val nx = sig.rect.left + pts[k] * sig.rect.width
                                val ny = sig.rect.top + pts[k + 1] * sig.rect.height
                                val (px, py) = fromNormPoint(nx, ny, box.lowerLeftX, box.lowerLeftY, box.upperRightX, box.upperRightY, rot)
                                arr.add(COSFloat(px))
                                arr.add(COSFloat(py))
                            }
                            inkList.add(arr)
                        }
                        val ink = PDAnnotationMarkup().apply {
                            cosObject.setName(COSName.SUBTYPE, PDAnnotationMarkup.SUB_TYPE_INK)
                            cosObject.setItem(COSName.INKLIST, inkList)
                            rectangle = rect
                            color = toPdColor(sig.color)
                            borderStyle = PDBorderStyleDictionary().apply { width = 2f }
                            titlePopup = "Sahl PDF"
                        }
                        page.annotations.add(ink)
                    }
                }

                doc.save(out)
                return true
            }
        }
    }

    /** Loads AcroForm text fields and checkboxes from [uri]. */
    fun loadFormFields(c: Context, uri: Uri, password: String? = null): List<FormField> {
        ensureInit(c)
        val ins = try { c.contentResolver.openInputStream(uri) } catch (_: Throwable) { null } ?: return emptyList()
        ins.use { stream ->
            val doc = try {
                if (password.isNullOrEmpty()) PDDocument.load(stream, MemoryUsageSetting.setupTempFileOnly())
                else PDDocument.load(stream, password, MemoryUsageSetting.setupTempFileOnly())
            } catch (_: Throwable) {
                return emptyList()
            }
            doc.use { pd ->
                return extractFormFields(pd)
            }
        }
    }

    private fun extractFormFields(pd: PDDocument): List<FormField> {
        val out = ArrayList<FormField>()
        val acroForm = pd.documentCatalog?.acroForm ?: return out
        val pageMap = HashMap<com.tom_roush.pdfbox.cos.COSDictionary, Int>()
        for (i in 0 until pd.numberOfPages) {
            pageMap[pd.getPage(i).cosObject] = i
        }
        for (field in acroForm.fieldTree) {
            val kind = when (field) {
                is PDTextField -> "text"
                is PDCheckBox -> "checkbox"
                else -> continue
            }
            val fullName = field.fullyQualifiedName ?: continue
            val value = (field as? PDTextField)?.value.orEmpty()
            val checked = (field as? PDCheckBox)?.isChecked ?: false
            for (w in field.widgets) {
                val wPage = w.page ?: continue
                val pageIdx = pageMap[wPage.cosObject] ?: continue
                val box = wPage.cropBox ?: wPage.mediaBox ?: continue
                val rect = w.rectangle ?: continue
                val norm = toNormRect(
                    rect.lowerLeftX, rect.lowerLeftY, rect.upperRightX, rect.upperRightY,
                    box.lowerLeftX, box.lowerLeftY, box.upperRightX, box.upperRightY,
                    wPage.rotation,
                )
                out += FormField(pageIdx, fullName, kind, value, checked, norm)
            }
        }
        return out
    }

    /** Applies a batch of AcroForm [edits] in a single PDFBox load/save pass and writes to [out]. */
    fun fillFormFields(
        c: Context,
        srcUri: Uri,
        password: String?,
        edits: Map<String, FormFieldEdit>,
        out: OutputStream,
    ): Boolean {
        if (edits.isEmpty()) return false
        ensureInit(c)
        val ins = c.contentResolver.openInputStream(srcUri) ?: return false
        ins.use { stream ->
            val pd = if (password.isNullOrEmpty()) PDDocument.load(stream, MemoryUsageSetting.setupTempFileOnly())
            else PDDocument.load(stream, password, MemoryUsageSetting.setupTempFileOnly())
            pd.use { doc ->
                val acroForm = doc.documentCatalog?.acroForm ?: return false
                var applied = 0
                for ((fieldName, edit) in edits) {
                    val field = acroForm.getField(fieldName) ?: continue
                    when (field) {
                        is PDTextField -> {
                            val v = edit.textValue ?: continue
                            acroForm.needAppearances = true
                            field.value = v
                            applied++
                        }
                        is PDCheckBox -> {
                            val c = edit.checked ?: continue
                            if (c) field.check() else field.unCheck()
                            applied++
                        }
                    }
                }
                if (applied == 0) return false
                doc.save(out)
                return true
            }
        }
    }

    /** Fills a [PDTextField] or [PDCheckBox] named [fieldName] and writes the updated PDF to [out]. */
    fun fillFormField(
        c: Context,
        srcUri: Uri,
        password: String?,
        fieldName: String,
        textValue: String?,
        checked: Boolean?,
        out: OutputStream,
    ): Boolean = fillFormFields(
        c,
        srcUri,
        password,
        mapOf(fieldName to FormFieldEdit(textValue = textValue, checked = checked)),
        out,
    )
}

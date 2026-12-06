package com.sahl.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * PDF tools powered by Apache PDFBox-Android (lossless vector organize/split/merge,
 * true JPEG compression, AES-256 encryption/decryption) and Android Bitmap/PdfDocument
 * for photo-to-PDF scanning and JPEG page export.
 */
object PdfTools {

    const val MAX_BITMAP_DIM_PX = 4096
    const val MAX_BITMAP_PIXELS = 12_000_000L

    private val inited = AtomicBoolean(false)

    private fun ensureInit(context: Context) {
        if (inited.compareAndSet(false, true)) {
            PDFBoxResourceLoader.init(context.applicationContext)
        }
    }

    data class PageSpec(val pageIndex: Int, val rotationDeg: Int = 0)

    enum class CompressPreset(val maxSidePx: Int, val jpegQuality: Int) {
        EMAIL(900, 48),
        BALANCED(1280, 68),
        HIGH_QUALITY(1650, 82),
    }

    enum class ScanFilter { ORIGINAL, ENHANCED, BW }

    data class ScanPage(
        val filePath: String,
        val rotationDeg: Int = 0,
        val filter: ScanFilter = ScanFilter.ENHANCED,
    )

    private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            bytesWritten += len
        }
    }

    private fun loadPd(context: Context, uri: Uri, password: String?): PDDocument {
        ensureInit(context)
        val ins = context.contentResolver.openInputStream(uri) ?: error("Cannot open stream")
        return ins.use { stream ->
            if (password.isNullOrEmpty()) PDDocument.load(stream, MemoryUsageSetting.setupTempFileOnly())
            else PDDocument.load(stream, password, MemoryUsageSetting.setupTempFileOnly())
        }
    }

    /**
     * Parses a 1-based page range string such as "1-3, 5, 8-10" into 0-based page indices.
     * Preserves order, deduplicates, and ignores out-of-range or malformed tokens.
     */
    fun parsePageRanges(spec: String, pageCount: Int): List<Int> {
        if (pageCount <= 0 || spec.isBlank()) return emptyList()
        val seen = HashSet<Int>()
        val out = ArrayList<Int>()
        for (rawToken in spec.split(',', ';', ' ')) {
            val token = rawToken.trim()
            if (token.isEmpty()) continue
            val dash = token.indexOf('-')
            if (dash < 0) {
                val p = token.toIntOrNull() ?: continue
                if (p in 1..pageCount && seen.add(p - 1)) out += p - 1
            } else {
                val a = token.substring(0, dash).trim().toIntOrNull() ?: continue
                val b = token.substring(dash + 1).trim().toIntOrNull() ?: continue
                if (a <= b) {
                    if (b < 1 || a > pageCount) continue
                    val start = maxOf(a, 1)
                    val end = minOf(b, pageCount)
                    for (cur in start..end) {
                        if (seen.add(cur - 1)) out += cur - 1
                    }
                } else {
                    if (a < 1 || b > pageCount) continue
                    val start = minOf(a, pageCount)
                    val end = maxOf(b, 1)
                    for (cur in start downTo end) {
                        if (seen.add(cur - 1)) out += cur - 1
                    }
                }
            }
        }
        return out
    }

    /**
     * Computes a safe bitmap size for a page of size [pageW] x [pageH] points, respecting
     * [targetMaxSide] and [minScale]..[maxScale] while capping dimensions to [maxDimPx]
     * and total pixel count to [maxPixels] so giant CAD/poster pages never trigger OOM.
     */
    fun fitBitmapSize(
        pageW: Float,
        pageH: Float,
        targetMaxSide: Float,
        minScale: Float,
        maxScale: Float,
        maxDimPx: Int = MAX_BITMAP_DIM_PX,
        maxPixels: Long = MAX_BITMAP_PIXELS,
    ): Pair<Int, Int> {
        val pw = max(1f, pageW)
        val ph = max(1f, pageH)
        val scale = (targetMaxSide / max(pw, ph)).coerceIn(minScale, maxScale)
        var bw = (pw * scale).toDouble()
        var bh = (ph * scale).toDouble()
        val maxSide = max(bw, bh)
        if (maxSide > maxDimPx) {
            val f = maxDimPx.toDouble() / maxSide
            bw *= f
            bh *= f
        }
        val pixels = bw * bh
        if (pixels > maxPixels) {
            val f = sqrt(maxPixels.toDouble() / pixels)
            bw *= f
            bh *= f
        }
        return max(1, bw.roundToInt()) to max(1, bh.roundToInt())
    }

    /**
     * Losslessly exports the selected [pages] (in order, with per-page rotation) from [srcUri] to [out]
     * using PDFBox page import so selectable text, vector paths, links, and outlines are preserved.
     */
    fun exportOrganized(
        context: Context,
        srcUri: Uri,
        password: String?,
        pages: List<PageSpec>,
        out: OutputStream,
    ) {
        loadPd(context, srcUri, password).use { srcDoc ->
            PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { dstDoc ->
                for (spec in pages) {
                    if (spec.pageIndex !in 0 until srcDoc.numberOfPages) continue
                    val imported = dstDoc.importPage(srcDoc.getPage(spec.pageIndex))
                    val rot = ((imported.rotation + spec.rotationDeg) % 360 + 360) % 360
                    imported.rotation = rot
                }
                dstDoc.save(out)
            }
        }
    }

    /**
     * Losslessly splits [srcUri] into multiple PDFs (one per chunk in [chunks]) in a single source pass.
     * Returns the number of chunks written.
     */
    fun exportOrganizedChunks(
        context: Context,
        srcUri: Uri,
        password: String?,
        chunks: List<List<PageSpec>>,
        openStream: (Int) -> OutputStream?,
    ): Int {
        var count = 0
        loadPd(context, srcUri, password).use { srcDoc ->
            for ((idx, chunk) in chunks.withIndex()) {
                val os = openStream(idx) ?: continue
                os.use { stream ->
                    PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { dstDoc ->
                        for (spec in chunk) {
                            if (spec.pageIndex !in 0 until srcDoc.numberOfPages) continue
                            val imported = dstDoc.importPage(srcDoc.getPage(spec.pageIndex))
                            val rot = ((imported.rotation + spec.rotationDeg) % 360 + 360) % 360
                            imported.rotation = rot
                        }
                        dstDoc.save(stream)
                    }
                }
                count++
            }
        }
        return count
    }

    /** Losslessly merges all pages of [uris] in order into a single PDF written to [out]. */
    fun merge(context: Context, uris: List<Uri>, out: OutputStream) {
        ensureInit(context)
        val tempFiles = ArrayList<File>(uris.size)
        try {
            val merger = PDFMergerUtility()
            for (u in uris) {
                val tmp = File.createTempFile("sahl_merge_", ".pdf", context.cacheDir)
                tempFiles += tmp
                val ins = context.contentResolver.openInputStream(u) ?: error("Cannot open $u")
                ins.use { src ->
                    tmp.outputStream().use { dst -> src.copyTo(dst) }
                }
                merger.addSource(tmp)
            }
            merger.destinationStream = out
            merger.mergeDocuments(MemoryUsageSetting.setupTempFileOnly())
        } finally {
            for (f in tempFiles) runCatching { f.delete() }
        }
    }

    /** Converts [pages] (scanned photos/images) into an A4-proportioned PDF written to [out]. */
    fun imagesToPdf(pages: List<ScanPage>, out: OutputStream) {
        val pdf = PdfDocument()
        try {
            for ((idx, sp) in pages.withIndex()) {
                val src = decodeSampledBitmap(sp.filePath, 2048) ?: continue
                val processed = try {
                    applyFilterAndRotate(src, sp.rotationDeg, sp.filter)
                } finally {
                    src.recycle()
                }
                try {
                    val landscape = processed.width > processed.height
                    val pw = if (landscape) 842 else 595
                    val ph = if (landscape) 595 else 842
                    val page = pdf.startPage(PdfDocument.PageInfo.Builder(pw, ph, idx + 1).create())
                    page.canvas.drawColor(Color.WHITE)
                    val scale = minOf(pw.toFloat() / processed.width, ph.toFloat() / processed.height)
                    val dw = processed.width * scale
                    val dh = processed.height * scale
                    val left = (pw - dw) / 2f
                    val top = (ph - dh) / 2f
                    page.canvas.drawBitmap(processed, null, RectF(left, top, left + dw, top + dh), Paint(Paint.FILTER_BITMAP_FLAG))
                    pdf.finishPage(page)
                } finally {
                    processed.recycle()
                }
            }
            pdf.writeTo(out)
        } finally {
            pdf.close()
        }
    }

    fun decodeSampledBitmap(path: String, maxDim: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        var sample = 1
        while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) sample *= 2
        val decOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeFile(path, decOpts) ?: return null
        val exifRot = try {
            when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (_: Exception) { 0 }
        if (exifRot == 0) return bmp
        return rotateBitmap(bmp, exifRot).also { bmp.recycle() }
    }

    fun applyFilterAndRotate(src: Bitmap, rotationDeg: Int, filter: ScanFilter): Bitmap {
        val rot = ((rotationDeg % 360) + 360) % 360
        val rotated = if (rot == 0) src else rotateBitmap(src, rot)
        if (filter == ScanFilter.ORIGINAL) {
            return if (rotated === src) src.copy(Bitmap.Config.ARGB_8888, false) else rotated
        }
        val out = Bitmap.createBitmap(rotated.width, rotated.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val cm = ColorMatrix()
        when (filter) {
            ScanFilter.ENHANCED -> {
                // Boost contrast and lift whites so paper looks bright & text is crisp
                val c = 1.38f
                val t = (-0.5f * c + 0.5f) * 255f + 16f
                cm.set(floatArrayOf(
                    c, 0f, 0f, 0f, t,
                    0f, c, 0f, 0f, t,
                    0f, 0f, c, 0f, t,
                    0f, 0f, 0f, 1f, 0f,
                ))
            }
            ScanFilter.BW -> {
                val gray = ColorMatrix().apply { setSaturation(0f) }
                val c = 1.85f
                val t = (-0.5f * c + 0.5f) * 255f + 22f
                val contrast = ColorMatrix(floatArrayOf(
                    c, 0f, 0f, 0f, t,
                    0f, c, 0f, 0f, t,
                    0f, 0f, c, 0f, t,
                    0f, 0f, 0f, 1f, 0f,
                ))
                cm.setConcat(contrast, gray)
            }
            ScanFilter.ORIGINAL -> Unit
        }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(cm) }
        canvas.drawBitmap(rotated, 0f, 0f, paint)
        if (rotated !== src) rotated.recycle()
        return out
    }

    /**
     * Compresses [doc] by downsampling and embedding JPEG bytes directly into a PDFBox [PDDocument]
     * via [JPEGFactory.createFromByteArray] (no raw bitmap re-decode). Returns total bytes written.
     */
    fun compressPdf(context: Context, doc: PdfDoc, preset: CompressPreset, out: OutputStream): Long {
        ensureInit(context)
        val counting = CountingOutputStream(out)
        val baos = ByteArrayOutputStream()
        PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { pdDoc ->
            for (i in 0 until doc.pageCount) {
                val sz = doc.sizes[i]
                val pw = max(1f, sz.width)
                val ph = max(1f, sz.height)
                val (bw, bh) = fitBitmapSize(
                    pageW = pw,
                    pageH = ph,
                    targetMaxSide = preset.maxSidePx.toFloat(),
                    minScale = 0.05f,
                    maxScale = 1.5f,
                )
                val raw = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                try {
                    doc.render(i, raw, 0, 0, bw, bh)
                    baos.reset()
                    raw.compress(Bitmap.CompressFormat.JPEG, preset.jpegQuality.coerceIn(25, 95), baos)
                } finally {
                    raw.recycle()
                }
                val pdImg = JPEGFactory.createFromByteArray(pdDoc, baos.toByteArray())
                val page = PDPage(PDRectangle(pw, ph))
                pdDoc.addPage(page)
                PDPageContentStream(pdDoc, page).use { cs ->
                    cs.drawImage(pdImg, 0f, 0f, pw, ph)
                }
            }
            pdDoc.save(counting)
        }
        return counting.bytesWritten
    }

    /** Protects [srcUri] with AES-256 encryption using [newPassword] and writes to [out]. */
    fun encryptPdf(
        context: Context,
        srcUri: Uri,
        currentPassword: String?,
        newPassword: String,
        out: OutputStream,
    ) {
        loadPd(context, srcUri, currentPassword).use { pd ->
            val policy = StandardProtectionPolicy(newPassword, newPassword, AccessPermission()).apply {
                encryptionKeyLength = 256
                isPreferAES = true
            }
            pd.protect(policy)
            pd.save(out)
        }
    }

    /** Removes password protection from [srcUri] (opened with [currentPassword]) and writes an unlocked copy to [out]. */
    fun decryptPdf(
        context: Context,
        srcUri: Uri,
        currentPassword: String?,
        out: OutputStream,
    ) {
        loadPd(context, srcUri, currentPassword).use { pd ->
            pd.isAllSecurityToBeRemoved = true
            pd.save(out)
        }
    }

    /** Exports a single [pageIndex] (with optional [rotationDeg]) as a high-res JPEG image. */
    fun exportPageAsJpeg(doc: PdfDoc, pageIndex: Int, rotationDeg: Int, out: OutputStream) {
        if (pageIndex !in 0 until doc.pageCount) return
        val sz = doc.sizes[pageIndex]
        val baseW = max(1, sz.width.roundToInt())
        val baseH = max(1, sz.height.roundToInt())
        val (bw, bh) = fitBitmapSize(
            pageW = baseW.toFloat(),
            pageH = baseH.toFloat(),
            targetMaxSide = 1800f,
            minScale = 1f,
            maxScale = 3f,
        )
        val raw = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val bmp = try {
            doc.render(pageIndex, raw, 0, 0, bw, bh)
            val rot = ((rotationDeg % 360) + 360) % 360
            if (rot == 0) raw else rotateBitmap(raw, rot).also { raw.recycle() }
        } catch (t: Throwable) {
            raw.recycle()
            throw t
        }
        try {
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
        } finally {
            bmp.recycle()
        }
    }

    private fun rotateBitmap(bmp: Bitmap, deg: Int): Bitmap {
        val m = Matrix().apply { postRotate(deg.toFloat()) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }
}

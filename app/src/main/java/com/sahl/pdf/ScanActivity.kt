package com.sahl.pdf

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Scan to PDF: uses Google ML Kit Document Scanner (auto-scan, edge detection, perspective deskew,
 * shadow removal) when available, with automatic fallback to built-in Camera2 and Gallery import.
 */
class ScanActivity : Activity() {

    private lateinit var pal: Palette
    private lateinit var grid: GridView
    private lateinit var emptyText: TextView
    private lateinit var progress: ProgressBar
    private val io = Executors.newFixedThreadPool(2)
    private val pages = ArrayList<PdfTools.ScanPage>()
    private val previews = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private var selected = 0
    private var pendingPhotoFile: File? = null
    private var pendingMlKitPdfUri: Uri? = null
    private var exported = false

    private fun dp(v: Number) = Ui.dp(this, v)

    private fun gridColumnsFor(cfg: Configuration = resources.configuration): Int = when {
        cfg.screenWidthDp >= 720 -> 4
        cfg.screenWidthDp >= 520 -> 3
        else -> 2
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        SahlCore.enableEdgeToEdge(this)
        pal = Palette(this)
        buildUi()
        val scansDir = File(cacheDir, "scans")
        io.execute {
            val cutoff = System.currentTimeMillis() - 24L * 3600_000L
            runCatching {
                scansDir.listFiles()?.forEach { f ->
                    if (f.isFile && f.name.endsWith(".jpg", ignoreCase = true) && f.lastModified() < cutoff) {
                        runCatching { f.delete() }
                    }
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::grid.isInitialized) {
            grid.numColumns = gridColumnsFor(newConfig)
        }
        SahlUi.reconfigureOpenDialogs()
    }

    override fun onDestroy() {
        super.onDestroy()
        previews.evictAll()
        if (exported && isFinishing) {
            val toDelete = pages.map { it.filePath }
            runCatching {
                io.execute {
                    for (path in toDelete) runCatching { File(path).delete() }
                }
            }
            io.shutdown()
        } else {
            io.shutdownNow()
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
        }
        SahlCore.applySafeInsets(root)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(12), dp(8))
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(pal.text)
            contentDescription = getString(R.string.app_name)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            Ui.focusable(this, 0, dp(22).toFloat(), pal.gold)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))

        header.addView(TextView(this).apply {
            text = getString(R.string.scan_to_pdf)
            textSize = 18f
            setTextColor(pal.text)
            SahlUi.applyFont(this, bold = true)
            setPadding(dp(4), 0, dp(8), 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))

        header.addView(pill(getString(R.string.save_pdf), pal.accent, pal.onAccent) { startSave() })
        root.addView(header)

        val addRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), 0, dp(12), dp(8))
        }
        addRow.addView(pill(getString(R.string.take_photo), pal.card, pal.text, pal.divider) { takePhoto() },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        addRow.addView(pill(getString(R.string.from_gallery), pal.card, pal.text, pal.divider) { pickImages() },
            LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(addRow)

        val body = FrameLayout(this)
        grid = GridView(this).apply {
            numColumns = gridColumnsFor()
            horizontalSpacing = dp(10)
            verticalSpacing = dp(10)
            setPadding(dp(12), dp(4), dp(12), dp(12))
            clipToPadding = false
            adapter = ScanAdapter()
            setOnItemClickListener { _, _, pos, _ ->
                selected = pos
                (adapter as BaseAdapter).notifyDataSetChanged()
            }
        }
        body.addView(grid, FrameLayout.LayoutParams(-1, -1))

        emptyText = TextView(this).apply {
            text = getString(R.string.scan_empty)
            textSize = 15f
            setTextColor(pal.sub)
            SahlUi.applyFont(this)
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
        }
        body.addView(emptyText, FrameLayout.LayoutParams(-1, -1))

        progress = ProgressBar(this).apply { visibility = View.GONE }
        body.addView(progress, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(pal.card)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        bar.addView(
            SahlUi.iconPillButton(
                this,
                R.drawable.ic_arrow_left,
                contentDesc = getString(R.string.move_left),
                bgColor = pal.surfaceAlt,
                fgColor = pal.text,
            ) { move(-1) },
            LinearLayout.LayoutParams(0, -2, 0.8f).apply { marginEnd = dp(4) },
        )
        bar.addView(
            SahlUi.iconPillButton(
                this,
                R.drawable.ic_arrow_right,
                contentDesc = getString(R.string.move_right),
                bgColor = pal.surfaceAlt,
                fgColor = pal.text,
            ) { move(1) },
            LinearLayout.LayoutParams(0, -2, 0.8f).apply { marginEnd = dp(4) },
        )
        bar.addView(
            SahlUi.iconPillButton(
                this,
                R.drawable.ic_rotate_cw,
                label = getString(R.string.rotate_90),
                contentDesc = getString(R.string.rotate_90),
                bgColor = pal.surfaceAlt,
                fgColor = pal.text,
            ) { rotate() },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) },
        )
        bar.addView(pill(getString(R.string.filter_btn), pal.surfaceAlt, pal.text) { cycleFilter() },
            LinearLayout.LayoutParams(0, -2, 1.1f).apply { marginEnd = dp(4) })
        bar.addView(pill(getString(R.string.delete), pal.danger, pal.onAccent) { delete() },
            LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)

        setContentView(root)
    }

    private fun pill(label: String, bg: Int, fg: Int, strokeColor: Int = 0, click: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(fg)
        textSize = 13f
        SahlUi.applyFont(this, bold = true)
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(9), dp(10), dp(9))
        Ui.focusable(this, bg, dp(14).toFloat(), pal.gold, if (strokeColor != 0) dp(1) else 0, strokeColor)
        setOnClickListener { click() }
    }

    private fun refresh() {
        emptyText.visibility = if (pages.isEmpty()) View.VISIBLE else View.GONE
        (grid.adapter as BaseAdapter).notifyDataSetChanged()
    }

    private fun move(delta: Int) {
        if (selected !in pages.indices) return
        val next = selected + delta
        if (next !in pages.indices) return
        val p = pages.removeAt(selected)
        pages.add(next, p)
        selected = next
        refresh()
    }

    private fun evictPreviewsFor(filePath: String) {
        val prefix = "$filePath:"
        for (k in previews.snapshot().keys) {
            if (k.startsWith(prefix)) previews.remove(k)
        }
    }

    private fun rotate() {
        if (selected !in pages.indices) return
        val cur = pages[selected]
        evictPreviewsFor(cur.filePath)
        pages[selected] = cur.copy(rotationDeg = (cur.rotationDeg + 90) % 360)
        refresh()
    }

    private fun cycleFilter() {
        if (selected !in pages.indices) return
        val cur = pages[selected]
        evictPreviewsFor(cur.filePath)
        val filters = PdfTools.ScanFilter.entries
        val next = filters[(cur.filter.ordinal + 1) % filters.size]
        pages[selected] = cur.copy(filter = next)
        refresh()
    }

    private fun delete() {
        if (selected !in pages.indices) return
        val removed = pages.removeAt(selected)
        evictPreviewsFor(removed.filePath)
        if (pages.none { it.filePath == removed.filePath }) {
            io.execute { runCatching { File(removed.filePath).delete() } }
        }
        if (selected >= pages.size) selected = pages.lastIndex
        refresh()
    }

    private fun scanDir(): File = File(cacheDir, "scans").apply { mkdirs() }

    private fun takePhoto() {
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(50)
            .setResultFormats(
                GmsDocumentScannerOptions.RESULT_FORMAT_PDF,
                GmsDocumentScannerOptions.RESULT_FORMAT_JPEG,
            )
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        try {
            GmsDocumentScanning.getClient(options)
                .getStartScanIntent(this)
                .addOnSuccessListener { intentSender ->
                    try {
                        startIntentSenderForResult(intentSender, REQ_MLKIT, null, 0, 0, 0)
                    } catch (_: Exception) {
                        launchBuiltinCamera()
                    }
                }
                .addOnFailureListener { launchBuiltinCamera() }
        } catch (_: Throwable) {
            launchBuiltinCamera()
        }
    }

    private fun launchBuiltinCamera() {
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.CAMERA), REQ_CAM_PERM)
            return
        }
        val file = File(scanDir(), "scan_${System.currentTimeMillis()}.jpg")
        pendingPhotoFile = file
        startActivityForResult(
            Intent(this, CameraScanActivity::class.java).putExtra(CameraScanActivity.EXTRA_OUTPUT_PATH, file.path),
            REQ_CAMERA,
        )
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAM_PERM && grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            launchBuiltinCamera()
        } else if (requestCode == REQ_CAM_PERM) {
            Toast.makeText(this, R.string.camera_permission_needed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun pickImages() {
        val i = Intent(Intent.ACTION_GET_CONTENT)
            .setType("image/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try { startActivityForResult(i, REQ_GALLERY) } catch (_: Exception) {
            Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startSave(mlKitUri: Uri? = null) {
        if (mlKitUri == null && pages.isEmpty()) {
            Toast.makeText(this, R.string.scan_empty, Toast.LENGTH_SHORT).show()
            return
        }
        pendingMlKitPdfUri = mlKitUri
        val stamp = SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date())
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_TITLE, "Scan-$stamp.pdf")
        try { startActivityForResult(i, REQ_SAVE) } catch (_: Exception) {
            Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQ_MLKIT -> {
                val res = GmsDocumentScanningResult.fromActivityResultIntent(data) ?: return
                val pdfUri = res.pdf?.uri
                if (pdfUri != null) {
                    startSave(pdfUri)
                    return
                }
                val mlPages = res.pages ?: return
                progress.visibility = View.VISIBLE
                io.execute {
                    val added = ArrayList<PdfTools.ScanPage>()
                    for (p in mlPages) {
                        val dst = File(scanDir(), "mlkit_${System.currentTimeMillis()}_${added.size}.jpg")
                        val copied = try {
                            contentResolver.openInputStream(p.imageUri)?.use { ins ->
                                FileOutputStream(dst).use { outs -> ins.copyTo(outs) }
                            }
                            dst.exists() && dst.length() > 0L
                        } catch (_: Throwable) { false }
                        if (copied) added += PdfTools.ScanPage(dst.path, 0, PdfTools.ScanFilter.ORIGINAL)
                    }
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        progress.visibility = View.GONE
                        pages += added
                        if (pages.isNotEmpty()) selected = pages.lastIndex
                        refresh()
                    }
                }
            }
            REQ_CAMERA -> {
                val f = pendingPhotoFile ?: return
                if (!f.exists() || f.length() == 0L) {
                    @Suppress("DEPRECATION")
                    val bmp = data?.extras?.get("data") as? Bitmap
                    if (bmp != null) {
                        try {
                            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                        } catch (_: Throwable) { }
                    }
                }
                if (f.exists() && f.length() > 0L) {
                    pages += PdfTools.ScanPage(f.path, 0, PdfTools.ScanFilter.ENHANCED)
                    selected = pages.lastIndex
                    refresh()
                }
            }
            REQ_GALLERY -> {
                if (data == null) return
                val uris = ArrayList<Uri>()
                data.clipData?.let { cd -> for (i in 0 until cd.itemCount) uris += cd.getItemAt(i).uri }
                if (uris.isEmpty()) data.data?.let { uris += it }
                if (uris.isEmpty()) return
                progress.visibility = View.VISIBLE
                io.execute {
                    val added = ArrayList<PdfTools.ScanPage>()
                    for (u in uris) {
                        val dst = File(scanDir(), "imp_${System.currentTimeMillis()}_${added.size}.jpg")
                        val copied = try {
                            contentResolver.openInputStream(u)?.use { ins ->
                                FileOutputStream(dst).use { outs -> ins.copyTo(outs) }
                            }
                            dst.exists() && dst.length() > 0L
                        } catch (_: Throwable) { false }
                        if (copied) added += PdfTools.ScanPage(dst.path, 0, PdfTools.ScanFilter.ENHANCED)
                    }
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        progress.visibility = View.GONE
                        pages += added
                        if (pages.isNotEmpty()) selected = pages.lastIndex
                        refresh()
                    }
                }
            }
            REQ_SAVE -> {
                val outUri = data?.data ?: return
                val grantFlags = data.flags
                val mlUri = pendingMlKitPdfUri
                pendingMlKitPdfUri = null
                val snapshot = pages.toList()
                progress.visibility = View.VISIBLE
                Toast.makeText(this, R.string.saving_pdf, Toast.LENGTH_SHORT).show()
                io.execute {
                    val ok = try {
                        if (mlUri != null) {
                            contentResolver.openInputStream(mlUri)?.use { ins ->
                                contentResolver.openOutputStream(outUri)?.use { os -> ins.copyTo(os) }
                            } ?: error("Cannot write")
                        } else {
                            contentResolver.openOutputStream(outUri)?.use { os ->
                                PdfTools.imagesToPdf(snapshot, os)
                            } ?: error("Cannot write")
                        }
                        true
                    } catch (_: Throwable) {
                        runCatching { DocumentsContract.deleteDocument(contentResolver, outUri) }
                        false
                    }
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        progress.visibility = View.GONE
                        if (ok) {
                            exported = true
                            Library.keepAccess(this, outUri, grantFlags or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                            SahlUi.sahlDialog(
                                activity = this,
                                message = getString(R.string.saved_pdf),
                                positiveText = getString(R.string.open),
                                onPositive = {
                                    startActivity(
                                        Intent(this, ReaderActivity::class.java)
                                            .setData(outUri)
                                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    )
                                    finish()
                                },
                                negativeText = getString(android.R.string.ok),
                            )
                        } else {
                            Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    private inner class ScanAdapter : BaseAdapter() {
        override fun getCount() = pages.size
        override fun getItem(position: Int) = pages[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val cell = (convertView as? LinearLayout) ?: LinearLayout(this@ScanActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(6), dp(6), dp(6), dp(6))
                addView(ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(Color.WHITE)
                }, LinearLayout.LayoutParams(-1, dp(180)))
                addView(TextView(context).apply {
                    textSize = 12f
                    SahlUi.applyFont(this)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(4), 0, 0)
                })
            }
            val sp = pages[position]
            val sel = position == selected
            cell.background = Ui.rounded(pal.card, dp(12).toFloat(), if (sel) dp(2) else dp(1), if (sel) pal.gold else pal.divider)
            val img = cell.getChildAt(0) as ImageView
            val lbl = cell.getChildAt(1) as TextView
            lbl.setTextColor(if (sel) pal.gold else pal.text)
            val filterLabel = when (sp.filter) {
                PdfTools.ScanFilter.ORIGINAL -> getString(R.string.filter_original)
                PdfTools.ScanFilter.ENHANCED -> getString(R.string.filter_enhanced)
                PdfTools.ScanFilter.BW -> getString(R.string.filter_bw)
            }
            lbl.text = "${position + 1} · $filterLabel" + if (sp.rotationDeg != 0) " · ${sp.rotationDeg}°" else ""

            val cacheKey = "${sp.filePath}:${sp.rotationDeg}:${sp.filter}"
            img.tag = cacheKey
            val cached = previews.get(cacheKey)
            if (cached != null) {
                img.setImageBitmap(cached)
            } else {
                img.setImageBitmap(null)
                io.execute {
                    val src = PdfTools.decodeSampledBitmap(sp.filePath, dp(360))
                    val bmp = src?.let { s ->
                        try { PdfTools.applyFilterAndRotate(s, sp.rotationDeg, sp.filter) } finally { s.recycle() }
                    }
                    if (bmp != null) {
                        runOnUiThread {
                            if (isFinishing) { bmp.recycle(); return@runOnUiThread }
                            previews.put(cacheKey, bmp)
                            if (img.tag == cacheKey) img.setImageBitmap(bmp)
                        }
                    }
                }
            }
            return cell
        }
    }

    companion object {
        private const val REQ_CAMERA = 71
        private const val REQ_GALLERY = 72
        private const val REQ_SAVE = 73
        private const val REQ_CAM_PERM = 74
        private const val REQ_MLKIT = 75
    }
}

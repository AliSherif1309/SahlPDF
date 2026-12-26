package com.sahl.pdf

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.InputType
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
import java.util.concurrent.Executors

/**
 * Visual page organizer & PDF tools:
 * - Multi-select & Select All
 * - Reorder, rotate 90°, delete, save a copy
 * - Extract selected/range OR Split whole PDF into a folder
 * - Export pages as JPEG images
 * - Compress PDF
 */
class OrganizePagesActivity : Activity() {

    private lateinit var pal: Palette
    private lateinit var grid: GridView
    private lateinit var progress: ProgressBar
    private lateinit var titleView: TextView
    private lateinit var selectAllBtn: TextView
    private val io = Executors.newSingleThreadExecutor()
    private val thumbs = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val pendingThumbFutures = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.Future<*>>()
    @Volatile private var destroyed = false

    @Volatile private var doc: PdfDoc? = null
    private lateinit var uri: Uri
    private var docName = "document"
    private var password: String? = null
    private val pages = ArrayList<PdfTools.PageSpec>()
    private val selected = LinkedHashSet<Int>()

    private var pendingExportPages: List<PdfTools.PageSpec>? = null
    private var pendingCompress: PdfTools.CompressPreset? = null
    private var pendingTreeMode: TreeMode = TreeMode.SPLIT_WHOLE
    private var pendingSplitChunk = 1

    private enum class TreeMode { SPLIT_WHOLE, EXPORT_IMAGES }

    private fun dp(v: Number) = Ui.dp(this, v)

    private fun gridColumnsFor(cfg: Configuration = resources.configuration): Int = when {
        cfg.screenWidthDp >= 720 -> 5
        cfg.screenWidthDp >= 520 -> 4
        else -> 3
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        SahlCore.enableEdgeToEdge(this)
        pal = Palette(this)
        uri = intent.data ?: run { finish(); return }
        docName = intent.getStringExtra(EXTRA_NAME) ?: "document"
        password = intent.getStringExtra(EXTRA_PASSWORD)
        buildUi()
        loadDoc()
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
        destroyed = true
        for (f in pendingThumbFutures.values) f.cancel(false)
        pendingThumbFutures.clear()
        runCatching {
            io.execute {
                val d = doc
                doc = null
                d?.close()
            }
        }
        io.shutdown()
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
            setPadding(dp(8), dp(10), dp(12), dp(6))
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(pal.text)
            contentDescription = getString(R.string.app_name)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            Ui.focusable(this, 0, dp(22).toFloat(), pal.gold)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))

        titleView = TextView(this).apply {
            text = getString(R.string.organize_pages)
            textSize = 18f
            setTextColor(pal.text)
            SahlUi.applyFont(this, bold = true)
            setPadding(dp(4), 0, dp(8), 0)
        }
        header.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))

        header.addView(actionPill(getString(R.string.save_copy), pal.accent, pal.onAccent) {
            startSave(pages.toList(), "${baseName()}-organized.pdf")
        })
        root.addView(header)

        val toolsStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), dp(8))
        }
        selectAllBtn = actionPill(getString(R.string.select_all), pal.card, pal.text, pal.divider) { toggleSelectAll() }
        toolsStrip.addView(selectAllBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        toolsStrip.addView(actionPill(getString(R.string.split_extract), pal.card, pal.text, pal.divider) { showSplitDialog() },
            LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        toolsStrip.addView(actionPill(getString(R.string.more_tools), pal.card, pal.text, pal.divider) { showMoreTools() })
        root.addView(toolsStrip)

        val body = FrameLayout(this)
        grid = GridView(this).apply {
            numColumns = gridColumnsFor()
            horizontalSpacing = dp(10)
            verticalSpacing = dp(10)
            setPadding(dp(12), dp(4), dp(12), dp(12))
            clipToPadding = false
            adapter = PageAdapter()
            setOnItemClickListener { _, _, pos, _ ->
                if (!selected.add(pos)) selected.remove(pos)
                updateHeader()
                (adapter as BaseAdapter).notifyDataSetChanged()
            }
        }
        body.addView(grid, FrameLayout.LayoutParams(-1, -1))
        progress = ProgressBar(this)
        body.addView(progress, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(pal.card)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        bar.addView(
            SahlUi.iconPillButton(
                this,
                R.drawable.ic_arrow_left,
                contentDesc = getString(R.string.move_left),
                bgColor = pal.surfaceAlt,
                fgColor = pal.text,
            ) { moveSelected(-1) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) },
        )
        bar.addView(
            SahlUi.iconPillButton(
                this,
                R.drawable.ic_arrow_right,
                contentDesc = getString(R.string.move_right),
                bgColor = pal.surfaceAlt,
                fgColor = pal.text,
            ) { moveSelected(1) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) },
        )
        bar.addView(
            SahlUi.iconPillButton(
                this,
                R.drawable.ic_rotate_cw,
                label = getString(R.string.rotate_90),
                contentDesc = getString(R.string.rotate_90),
                bgColor = pal.surfaceAlt,
                fgColor = pal.text,
            ) { rotateSelected() },
            LinearLayout.LayoutParams(0, -2, 1.2f).apply { marginEnd = dp(6) },
        )
        bar.addView(actionPill(getString(R.string.delete), pal.danger, pal.onAccent) { deleteSelected() },
            LinearLayout.LayoutParams(0, -2, 1.2f))
        root.addView(bar)

        setContentView(root)
    }

    private fun baseName() = docName.removeSuffix(".pdf").removeSuffix(".PDF")

    private fun actionPill(label: String, bg: Int, fg: Int, strokeColor: Int = 0, click: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(fg)
        textSize = 13f
        SahlUi.applyFont(this, bold = true)
        gravity = Gravity.CENTER
        setPadding(dp(11), dp(8), dp(11), dp(8))
        Ui.focusable(this, bg, dp(14).toFloat(), pal.gold, if (strokeColor != 0) dp(1) else 0, strokeColor)
        setOnClickListener { click() }
    }

    private fun loadDoc() {
        io.execute {
            if (destroyed) return@execute
            val opened = try { PdfDoc.open(this, uri, password) } catch (_: Throwable) { null }
            if (destroyed) {
                opened?.close()
                return@execute
            }
            doc = opened
            runOnUiThread {
                if (isFinishing || destroyed) return@runOnUiThread
                progress.visibility = View.GONE
                if (opened == null) {
                    Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
                    finish()
                    return@runOnUiThread
                }
                pages.clear()
                for (i in 0 until opened.pageCount) pages += PdfTools.PageSpec(i, 0)
                selected.clear()
                if (pages.isNotEmpty()) selected += 0
                updateHeader()
                (grid.adapter as BaseAdapter).notifyDataSetChanged()
            }
        }
    }

    private fun updateHeader() {
        titleView.text = if (selected.isEmpty()) "${getString(R.string.organize_pages)} (${pages.size})"
        else "${getString(R.string.organize_pages)} · ${selected.size}/${pages.size}"
        val allSelected = pages.isNotEmpty() && selected.size == pages.size
        selectAllBtn.text = getString(if (allSelected) R.string.deselect_all else R.string.select_all)
    }

    private fun toggleSelectAll() {
        if (pages.isEmpty()) return
        if (selected.size == pages.size) selected.clear()
        else {
            selected.clear()
            for (i in pages.indices) selected += i
        }
        updateHeader()
        (grid.adapter as BaseAdapter).notifyDataSetChanged()
    }

    private fun moveSelected(delta: Int) {
        if (selected.isEmpty()) return
        val sorted = if (delta < 0) selected.sorted() else selected.sortedDescending()
        val nextSel = LinkedHashSet<Int>()
        for (pos in sorted) {
            val target = pos + delta
            if (target !in pages.indices || (target in selected && target !in nextSel)) {
                nextSel += pos
                continue
            }
            val item = pages.removeAt(pos)
            pages.add(target, item)
            nextSel += target
        }
        selected.clear()
        selected += nextSel
        updateHeader()
        (grid.adapter as BaseAdapter).notifyDataSetChanged()
    }

    private fun rotateSelected() {
        if (selected.isEmpty()) return
        for (pos in selected) {
            if (pos in pages.indices) {
                val cur = pages[pos]
                pages[pos] = cur.copy(rotationDeg = (cur.rotationDeg + 90) % 360)
            }
        }
        (grid.adapter as BaseAdapter).notifyDataSetChanged()
    }

    private fun deleteSelected() {
        if (selected.isEmpty()) return
        if (pages.size - selected.size < 1) {
            Toast.makeText(this, R.string.keep_one_page, Toast.LENGTH_SHORT).show()
            return
        }
        for (pos in selected.sortedDescending()) {
            if (pos in pages.indices) pages.removeAt(pos)
        }
        selected.clear()
        if (pages.isNotEmpty()) selected += 0
        updateHeader()
        (grid.adapter as BaseAdapter).notifyDataSetChanged()
    }

    private fun showSplitDialog() {
        SahlUi.sahlChoiceSheet(
            activity = this,
            title = getString(R.string.split_extract),
            items = listOf(
                SahlUi.SheetItem(getString(R.string.split_whole_pdf)) {
                    pendingTreeMode = TreeMode.SPLIT_WHOLE
                    pendingSplitChunk = 1
                    pickOutputFolder()
                },
                SahlUi.SheetItem(getString(R.string.split_every_n)) { askSplitChunkSize() },
                SahlUi.SheetItem(getString(R.string.extract_range)) { askExtractRange() },
                SahlUi.SheetItem(getString(R.string.extract_selected)) {
                    val specs = selected.sorted().mapNotNull { pages.getOrNull(it) }
                    if (specs.isEmpty()) Toast.makeText(this, R.string.select_pages_first, Toast.LENGTH_SHORT).show()
                    else startSave(specs, "${baseName()}-extracted.pdf")
                },
            ),
        )
    }

    private fun askSplitChunkSize() {
        val input = SahlUi.styledInput(
            this,
            getString(R.string.split_every_n_hint),
            InputType.TYPE_CLASS_NUMBER,
            initialText = "2",
        )
        SahlUi.sahlDialog(
            activity = this,
            title = getString(R.string.split_every_n),
            content = input,
            positiveText = getString(android.R.string.ok),
            onPositive = {
                val n = (input.text.toString().toIntOrNull() ?: 1).coerceAtLeast(1)
                pendingTreeMode = TreeMode.SPLIT_WHOLE
                pendingSplitChunk = n
                pickOutputFolder()
            },
            negativeText = getString(android.R.string.cancel),
        )
    }

    private fun askExtractRange() {
        val d = doc ?: return
        val input = SahlUi.styledInput(
            this,
            getString(R.string.split_hint, d.pageCount),
            InputType.TYPE_CLASS_TEXT,
        )
        SahlUi.sahlDialog(
            activity = this,
            title = getString(R.string.extract_range),
            content = input,
            positiveText = getString(R.string.save_copy),
            onPositive = {
                val indices = PdfTools.parsePageRanges(input.text.toString(), d.pageCount)
                if (indices.isEmpty()) {
                    Toast.makeText(this, R.string.invalid_range, Toast.LENGTH_SHORT).show()
                    return@sahlDialog
                }
                startSave(indices.map { PdfTools.PageSpec(it, 0) }, "${baseName()}-split.pdf")
            },
            negativeText = getString(android.R.string.cancel),
        )
    }

    private fun showMoreTools() {
        SahlUi.sahlChoiceSheet(
            activity = this,
            title = getString(R.string.more_tools),
            items = listOf(
                SahlUi.SheetItem(getString(R.string.compress_pdf)) { askCompressLevel() },
                SahlUi.SheetItem(getString(R.string.export_images)) {
                    pendingTreeMode = TreeMode.EXPORT_IMAGES
                    pickOutputFolder()
                },
                SahlUi.SheetItem(getString(R.string.duplicate_pages)) { duplicateSelected() },
                SahlUi.SheetItem(getString(R.string.reverse_order)) {
                    pages.reverse()
                    selected.clear()
                    updateHeader()
                    (grid.adapter as BaseAdapter).notifyDataSetChanged()
                },
            ),
        )
    }

    private fun duplicateSelected() {
        if (selected.isEmpty()) {
            Toast.makeText(this, R.string.select_pages_first, Toast.LENGTH_SHORT).show()
            return
        }
        val toDup = selected.sorted()
        val nextSel = LinkedHashSet<Int>()
        var offset = 0
        for (pos in toDup) {
            val idx = pos + offset
            if (idx in pages.indices) {
                pages.add(idx + 1, pages[idx].copy())
                nextSel += idx + 1
                offset++
            }
        }
        selected.clear()
        selected += nextSel
        updateHeader()
        (grid.adapter as BaseAdapter).notifyDataSetChanged()
    }

    private fun askCompressLevel() {
        val levels = listOf(
            getString(R.string.compress_email) to PdfTools.CompressPreset.EMAIL,
            getString(R.string.compress_balanced) to PdfTools.CompressPreset.BALANCED,
            getString(R.string.compress_high_quality) to PdfTools.CompressPreset.HIGH_QUALITY,
        )
        SahlUi.sahlChoiceSheet(
            activity = this,
            title = getString(R.string.compress_pdf),
            items = levels.map { (label, preset) ->
                SahlUi.SheetItem(label) {
                    pendingCompress = preset
                    pendingExportPages = null
                    val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/pdf")
                        .putExtra(Intent.EXTRA_TITLE, "${baseName()}-compressed.pdf")
                    try { startActivityForResult(i, REQ_SAVE) } catch (_: Exception) {
                        Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }

    private fun pickOutputFolder() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        try { startActivityForResult(i, REQ_TREE) } catch (_: Exception) {
            Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startSave(specs: List<PdfTools.PageSpec>, suggestedName: String) {
        if (specs.isEmpty()) return
        pendingExportPages = specs
        pendingCompress = null
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_TITLE, suggestedName)
        try { startActivityForResult(i, REQ_SAVE) } catch (_: Exception) {
            Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        val d = doc ?: return

        if (requestCode == REQ_SAVE) {
            val outUri = data.data ?: return
            val grantFlags = data.flags
            val comp = pendingCompress
            val specs = pendingExportPages
            progress.visibility = View.VISIBLE
            Toast.makeText(this, R.string.saving_pdf, Toast.LENGTH_SHORT).show()
            io.execute {
                var beforeBytes = Library.describe(this, uri).second
                if (beforeBytes <= 0L) {
                    beforeBytes = try {
                        contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                    } catch (_: Throwable) { -1L }
                }
                var afterBytes = -1L
                val ok = try {
                    contentResolver.openOutputStream(outUri)?.use { os ->
                        if (comp != null) afterBytes = PdfTools.compressPdf(this, d, comp, os)
                        else if (specs != null) PdfTools.exportOrganized(this, uri, password, specs, os)
                    } ?: error("Cannot write")
                    true
                } catch (_: Throwable) {
                    runCatching { DocumentsContract.deleteDocument(contentResolver, outUri) }
                    false
                }
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    progress.visibility = View.GONE
                    if (ok) {
                        Library.keepAccess(this, outUri, grantFlags or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                        val msg = if (comp != null && beforeBytes > 0L && afterBytes > 0L) {
                            val beforeStr = android.text.format.Formatter.formatShortFileSize(this, beforeBytes)
                            val afterStr = android.text.format.Formatter.formatShortFileSize(this, afterBytes)
                            val pct = (((beforeBytes - afterBytes) * 100L) / beforeBytes).toInt()
                            val delta = if (pct >= 0) "-$pct%" else "+${-pct}%"
                            getString(R.string.compress_result, beforeStr, afterStr, delta)
                        } else {
                            getString(R.string.saved_pdf)
                        }
                        SahlUi.sahlDialog(
                            activity = this,
                            message = msg,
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
        } else if (requestCode == REQ_TREE) {
            val treeUri = data.data ?: return
            val docTreeUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri),
            )
            val snapshot = pages.toList()
            val selSnapshot = selected.sorted().mapNotNull { snapshot.getOrNull(it) }.ifEmpty { snapshot }
            val mode = pendingTreeMode
            val chunk = pendingSplitChunk.coerceAtLeast(1)
            progress.visibility = View.VISIBLE
            Toast.makeText(this, R.string.saving_pdf, Toast.LENGTH_SHORT).show()
            io.execute {
                var count = 0
                val ok = try {
                    if (mode == TreeMode.SPLIT_WHOLE) {
                        val chunks = snapshot.chunked(chunk)
                        count = PdfTools.exportOrganizedChunks(this, uri, password, chunks) { idx ->
                            val fileName = "${baseName()}_part_${idx + 1}.pdf"
                            val created = DocumentsContract.createDocument(contentResolver, docTreeUri, "application/pdf", fileName)
                                ?: return@exportOrganizedChunks null
                            contentResolver.openOutputStream(created)
                        }
                    } else {
                        for ((idx, spec) in selSnapshot.withIndex()) {
                            val fileName = "${baseName()}_page_${spec.pageIndex + 1}.jpg"
                            val created = DocumentsContract.createDocument(contentResolver, docTreeUri, "image/jpeg", fileName)
                                ?: continue
                            contentResolver.openOutputStream(created)?.use { os ->
                                PdfTools.exportPageAsJpeg(d, spec.pageIndex, spec.rotationDeg, os)
                            }
                            count = idx + 1
                        }
                    }
                    count > 0
                } catch (_: Throwable) { false }
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    progress.visibility = View.GONE
                    val msg = if (ok) getString(R.string.exported_count, count) else getString(R.string.cannot_open)
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private inner class PageAdapter : BaseAdapter() {
        override fun getCount() = pages.size
        override fun getItem(position: Int) = pages[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val cell = (convertView as? LinearLayout) ?: LinearLayout(this@OrganizePagesActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(6), dp(6), dp(6), dp(6))
                val thumbWrap = FrameLayout(context)
                thumbWrap.addView(ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(Color.WHITE)
                }, FrameLayout.LayoutParams(-1, -1))
                thumbWrap.addView(SahlUi.checkBadge(context, true).apply {
                    visibility = View.GONE
                }, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(4)
                    marginEnd = dp(4)
                })
                addView(thumbWrap, LinearLayout.LayoutParams(-1, dp(126)))
                addView(TextView(context).apply {
                    textSize = 12f
                    SahlUi.applyFont(this)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(4), 0, 0)
                })
            }
            val spec = pages[position]
            val isSel = selected.contains(position)
            cell.background = Ui.rounded(pal.card, dp(12).toFloat(), if (isSel) dp(2) else dp(1), if (isSel) pal.gold else pal.divider)
            val thumbWrap = cell.getChildAt(0) as FrameLayout
            val img = thumbWrap.getChildAt(0) as ImageView
            val badge = thumbWrap.getChildAt(1) as FrameLayout
            val lbl = cell.getChildAt(1) as TextView
            badge.visibility = if (isSel) View.VISIBLE else View.GONE
            lbl.setTextColor(if (isSel) pal.gold else pal.text)
            lbl.text = if (spec.rotationDeg == 0) "${spec.pageIndex + 1}" else "${spec.pageIndex + 1} · ${spec.rotationDeg}°"

            val cacheKey = "${spec.pageIndex}:${spec.rotationDeg}"
            img.tag = cacheKey
            val cached = thumbs.get(cacheKey)
            if (cached != null) {
                img.setImageBitmap(cached)
            } else {
                img.setImageBitmap(null)
                val d = doc
                if (d != null && !destroyed && !pendingThumbFutures.containsKey(cacheKey)) {
                    val widthPx = dp(180)
                    val fut = runCatching {
                        io.submit {
                            try {
                                if (destroyed) return@submit
                                val raw = try { d.renderThumb(spec.pageIndex, widthPx) } catch (_: Throwable) { null } ?: return@submit
                                val bmp = if (spec.rotationDeg == 0) {
                                    raw
                                } else {
                                    try {
                                        val m = Matrix().apply { postRotate(spec.rotationDeg.toFloat()) }
                                        Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also { raw.recycle() }
                                    } catch (_: Throwable) {
                                        raw.recycle()
                                        null
                                    }
                                } ?: return@submit
                                if (destroyed) {
                                    bmp.recycle()
                                    return@submit
                                }
                                thumbs.put(cacheKey, bmp)
                                runOnUiThread {
                                    if (!isFinishing && !destroyed) {
                                        if (img.tag == cacheKey) img.setImageBitmap(bmp)
                                        else notifyDataSetChanged()
                                    }
                                }
                            } finally {
                                pendingThumbFutures.remove(cacheKey)
                            }
                        }
                    }.getOrNull()
                    if (fut != null) pendingThumbFutures[cacheKey] = fut
                }
            }
            return cell
        }
    }

    companion object {
        const val EXTRA_NAME = "name"
        const val EXTRA_PASSWORD = "password"
        private const val REQ_SAVE = 51
        private const val REQ_TREE = 52
    }
}

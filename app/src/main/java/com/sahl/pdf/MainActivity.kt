package com.sahl.pdf

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class MainActivity : Activity() {

    /** One row in either list. */
    private data class Row(
        val uri: Uri,
        val name: String,
        var sub: String,
        val key: String?,
        val book: Book?,
        val size: Long = 0L,
        val dateMs: Long = 0L,
        val pinned: Boolean = false,
        val progress: Float = 0f,
    )

    private lateinit var pal: Palette
    private lateinit var list: ListView
    private lateinit var empty: LinearLayout
    private lateinit var emptyText: TextView
    private lateinit var accessButton: TextView
    private lateinit var tabRecent: TextView
    private lateinit var tabDevice: TextView
    private lateinit var sortBtn: TextView
    private lateinit var continueCard: LinearLayout
    private lateinit var continueThumb: ImageView
    private lateinit var continueTitle: TextView
    private lateinit var continueSub: TextView
    private lateinit var continueBarFill: View
    private var continueBook: Book? = null
    private lateinit var updateChip: TextView
    private lateinit var searchBox: android.widget.EditText
    private lateinit var bulkBar: LinearLayout
    private lateinit var bulkCount: TextView
    private lateinit var bulkMergeBtn: TextView
    private lateinit var bulkShareBtn: TextView
    private lateinit var bulkRemoveBtn: TextView
    private lateinit var bulkSelectAllBtn: TextView
    private var deviceTab = false
    private var sortOrder = Library.SortOrder.RECENT
    private var allRows: List<Row> = emptyList()
    private var rows: List<Row> = emptyList()
    private var filterQuery = ""
    private var multiSelect = false
    private val selectedUris = LinkedHashSet<String>()
    private var cachedDeviceRows: List<Row>? = null
    private val io = Executors.newFixedThreadPool(2)
    private val thumbs = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private var release: Updater.Release? = null

    private fun dp(v: Number) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        SahlCore.enableEdgeToEdge(this)
        pal = Palette(this)
        deviceTab = savedInstanceState?.getBoolean("device") ?: false
        buildUi()
        val appCtx = applicationContext
        io.execute {
            PdfDoc.cleanOrphanedTempFiles(appCtx)
            val scansDir = java.io.File(appCtx.cacheDir, "scans")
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
        SahlUi.reconfigureOpenDialogs()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean("device", deviceTab)
    }

    override fun onResume() {
        super.onResume()
        refresh()
        if (Updater.dueForCheck(this)) Thread {
            val r = Updater.fetchNewer(this)
            runOnUiThread { if (r != null && !isFinishing) { release = r; updateChip.visibility = View.VISIBLE } }
        }.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    // ---- UI ----------------------------------------------------------------------------

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
        }
        SahlCore.applySafeInsets(root, includeIme = true)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(16), dp(8), dp(8))
        }
        header.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 26f
            setTextColor(pal.text)
            SahlUi.applyFont(this, bold = true)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        updateChip = SahlUi.statusPill(this, getString(R.string.update_chip), pal.gold, Color.parseColor("#111C18")).apply {
            Ui.focusable(this, pal.gold, dp(16).toFloat(), pal.text)
            visibility = View.GONE
            setOnClickListener { release?.let { showUpdate(it) } }
        }
        header.addView(updateChip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(4) })
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_sahl_settings)
            setColorFilter(pal.text)
            contentDescription = getString(R.string.settings_title)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            Ui.focusable(this, 0, dp(24).toFloat(), pal.gold)
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(header)

        val open = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(14), dp(16), dp(14))
            Ui.focusable(this, pal.accent, dp(18).toFloat(), pal.gold)
            setOnClickListener { pickFile() }
        }
        open.addView(ImageView(this).apply { setImageResource(R.drawable.ic_open); setColorFilter(pal.onAccent) },
            LinearLayout.LayoutParams(dp(22), dp(22)))
        open.addView(TextView(this).apply {
            text = getString(R.string.open_pdf)
            setTextColor(pal.onAccent)
            textSize = 16f
            SahlUi.applyFont(this, bold = true)
            setPadding(dp(10), 0, dp(10), 0)
        })
        root.addView(open, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(8), dp(16), dp(8)) })

        val toolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), 0, dp(16), dp(12))
        }
        fun toolCard(labelRes: Int, click: () -> Unit) = TextView(this).apply {
            text = getString(labelRes)
            setTextColor(pal.text)
            textSize = 14f
            SahlUi.applyFont(this, bold = true)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(11), dp(12), dp(11))
            Ui.focusable(this, pal.card, dp(16).toFloat(), pal.gold, dp(1), pal.divider)
            setOnClickListener { click() }
        }
        if (!Ui.isTv(this)) {
            toolsRow.addView(toolCard(R.string.scan_to_pdf) { startActivity(Intent(this, ScanActivity::class.java)) },
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        }
        toolsRow.addView(toolCard(R.string.merge_pdfs) { startActivity(Intent(this, MergeActivity::class.java)) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        toolsRow.addView(toolCard(R.string.wifi_transfer) { showWifiTransfer() },
            LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(toolsRow)

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), dp(8))
        }
        tabRecent = tab(R.string.tab_recent) { selectTab(false) }
        tabDevice = tab(R.string.tab_device) { selectTab(true) }
        tabs.addView(tabRecent)
        tabs.addView(tabDevice, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        tabs.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
        sortBtn = tab(R.string.sort_by) { showSortSheet() }.apply {
            Ui.focusable(this, pal.card, dp(18).toFloat(), pal.gold, dp(1), pal.divider)
            setTextColor(pal.text)
        }
        tabs.addView(sortBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        val selectBtn = tab(R.string.select_mode) { toggleMultiSelect(!multiSelect) }.apply {
            Ui.focusable(this, pal.card, dp(18).toFloat(), pal.gold, dp(1), pal.divider)
            setTextColor(pal.text)
        }
        tabs.addView(selectBtn)
        root.addView(tabs)

        // Continue Reading Hero Card
        continueCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            Ui.focusable(this, pal.card, dp(18).toFloat(), pal.gold, dp(1), pal.accent)
            visibility = View.GONE
            setOnClickListener {
                continueBook?.let { b -> openUri(Uri.parse(b.uri), b) }
            }
        }
        continueThumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = Ui.rounded(pal.surfaceAlt, dp(8).toFloat(), dp(1), pal.divider)
            clipToOutline = true
        }
        continueCard.addView(continueThumb, LinearLayout.LayoutParams(dp(44), dp(58)))
        val continueMeta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(10), 0)
        }
        continueMeta.addView(TextView(this).apply {
            text = getString(R.string.continue_reading)
            textSize = 11.5f
            setTextColor(pal.accent)
            SahlUi.applyFont(this, bold = true)
        })
        continueTitle = TextView(this).apply {
            textSize = 15f
            setTextColor(pal.text)
            SahlUi.applyFont(this, bold = true)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        continueMeta.addView(continueTitle)
        continueSub = TextView(this).apply {
            textSize = 12f
            setTextColor(pal.sub)
            SahlUi.applyFont(this)
            maxLines = 1
        }
        continueMeta.addView(continueSub)
        val continueTrack = FrameLayout(this).apply {
            background = Ui.rounded(pal.surfaceAlt, dp(3).toFloat())
        }
        continueBarFill = View(this).apply {
            background = Ui.rounded(pal.accent, dp(3).toFloat())
        }
        continueTrack.addView(continueBarFill, FrameLayout.LayoutParams(0, -1))
        continueMeta.addView(continueTrack, LinearLayout.LayoutParams(-1, dp(5)).apply { topMargin = dp(5) })
        continueCard.addView(continueMeta, LinearLayout.LayoutParams(0, -2, 1f))
        continueCard.addView(SahlUi.statusPill(this, getString(R.string.resume), pal.accentSoft, pal.accent))
        root.addView(continueCard, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), 0, dp(16), dp(8)) })

        val searchWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.rounded(pal.card, dp(16).toFloat(), dp(1), pal.divider)
            setPadding(dp(14), dp(4), dp(6), dp(4))
        }
        searchBox = android.widget.EditText(this).apply {
            hint = getString(R.string.search_files_hint)
            setTextColor(pal.text)
            setHintTextColor(pal.sub)
            textSize = 14.5f
            SahlUi.applyFont(this)
            isSingleLine = true
            background = null
            setPadding(0, dp(6), dp(6), dp(6))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    filterQuery = s?.toString()?.trim() ?: ""
                    applyFilter()
                }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        searchWrap.addView(searchBox, LinearLayout.LayoutParams(0, -2, 1f))
        searchWrap.addView(SahlUi.iconButton(
            this,
            R.drawable.ic_close,
            getString(R.string.clear_search),
            pal.sub,
            Color.TRANSPARENT,
            sizeDp = 36,
            iconPaddingDp = 8,
        ) { searchBox.setText("") })
        root.addView(searchWrap, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), 0, dp(16), dp(8)) })

        val body = FrameLayout(this)
        list = ListView(this).apply {
            divider = null
            selector = Ui.rounded(0, dp(16).toFloat(), dp(2), pal.gold)
            setPadding(dp(8), 0, dp(8), dp(16))
            clipToPadding = false
            adapter = RowAdapter()
            setOnItemClickListener { _, _, pos, _ ->
                val r = rows[pos]
                if (multiSelect) toggleRowSelection(r) else openRow(r)
            }
            setOnItemLongClickListener { _, _, pos, _ ->
                val r = rows[pos]
                if (!multiSelect) toggleMultiSelect(true)
                toggleRowSelection(r)
                true
            }
        }
        body.addView(list, FrameLayout.LayoutParams(-1, -1))

        empty = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
        }
        empty.addView(ImageView(this).apply { setImageResource(R.drawable.ic_sahl_pdf); alpha = 0.7f },
            LinearLayout.LayoutParams(dp(56), dp(56)))
        emptyText = TextView(this).apply {
            setTextColor(pal.sub)
            textSize = 15f
            SahlUi.applyFont(this)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        }
        empty.addView(emptyText)
        accessButton = TextView(this).apply {
            text = getString(R.string.allow_access)
            setTextColor(pal.onAccent)
            textSize = 15f
            SahlUi.applyFont(this, bold = true)
            setPadding(dp(20), dp(10), dp(20), dp(10))
            Ui.focusable(this, pal.accent, dp(18).toFloat(), pal.gold)
            setOnClickListener { requestAccess() }
        }
        empty.addView(accessButton)
        body.addView(empty, FrameLayout.LayoutParams(-1, -1))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        bulkBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.card)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            visibility = View.GONE
        }
        fun bulkBtn(labelRes: Int, bg: Int, fg: Int, click: () -> Unit) = TextView(this).apply {
            text = getString(labelRes)
            setTextColor(fg)
            textSize = 13.5f
            SahlUi.applyFont(this, bold = true)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            Ui.focusable(this, bg, dp(14).toFloat(), pal.gold)
            setOnClickListener { click() }
        }
        val bulkTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        bulkCount = TextView(this).apply {
            setTextColor(pal.text)
            textSize = 14.5f
            SahlUi.applyFont(this, bold = true)
            maxLines = 1
        }
        bulkSelectAllBtn = bulkBtn(R.string.select_all, pal.surfaceAlt, pal.text) { toggleSelectAllRows() }
        bulkTop.addView(bulkCount, LinearLayout.LayoutParams(0, -2, 1f))
        bulkTop.addView(bulkSelectAllBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        bulkTop.addView(bulkBtn(R.string.done, pal.surfaceAlt, pal.sub) { toggleMultiSelect(false) })
        bulkBar.addView(bulkTop)

        val bulkActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bulkMergeBtn = bulkBtn(R.string.merge_short, pal.accent, pal.onAccent) { mergeSelected() }
        bulkShareBtn = bulkBtn(R.string.share, pal.surfaceAlt, pal.text) { shareSelected() }
        bulkRemoveBtn = bulkBtn(R.string.remove_recent, pal.danger, pal.onAccent) { removeSelected() }
        bulkActions.addView(bulkMergeBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        bulkActions.addView(bulkShareBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        bulkActions.addView(bulkRemoveBtn, LinearLayout.LayoutParams(0, -2, 1.3f))
        bulkBar.addView(bulkActions)
        root.addView(bulkBar)

        setContentView(root)
        styleTabs()
    }

    private fun tab(label: Int, click: () -> Unit) = TextView(this).apply {
        text = getString(label)
        textSize = 14f
        SahlUi.applyFont(this)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setOnClickListener { click() }
    }

    private fun styleTabs() {
        for ((t, on) in listOf(tabRecent to !deviceTab, tabDevice to deviceTab)) {
            Ui.focusable(
                t,
                if (on) pal.accent else pal.card,
                dp(18).toFloat(),
                pal.gold,
                if (on) 0 else dp(1),
                pal.divider,
            )
            t.setTextColor(if (on) pal.onAccent else pal.text)
            SahlUi.applyFont(t, bold = on)
        }
    }

    private fun selectTab(device: Boolean) {
        if (device == deviceTab) return
        deviceTab = device
        styleTabs()
        refresh()
    }

    // ---- data --------------------------------------------------------------------------

    private fun refresh() {
        val pinned = Library.pinnedKeys(this)
        if (!deviceTab) {
            val books = Library.all(this)
            val latest = books.firstOrNull()
            updateContinueCard(latest)
            allRows = books.map { b ->
                val parts = ArrayList<String>()
                val frac = if (b.pages > 0) ((b.page + 1).toFloat() / b.pages.toFloat()).coerceIn(0f, 1f) else 0f
                if (b.pages > 0) {
                    val pct = (frac * 100f).toInt().coerceIn(0, 100)
                    parts += "${getString(R.string.page_of, b.page + 1, b.pages)} ($pct%)"
                }
                if (b.size > 0L) parts += Formatter.formatShortFileSize(this, b.size)
                parts += DateUtils.getRelativeTimeSpanString(b.opened, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
                Row(
                    uri = Uri.parse(b.uri),
                    name = b.name,
                    sub = parts.joinToString(" · "),
                    key = b.key,
                    book = b,
                    size = b.size,
                    dateMs = b.opened,
                    pinned = b.key in pinned,
                    progress = frac,
                )
            }
            applyFilter()
            if (cachedDeviceRows == null && hasAccess()) {
                io.execute {
                    val found = queryDevicePdfs()
                    runOnUiThread { if (!isFinishing) cachedDeviceRows = found }
                }
            }
            return
        }
        updateContinueCard(null)
        if (!hasAccess()) {
            allRows = emptyList()
            rows = emptyList()
            show(R.string.device_access_body, needAccess = true)
            return
        }
        cachedDeviceRows?.let { cached ->
            allRows = cached.map { it.copy(pinned = it.key != null && it.key in pinned) }
            applyFilter()
        }
        io.execute {
            val found = queryDevicePdfs()
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                cachedDeviceRows = found
                if (!deviceTab) return@runOnUiThread
                val curPinned = Library.pinnedKeys(this)
                allRows = found.map { it.copy(pinned = it.key != null && it.key in curPinned) }
                applyFilter()
            }
        }
    }

    private fun updateContinueCard(book: Book?) {
        continueBook = book
        val showHero = book != null && !deviceTab && filterQuery.isEmpty() && !multiSelect
        continueCard.visibility = if (showHero) View.VISIBLE else View.GONE
        if (!showHero || book == null) return
        continueTitle.text = book.name.removeSuffix(".pdf").removeSuffix(".PDF")
        val frac = if (book.pages > 0) ((book.page + 1).toFloat() / book.pages.toFloat()).coerceIn(0f, 1f) else 0f
        val pct = (frac * 100f).toInt().coerceIn(0, 100)
        continueSub.text = if (book.pages > 0) "${getString(R.string.page_of, book.page + 1, book.pages)} · $pct%"
        else DateUtils.getRelativeTimeSpanString(book.opened, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
        bindThumb(continueThumb, book.key)
        continueCard.post {
            val parentW = (continueBarFill.parent as? View)?.width ?: 0
            if (parentW > 0) {
                val lp = continueBarFill.layoutParams
                lp.width = (parentW * frac).toInt().coerceAtLeast(if (frac > 0f) dp(6) else 0)
                continueBarFill.layoutParams = lp
            }
        }
    }

    private fun showSortSheet() {
        val orders = listOf(
            Library.SortOrder.RECENT to R.string.sort_recent,
            Library.SortOrder.NAME_ASC to R.string.sort_name,
            Library.SortOrder.SIZE_DESC to R.string.sort_size,
            Library.SortOrder.PROGRESS_DESC to R.string.sort_progress,
        )
        val cur = orders.indexOfFirst { it.first == sortOrder }.coerceAtLeast(0)
        SahlUi.sahlChoiceSheet(
            activity = this,
            title = getString(R.string.sort_by),
            selectedIndex = cur,
            items = orders.map { (ord, res) ->
                SahlUi.SheetItem(getString(res)) {
                    sortOrder = ord
                    applyFilter()
                }
            },
        )
    }

    private fun showRowMenu(r: Row) {
        val items = ArrayList<SahlUi.SheetItem>()
        val docKey = r.key
        if (docKey != null) {
            val isPinned = Library.isPinned(this, docKey)
            items += SahlUi.SheetItem(getString(if (isPinned) R.string.unpin_document else R.string.pin_document)) {
                Library.togglePin(this, docKey)
                refresh()
            }
        }
        items += SahlUi.SheetItem(getString(R.string.organize_pages)) {
            start(
                Intent(this, OrganizePagesActivity::class.java)
                    .setData(r.uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(OrganizePagesActivity.EXTRA_NAME, r.name),
            )
        }
        if (r.uri.scheme == "content") {
            items += SahlUi.SheetItem(getString(R.string.share)) {
                start(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND)
                            .setType("application/pdf")
                            .putExtra(Intent.EXTRA_STREAM, r.uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                        getString(R.string.share),
                    ),
                )
            }
        }
        if (r.book != null) {
            items += SahlUi.SheetItem(getString(R.string.remove_recent)) {
                Library.remove(this, r.book.key)
                refresh()
            }
        }
        SahlUi.sahlChoiceSheet(
            activity = this,
            title = r.name.removeSuffix(".pdf").removeSuffix(".PDF"),
            items = items,
        )
    }

    private fun applyFilter() {
        val normQ = ArabicSearch.normalize(filterQuery)
        val filtered = if (normQ.isEmpty()) allRows
        else allRows.filter { ArabicSearch.normalize(it.name).contains(normQ) }
        rows = Library.sortItems(
            items = filtered,
            order = sortOrder,
            isPinned = { it.pinned },
            nameOf = { it.name },
            sizeOf = { it.size },
            dateOf = { it.dateMs },
            progressOf = { it.progress },
        )
        updateContinueCard(continueBook)
        val emptyRes = if (filterQuery.isNotEmpty()) R.string.search_files_empty
        else if (deviceTab) R.string.empty_device else R.string.empty_recent
        show(emptyRes, needAccess = deviceTab && !hasAccess())
    }

    private fun toggleMultiSelect(on: Boolean) {
        multiSelect = on
        if (!on) selectedUris.clear()
        updateContinueCard(continueBook)
        updateBulkBar()
        (list.adapter as BaseAdapter).notifyDataSetChanged()
    }

    private fun toggleRowSelection(r: Row) {
        val k = r.uri.toString()
        if (!selectedUris.add(k)) selectedUris.remove(k)
        if (selectedUris.isEmpty()) multiSelect = false
        updateBulkBar()
        (list.adapter as BaseAdapter).notifyDataSetChanged()
    }

    private fun selectedRows(): List<Row> {
        val byUri = allRows.associateBy { it.uri.toString() }
        return selectedUris.mapNotNull { byUri[it] }
    }

    private fun toggleSelectAllRows() {
        val allVisibleSelected = rows.isNotEmpty() && rows.all { selectedUris.contains(it.uri.toString()) }
        if (allVisibleSelected) {
            for (r in rows) selectedUris.remove(r.uri.toString())
        } else {
            for (r in rows) selectedUris.add(r.uri.toString())
        }
        updateBulkBar()
        (list.adapter as BaseAdapter).notifyDataSetChanged()
    }

    private fun updateBulkBar() {
        bulkBar.visibility = if (multiSelect) View.VISIBLE else View.GONE
        if (!multiSelect) return
        val sel = selectedRows()
        bulkCount.text = getString(R.string.selected_count, sel.size)
        val allSel = rows.isNotEmpty() && rows.all { selectedUris.contains(it.uri.toString()) }
        bulkSelectAllBtn.text = getString(if (allSel) R.string.deselect_all else R.string.select_all)
        bulkMergeBtn.visibility = if (sel.size >= 2) View.VISIBLE else View.GONE
        bulkShareBtn.visibility = if (sel.any { it.uri.scheme == "content" }) View.VISIBLE else View.GONE
        bulkRemoveBtn.visibility = if (!deviceTab && sel.any { it.book != null }) View.VISIBLE else View.GONE
    }

    private fun mergeSelected() {
        val uris = ArrayList<Uri>(selectedRows().map { it.uri })
        if (uris.size < 2) return
        toggleMultiSelect(false)
        startActivity(Intent(this, MergeActivity::class.java).putParcelableArrayListExtra(MergeActivity.EXTRA_URIS, uris))
    }

    private fun shareSelected() {
        val uris = ArrayList<Uri>(selectedRows().map { it.uri }.filter { it.scheme == "content" })
        if (uris.isEmpty()) return
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).setType("application/pdf").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        start(Intent.createChooser(intent, getString(R.string.share)))
    }

    private fun removeSelected() {
        for (r in selectedRows()) {
            r.book?.let { Library.remove(this, it.key) }
        }
        toggleMultiSelect(false)
        refresh()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (multiSelect) { toggleMultiSelect(false); return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun show(emptyMsg: Int, needAccess: Boolean) {
        (list.adapter as BaseAdapter).notifyDataSetChanged()
        val isEmpty = rows.isEmpty()
        empty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        list.visibility = if (isEmpty) View.GONE else View.VISIBLE
        emptyText.text = getString(emptyMsg)
        accessButton.visibility = if (needAccess) View.VISIBLE else View.GONE
    }

    private fun queryDevicePdfs(): List<Row> {
        val out = ArrayList<Row>()
        val base = MediaStore.Files.getContentUri("external")
        val cols = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
        )
        try {
            contentResolver.query(base, cols, "${MediaStore.Files.FileColumns.MIME_TYPE}=?", arrayOf("application/pdf"),
                "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC")?.use { c ->
                while (c.moveToNext() && out.size < 2000) {
                    val id = c.getLong(0)
                    val name = c.getString(1) ?: continue
                    val size = c.getLong(2)
                    val date = c.getLong(3) * 1000L
                    out += Row(ContentUris.withAppendedId(base, id), name, "", Library.keyFor(Uri.EMPTY, name, size), null, size, date)
                }
            }
        } catch (_: Exception) { }
        return out
    }

    private fun hasAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun requestAccess() {
        if (Build.VERSION.SDK_INT < 30) {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), REQ_PERM)
            return
        }
        val tries = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        )
        for (i in tries) {
            try { startActivity(i); return } catch (_: Exception) { }
        }
        SahlUi.sahlDialog(
            activity = this,
            title = getString(R.string.device_access_title),
            message = getString(R.string.tv_access_hint),
            positiveText = getString(android.R.string.ok),
        )
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERM) refresh()
    }

    // ---- actions -----------------------------------------------------------------------

    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf")
        try { startActivityForResult(i, REQ_PICK) } catch (_: Exception) {
            Toast.makeText(this, R.string.no_picker, Toast.LENGTH_LONG).show()
            selectTab(true)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        Library.keepAccess(this, uri, data.flags or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        openUri(uri)
    }

    private fun openRow(r: Row) = openUri(r.uri, r.book)

    private fun openUri(uri: Uri, book: Book? = null) {
        val i = Intent(this, ReaderActivity::class.java).setData(uri)
        if (uri.scheme == "content") i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (book != null) i.putExtra(ReaderActivity.EXTRA_BOOK_KEY, book.key)
        try {
            startActivity(i)
        } catch (_: SecurityException) {
            if (book != null) {
                SahlUi.sahlDialog(
                    activity = this,
                    title = book.name.ifBlank { getString(R.string.app_name) },
                    message = getString(R.string.file_gone),
                    positiveText = getString(R.string.remove_recent),
                    destructivePositive = true,
                    onPositive = {
                        Library.remove(this, book.key)
                        refresh()
                    },
                    negativeText = getString(android.R.string.cancel),
                )
            } else {
                Toast.makeText(this, R.string.file_gone, Toast.LENGTH_LONG).show()
            }
        } catch (_: Exception) {
            Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
        }
    }

    private fun start(i: Intent) {
        try { startActivity(i) } catch (_: Exception) { Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show() }
    }

    private fun showUpdate(r: Updater.Release) {
        SahlUi.sahlDialog(
            activity = this,
            title = Updater.availableText(this, r),
            message = r.notes.ifBlank { Updater.updateNowText(this) },
            positiveText = Updater.updateNowText(this),
            onPositive = { Updater.download(this, r) },
            negativeText = getString(android.R.string.cancel),
        )
    }

    private fun showWifiTransfer() {
        var received = 0
        lateinit var statusView: TextView
        val transfer = WifiTransfer(this) { _, _ ->
            received++
            runOnUiThread {
                if (!isFinishing) {
                    statusView.text = getString(R.string.received_count, received)
                    refresh()
                }
            }
        }
        if (!transfer.start()) {
            Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
            return
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        box.addView(TextView(this).apply {
            text = getString(R.string.send_from_phone_desc)
            textSize = 14f
            SahlUi.applyFont(this)
            gravity = Gravity.CENTER
            setTextColor(pal.sub)
        })
        val qrSize = dp(180)
        val qrBmp = runCatching { QrCode.generate("${transfer.url}/?code=${transfer.code}", qrSize) }.getOrNull()
        if (qrBmp != null) {
            box.addView(ImageView(this).apply {
                setImageBitmap(qrBmp)
                background = Ui.rounded(Color.WHITE, dp(14).toFloat(), dp(1), pal.divider)
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }, LinearLayout.LayoutParams(qrSize + dp(16), qrSize + dp(16)).apply {
                topMargin = dp(12)
                bottomMargin = dp(6)
            })
        }
        box.addView(TextView(this).apply {
            text = transfer.url
            textSize = 16.5f
            SahlUi.applyFont(this, bold = true)
            setTextColor(pal.accent)
            setTextIsSelectable(true)
            setPadding(0, dp(6), 0, dp(2))
        })
        box.addView(TextView(this).apply {
            text = transfer.code
            textSize = 30f
            typeface = Typeface.MONOSPACE
            setTextColor(pal.gold)
            setPadding(0, dp(2), 0, dp(6))
        })
        statusView = SahlUi.statusPill(this, getString(R.string.received_count, 0), pal.accentSoft, pal.accent)
        box.addView(statusView, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })

        SahlUi.sahlDialog(
            activity = this,
            title = getString(R.string.wifi_transfer),
            content = box,
            positiveText = getString(android.R.string.ok),
            onDismiss = { transfer.stop() },
        )
    }

    // ---- adapter -----------------------------------------------------------------------

    private inner class RowAdapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = (convertView as? LinearLayout) ?: makeRow()
            val r = rows[position]
            val thumb = row.getChildAt(0) as ImageView
            val texts = row.getChildAt(1) as LinearLayout
            val titleRow = texts.getChildAt(0) as LinearLayout
            val titleView = titleRow.getChildAt(0) as TextView
            val pinBadge = titleRow.getChildAt(1) as TextView
            val subView = texts.getChildAt(1) as TextView
            val progTrack = texts.getChildAt(2) as FrameLayout
            val progFill = progTrack.getChildAt(0)
            val moreBtn = row.getChildAt(2) as ImageView
            val check = row.getChildAt(3) as FrameLayout

            titleView.text = r.name.removeSuffix(".pdf").removeSuffix(".PDF")
            pinBadge.visibility = if (r.pinned) View.VISIBLE else View.GONE
            val subText = r.sub.ifEmpty {
                if (r.size > 0L || r.dateMs > 0L) {
                    (Formatter.formatShortFileSize(this@MainActivity, r.size) + " · " +
                        DateUtils.formatDateTime(this@MainActivity, r.dateMs, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)).also { r.sub = it }
                } else ""
            }
            subView.text = subText
            if (r.progress > 0f) {
                progTrack.visibility = View.VISIBLE
                progTrack.post {
                    val w = progTrack.width
                    if (w > 0) {
                        val lp = progFill.layoutParams
                        lp.width = (w * r.progress).toInt().coerceAtLeast(dp(4))
                        progFill.layoutParams = lp
                    }
                }
            } else {
                progTrack.visibility = View.GONE
            }
            bindThumb(thumb, r.key)
            val isSel = multiSelect && selectedUris.contains(r.uri.toString())
            moreBtn.visibility = if (multiSelect) View.GONE else View.VISIBLE
            moreBtn.setOnClickListener { showRowMenu(r) }
            check.visibility = if (multiSelect) View.VISIBLE else View.GONE
            SahlUi.updateCheckBadge(check, isSel)
            row.background = if (isSel) Ui.rounded(pal.card, dp(14).toFloat(), dp(1), pal.gold) else null
            return row
        }

        private fun makeRow() = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(8), dp(10))
            addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = Ui.rounded(pal.card, dp(8).toFloat(), dp(1), pal.divider)
                clipToOutline = true
            }, LinearLayout.LayoutParams(dp(46), dp(62)))
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(6), 0)
            }
            val titleRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(TextView(context).apply {
                setTextColor(pal.text)
                textSize = 15.5f
                SahlUi.applyFont(this, bold = true)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
            titleRow.addView(TextView(context).apply {
                text = getString(R.string.pinned_badge)
                textSize = 10.5f
                setTextColor(Color.parseColor("#111C18"))
                SahlUi.applyFont(this, bold = true)
                setPadding(dp(7), dp(2), dp(7), dp(2))
                background = Ui.rounded(pal.gold, dp(10).toFloat())
                visibility = View.GONE
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
            texts.addView(titleRow, LinearLayout.LayoutParams(-1, -2))
            texts.addView(TextView(context).apply {
                setTextColor(pal.sub)
                textSize = 12.5f
                SahlUi.applyFont(this)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            })
            val progTrack = FrameLayout(context).apply {
                background = Ui.rounded(pal.surfaceAlt, dp(2).toFloat())
                visibility = View.GONE
                addView(View(context).apply {
                    background = Ui.rounded(pal.accent, dp(2).toFloat())
                }, FrameLayout.LayoutParams(0, -1))
            }
            texts.addView(progTrack, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(5) })
            addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_sahl_more)
                setColorFilter(pal.sub)
                contentDescription = getString(R.string.more_actions)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(8), dp(8), dp(8), dp(8))
                isFocusable = false
            }, LinearLayout.LayoutParams(dp(36), dp(36)))
            addView(SahlUi.checkBadge(context, false).apply {
                visibility = View.GONE
            }, LinearLayout.LayoutParams(dp(24), dp(24)))
        }
    }

    private fun bindThumb(v: ImageView, key: String?) {
        v.tag = key
        val cached = key?.let { thumbs.get(it) }
        if (cached != null) { v.setImageBitmap(cached); v.setPadding(0, 0, 0, 0); return }
        v.setImageResource(R.drawable.ic_sahl_pdf)
        v.setPadding(dp(10), dp(14), dp(10), dp(14))
        if (key == null) return
        io.execute {
            val f = Library.thumb(this, key)
            val bmp = if (f.exists()) BitmapFactory.decodeFile(f.path) else null
            if (bmp != null) runOnUiThread {
                thumbs.put(key, bmp)
                if (v.tag == key) { v.setImageBitmap(bmp); v.setPadding(0, 0, 0, 0) }
            }
        }
    }

    companion object {
        private const val REQ_PICK = 11
        private const val REQ_PERM = 12
    }
}

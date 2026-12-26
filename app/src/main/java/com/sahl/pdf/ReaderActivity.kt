package com.sahl.pdf

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Editable
import android.text.InputType
import android.text.Spannable
import android.text.SpannableString
import android.text.TextWatcher
import android.text.format.Formatter
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import io.legere.pdfiumandroid.PdfPasswordException
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

class ReaderActivity : Activity(), PdfView.Listener {

    private val renderer = Renderer()
    private lateinit var pdfView: PdfView
    private lateinit var topBar: LinearLayout
    private lateinit var searchBar: LinearLayout
    private lateinit var annotateBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var bookmarkBtn: ImageView
    private lateinit var searchInput: EditText
    private lateinit var searchCount: TextView
    private lateinit var pageLabel: TextView
    private lateinit var pagePill: TextView
    private lateinit var zoomPill: TextView
    private lateinit var scrubberPreview: LinearLayout
    private lateinit var scrubberThumb: ImageView
    private lateinit var scrubberText: TextView
    private var scrubberThumbGen = 0
    private val navThumbCache = object : android.util.LruCache<Int, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount
    }
    private lateinit var selectionBar: LinearLayout
    private lateinit var seek: SahlUi.SahlSlider
    private lateinit var navBackBtn: ImageView
    private lateinit var navFwdBtn: ImageView
    private lateinit var progress: ProgressBar
    private var refreshAnnotateUiCallback: (() -> Unit)? = null
    private val history = AnnotationHistory()
    private var embeddedLoadGen = 0
    private var volumeKeysTurn = false

    private lateinit var autoScrollBar: LinearLayout
    private lateinit var autoScrollPlayBtn: ImageView
    private lateinit var autoScrollSpeedLabel: TextView
    private var autoScrollActive = false
    private var autoScrollPaused = false
    private var autoScrollSpeedDpPerSec = 42f
    private var autoScrollLastNs = 0L
    private val autoScrollFrame = object : Runnable {
        override fun run() {
            if (!autoScrollActive || autoScrollPaused || isFinishing || isDestroyed) return
            val now = System.nanoTime()
            val dt = if (autoScrollLastNs == 0L) 0.016f else ((now - autoScrollLastNs) / 1_000_000_000f).coerceIn(0.001f, 0.1f)
            autoScrollLastNs = now
            val dy = autoScrollSpeedDpPerSec * resources.displayMetrics.density * dt
            val more = pdfView.scrollByContinuous(dy)
            if (more) {
                pdfView.postOnAnimation(this)
            } else {
                autoScrollPaused = true
                updateAutoScrollUi()
            }
        }
    }

    private var doc: PdfDoc? = null
    @Volatile private var bgDoc: PdfDoc? = null
    private val docClosedLatch = CountDownLatch(1)
    private lateinit var uri: Uri
    private var name = ""
    private var size = -1L
    private var key = ""
    private var hasPersistableAccess = false
    private var docPassword: String? = null
    private var embeddedAnnotations: List<EmbeddedAnnotation> = emptyList()
    private var pendingEmbeddedEdit: ((java.io.OutputStream) -> Boolean)? = null
    private val formEditState = FormEditState()
    private val formFlushHandler = Handler(Looper.getMainLooper())
    private val formFlushRunnable = Runnable { flushFormEditsNow() }
    private val formSaveExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sahl-form-save").apply { isDaemon = true }
    }
    private val flushCompleteCallbacks = ArrayList<() -> Unit>()
    private var flushBlockingSpinner = false
    private var uriReadOnly = false
    private var readOnlySavePromptDismissed = false
    private var pendingFormSaveAs = false
    private var pendingFormTmpFile: File? = null
    private var pendingFormTmpBatch: FormEditState.FlushBatch? = null
    private var activityResumed = false
    private var closeRequested = false

    private sealed class FormSwapResult {
        class Saved(val doc: PdfDoc, val newSize: Long) : FormSwapResult()
        class SavedAfterQuit(val newSize: Long) : FormSwapResult()
        class ReadOnly(val doc: PdfDoc?, val tmpFile: File) : FormSwapResult()
        class Error(val doc: PdfDoc?, val tmpFile: File?) : FormSwapResult()
    }

    private val backStack = ArrayDeque<Int>()
    private val forwardStack = ArrayDeque<Int>()
    private var seekStartPage = -1
    private val chromeState = ReaderChromeState()
    private val barsShown: Boolean get() = chromeState.visible
    private var searchOpen = false
    private var searchGen = 0
    private var searchHits: List<SearchHit> = emptyList()
    private var searchIdx = -1

    private var pendingSignature: Library.SavedSignature? = null
    private var pendingStampText: String? = null
    private var pendingStampColor: Int = 0xFF0B5D4B.toInt()
    private var pendingProtectPassword: String? = null

    private lateinit var reflowOverlay: LinearLayout
    private lateinit var reflowText: TextView
    private lateinit var reflowPageLabel: TextView
    private var reflowOpen = false
    private var reflowTextSp = 17f

    private lateinit var ttsBar: LinearLayout
    private lateinit var ttsPlayBtn: ImageView
    private lateinit var ttsSpeedBtn: TextView
    private lateinit var ttsStatus: TextView
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsPlaying = false
    private var ttsSpeed = 1.0f
    private var ttsChunks: List<String> = emptyList()
    private var ttsChunkIdx = 0
    private var ttsPage = 0

    private val prefs by lazy { getSharedPreferences(SettingsActivity.PREFS, MODE_PRIVATE) }
    private val hidePill = Runnable { pagePill.animate().alpha(0f).setDuration(250).start() }
    private val hideZoomPill = Runnable {
        zoomPill.animate().alpha(0f).setDuration(250).withEndAction { zoomPill.visibility = View.GONE }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        val target = documentUri(intent)
        if (target == null) { finish(); return }
        uri = target
        hasPersistableAccess = Library.keepAccess(this, uri, intent.flags)
        val (n, s) = Library.describe(this, uri)
        name = n; size = s
        val hintKey = intent.getStringExtra(EXTRA_BOOK_KEY)
        key = Library.resolveKey(Library.all(this), hintKey, uri.toString(), name, size) {
            Library.hasSavedMetadata(this, it)
        }

        buildUi()
        applyPrefs()
        open(null)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        SahlUi.reconfigureOpenDialogs()
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        if (::pdfView.isInitialized) applyPrefs()
    }

    private fun applyPrefs() {
        if (Ui.isTv(this) && !prefs.getBoolean(SettingsActivity.TV_DEFAULTS_DONE, false)) {
            prefs.edit()
                .putInt(SettingsActivity.FLOW_MODE, FlowMode.HORIZONTAL_LTR.ordinal)
                .putInt(SettingsActivity.FIT_MODE, FitMode.PAGE.ordinal)
                .putBoolean(SettingsActivity.TWO_PAGE, true)
                .putBoolean(SettingsActivity.TV_DEFAULTS_DONE, true)
                .apply()
        }
        val flows = FlowMode.entries
        pdfView.flowMode = flows[prefs.getInt(SettingsActivity.FLOW_MODE, 0).coerceIn(0, flows.lastIndex)]
        val fits = FitMode.entries
        pdfView.fitMode = fits[prefs.getInt(SettingsActivity.FIT_MODE, 0).coerceIn(0, fits.lastIndex)]
        pdfView.twoPage = prefs.getBoolean(SettingsActivity.TWO_PAGE, false)
        pdfView.cropMargins = prefs.getBoolean(SettingsActivity.CROP_MARGINS, false)
        val nightLegacy = prefs.getBoolean(SettingsActivity.NIGHT, false)
        val themeIdx = prefs.getInt(SettingsActivity.READING_THEME, if (nightLegacy) 1 else 0).coerceIn(0, 3)
        applyReadingTheme(PdfView.ReadingTheme.entries[themeIdx], save = false)
        reflowTextSp = prefs.getFloat(SettingsActivity.REFLOW_TEXT_SP, 17f).coerceIn(13f, 28f)
        volumeKeysTurn = prefs.getBoolean(SettingsActivity.VOLUME_KEYS_TURN, false)
        if (prefs.getBoolean(SettingsActivity.KEEP_SCREEN, true)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun applyReadingTheme(theme: PdfView.ReadingTheme, save: Boolean = true) {
        pdfView.readingTheme = theme
        pdfView.paperBg = when (theme) {
            PdfView.ReadingTheme.LIGHT -> getColor(R.color.reader_bg)
            PdfView.ReadingTheme.NIGHT -> Color.rgb(12, 14, 13)
            PdfView.ReadingTheme.SEPIA -> Color.rgb(228, 214, 185)
            PdfView.ReadingTheme.EMERALD -> Color.rgb(206, 224, 214)
        }
        if (save) {
            prefs.edit()
                .putInt(SettingsActivity.READING_THEME, theme.ordinal)
                .putBoolean(SettingsActivity.NIGHT, theme == PdfView.ReadingTheme.NIGHT)
                .apply()
        }
        if (::reflowOverlay.isInitialized && reflowOpen) styleReflowTheme()
    }

    private fun documentUri(i: Intent): Uri? = when (i.action) {
        Intent.ACTION_SEND ->
            if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") (i.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
        else -> i.data
    }

    // ---- UI ----------------------------------------------------------------------------

    private fun dp(v: Number) = Ui.dp(this, v)

    private fun icon(res: Int, desc: Int, click: (View) -> Unit) = SahlUi.iconButton(
        this,
        res,
        getString(desc),
        Color.WHITE,
        Color.TRANSPARENT,
        sizeDp = 44,
        iconPaddingDp = 10,
        radiusDp = 22,
        click = click,
    )

    private fun barIcon(res: Int, desc: Int, bgColor: Int = Color.TRANSPARENT, click: (View) -> Unit) = SahlUi.iconButton(
        this,
        res,
        getString(desc),
        Color.WHITE,
        bgColor,
        sizeDp = 40,
        iconPaddingDp = 9,
        radiusDp = 16,
        click = click,
    )

    private fun buildUi() {
        val barColor = getColor(R.color.reader_bar)
        val root = FrameLayout(this)

        pdfView = PdfView(this, renderer).apply {
            listener = this@ReaderActivity
            isFocusable = true
            isFocusableInTouchMode = true
        }
        root.addView(pdfView, FrameLayout.LayoutParams(-1, -1))

        val topContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(barColor)
            isClickable = true
        }

        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
        }
        topBar.addView(icon(R.drawable.ic_back, R.string.app_name) { requestClose() })
        titleView = TextView(this).apply {
            text = name.removeSuffix(".pdf").removeSuffix(".PDF")
            setTextColor(Color.WHITE)
            textSize = 16f
            SahlUi.applyFont(this, bold = true)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(4), 0, dp(4), 0)
        }
        topBar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        topBar.addView(icon(R.drawable.ic_sahl_search, R.string.search) { openSearch() })
        topBar.addView(icon(R.drawable.ic_annotate, R.string.annotate) { toggleAnnotateBar() })
        bookmarkBtn = icon(R.drawable.ic_bookmark, R.string.bookmark_add) { toggleCurrentBookmark() }
        topBar.addView(bookmarkBtn)
        topBar.addView(icon(R.drawable.ic_sahl_more, R.string.settings_title) { showMenu(it) })
        topContainer.addView(topBar, LinearLayout.LayoutParams(-1, -2))

        annotateBar = buildAnnotateBar()
        topContainer.addView(annotateBar, LinearLayout.LayoutParams(-1, -2))

        searchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(8), dp(6))
            visibility = View.GONE
        }
        searchInput = EditText(this).apply {
            hint = getString(R.string.search_hint)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#97A7A1"))
            textSize = 15f
            SahlUi.applyFont(this)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = Ui.rounded(Color.parseColor("#22FFFFFF"), dp(10).toFloat())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) { runSearch(); true } else false
            }
        }
        searchBar.addView(searchInput, LinearLayout.LayoutParams(0, -2, 1f))
        searchCount = TextView(this).apply {
            setTextColor(Color.parseColor("#D8E0DC"))
            textSize = 13f
            SahlUi.applyFont(this)
            setPadding(dp(8), dp(6), dp(6), dp(6))
            setOnClickListener { showSearchResultsSheet() }
        }
        searchBar.addView(searchCount)
        searchBar.addView(barIcon(R.drawable.ic_list, R.string.search_results_list) { showSearchResultsSheet() })
        searchBar.addView(barIcon(R.drawable.ic_arrow_up, R.string.prev_match) { stepSearch(-1) })
        searchBar.addView(barIcon(R.drawable.ic_arrow_down, R.string.next_match) { stepSearch(1) })
        searchBar.addView(icon(R.drawable.ic_close, android.R.string.cancel) { closeSearch() })
        topContainer.addView(searchBar, LinearLayout.LayoutParams(-1, -2))

        root.addView(topContainer, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        topContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncChromeInsets() }

        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(barColor)
            setPadding(dp(12), dp(4), dp(12), dp(6))
            isClickable = true
        }
        val seekRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pageLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13.5f
            SahlUi.applyFont(this, bold = true)
            minWidth = dp(92)
            Ui.focusable(this, Color.TRANSPARENT, dp(12).toFloat(), Color.parseColor("#E2C25B"))
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setOnClickListener { askPage() }
        }
        seekRow.addView(pageLabel)
        seek = SahlUi.SahlSlider(this).apply {
            setOnChangeListener(object : SahlUi.SahlSlider.OnChangeListener {
                override fun onProgressChanged(progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        pdfView.goTo(progress)
                        updateLabel(progress)
                        showScrubberPreview(progress)
                    }
                }
                override fun onStartTracking() {
                    seekStartPage = pdfView.page
                    showScrubberPreview(pdfView.page)
                }
                override fun onStopTracking() {
                    hideScrubberPreview()
                    val from = seekStartPage
                    seekStartPage = -1
                    if (from >= 0 && from != pdfView.page) {
                        recordJumpFrom(from)
                    }
                }
            })
        }
        seekRow.addView(seek, LinearLayout.LayoutParams(0, dp(36), 1f))
        bottomBar.addView(seekRow)

        val navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), 0)
        }
        fun navIconBtn(res: Int, descRes: Int, click: () -> Unit) = SahlUi.iconButton(
            this,
            res,
            getString(descRes),
            Color.WHITE,
            Color.parseColor("#1FFFFFFF"),
            sizeDp = 42,
            iconPaddingDp = 8,
            radiusDp = 14,
        ) { click() }
        navBackBtn = navIconBtn(R.drawable.ic_undo, R.string.jump_back) { jumpHistoryBack() }
        navFwdBtn = navIconBtn(R.drawable.ic_redo, R.string.jump_forward) { jumpHistoryForward() }
        navRow.addView(navBackBtn, LinearLayout.LayoutParams(dp(42), dp(34)).apply { marginEnd = dp(6) })
        navRow.addView(navFwdBtn, LinearLayout.LayoutParams(dp(42), dp(34)).apply { marginEnd = dp(6) })
        navRow.addView(navIconBtn(R.drawable.ic_toc, R.string.navigator_title) { showNavigator(0) },
            LinearLayout.LayoutParams(dp(42), dp(34)).apply { marginEnd = dp(6) })
        navRow.addView(navIconBtn(R.drawable.ic_night, R.string.reading_theme) { toggleNight() },
            LinearLayout.LayoutParams(dp(42), dp(34)))
        navRow.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
        navRow.addView(navIconBtn(R.drawable.ic_chevron_prev, R.string.prev_page) { stepOnePage(-1) },
            LinearLayout.LayoutParams(dp(42), dp(34)).apply { marginEnd = dp(6) })
        navRow.addView(navIconBtn(R.drawable.ic_chevron_next, R.string.next_page) { stepOnePage(1) },
            LinearLayout.LayoutParams(dp(42), dp(34)))
        bottomBar.addView(navRow)
        updateNavButtons()

        root.addView(bottomBar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        bottomBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncChromeInsets() }

        pagePill = SahlUi.statusPill(this, "", Color.parseColor("#CC0F1715"), Color.WHITE).apply {
            alpha = 0f
        }
        root.addView(pagePill, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(24)
        })

        zoomPill = SahlUi.statusPill(this, "100%", Color.parseColor("#DD0F1715"), Color.parseColor("#E2C25B"), Color.parseColor("#44E2C25B")).apply {
            visibility = View.GONE
            alpha = 0f
            contentDescription = getString(R.string.reset_zoom)
            setOnClickListener {
                pdfView.animateZoom(1f)
                removeCallbacks(hideZoomPill)
                visibility = View.GONE
            }
        }
        root.addView(zoomPill, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(64)
            marginEnd = dp(14)
        })

        scrubberPreview = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = Ui.rounded(Color.parseColor("#EB0F1715"), dp(16).toFloat(), dp(1), Color.parseColor("#55E2C25B"))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            visibility = View.GONE
        }
        scrubberThumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = Ui.rounded(Color.WHITE, dp(8).toFloat())
            clipToOutline = true
        }
        scrubberPreview.addView(scrubberThumb, LinearLayout.LayoutParams(dp(92), dp(126)))
        scrubberText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12.5f
            SahlUi.applyFont(this, bold = true)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        }
        scrubberPreview.addView(scrubberText)
        root.addView(scrubberPreview, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(112)
        })

        autoScrollBar = buildAutoScrollBar()
        root.addView(autoScrollBar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(86)
        })

        val highlightColors = intArrayOf(
            0xFFFFF04D.toInt(),  // Vivid Yellow (Xodo-clear)
            0xFF5CE6FF.toInt(),  // Bright Cyan
            0xFF7BFF6B.toInt(),  // Bright Green
            0xFFFF85B3.toInt(),  // Bright Pink
            0xFFFFBE55.toInt(),  // Vivid Orange
        )
        var activeColor = highlightColors[0]
        val colorDots = ArrayList<View>()

        selectionBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = Ui.rounded(Color.parseColor("#EB0F1715"), dp(22).toFloat(), dp(1), Color.parseColor("#33FFFFFF"))
            setPadding(dp(10), dp(6), dp(10), dp(4))
            visibility = View.GONE
        }

        val dotsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(4))
        }
        fun refreshDots() {
            for (i in colorDots.indices) {
                val c = highlightColors[i] or 0xFF000000.toInt()
                val selected = highlightColors[i] == activeColor
                colorDots[i].background = Ui.rounded(c, dp(12).toFloat(), if (selected) dp(2) else 0, Color.WHITE)
            }
            pdfView.selectionColor = activeColor
        }
        for (c in highlightColors) {
            val dot = View(this).apply {
                setOnClickListener {
                    activeColor = c
                    refreshDots()
                }
            }
            colorDots += dot
            dotsRow.addView(dot, LinearLayout.LayoutParams(dp(22), dp(22)).apply { setMargins(dp(6), 0, dp(6), 0) })
        }
        refreshDots()
        selectionBar.addView(dotsRow)

        val actionsRow = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val btns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun selBtn(label: Int, click: () -> Unit) = TextView(this).apply {
            text = getString(label)
            setTextColor(Color.WHITE)
            textSize = 13f
            SahlUi.applyFont(this, bold = true)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            Ui.focusable(this, Color.TRANSPARENT, dp(16).toFloat(), Color.parseColor("#E2C25B"))
            setOnClickListener { click() }
        }
        btns.addView(selBtn(R.string.copy) { copySelection() })
        btns.addView(selBtn(R.string.highlight) { saveSelection(withNote = false, color = activeColor, style = "highlight") })
        btns.addView(selBtn(R.string.underline) { saveSelection(withNote = false, color = activeColor, style = "underline") })
        btns.addView(selBtn(R.string.strikeout) { saveSelection(withNote = false, color = activeColor, style = "strikeout") })
        btns.addView(selBtn(R.string.squiggly) { saveSelection(withNote = false, color = activeColor, style = "squiggly") })
        btns.addView(selBtn(R.string.add_note) { saveSelection(withNote = true, color = activeColor, style = "highlight") })
        btns.addView(icon(R.drawable.ic_close, android.R.string.cancel) { pdfView.clearSelection() })
        actionsRow.addView(btns)
        selectionBar.addView(actionsRow)

        root.addView(selectionBar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(72)
        })

        ttsBar = buildTtsBar()
        root.addView(ttsBar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(86)
        })

        reflowOverlay = buildReflowOverlay()
        root.addView(reflowOverlay, FrameLayout.LayoutParams(-1, -1))

        progress = ProgressBar(this)
        root.addView(progress, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))

        root.setOnApplyWindowInsetsListener { _, insets ->
            val (left, top, right, bottom) = if (Build.VERSION.SDK_INT >= 30) {
                val ins = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                intArrayOf(ins.left, ins.top, ins.right, ins.bottom)
            } else {
                @Suppress("DEPRECATION")
                intArrayOf(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            topContainer.setPadding(left, top, right, 0)
            bottomBar.setPadding(dp(16) + left, dp(6), dp(8) + right, dp(6) + bottom)
            reflowOverlay.setPadding(left, top, right, bottom)
            (zoomPill.layoutParams as FrameLayout.LayoutParams).apply {
                topMargin = dp(64) + top
                marginEnd = dp(14) + right
            }
            (pagePill.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(24) + bottom
            (scrubberPreview.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(112) + bottom
            (autoScrollBar.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(86) + bottom
            (selectionBar.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(72) + bottom
            (ttsBar.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(86) + bottom
            zoomPill.requestLayout()
            pagePill.requestLayout()
            scrubberPreview.requestLayout()
            autoScrollBar.requestLayout()
            selectionBar.requestLayout()
            ttsBar.requestLayout()
            insets
        }
        setContentView(root)
        root.requestApplyInsets()
        layoutBehindSystemBars()
    }

    private fun layoutBehindSystemBars() {
        SahlCore.enableEdgeToEdge(this, darkBars = true)
    }

    private fun syncChromeInsets() {
        val topParent = topBar.parent as? View ?: return
        val (top, bottom) = chromeState.chromeInsets(topParent.height.toFloat(), bottomBar.height.toFloat())
        pdfView.setChromeInsets(top, bottom)
    }

    private fun setBars(show: Boolean) {
        if (!chromeState.setVisible(show)) return
        applyBarsVisibility(show)
    }

    @Suppress("DEPRECATION")
    private fun applyBarsVisibility(show: Boolean) {
        syncChromeInsets()
        val topParent = topBar.parent as View
        for (bar in listOf(topParent, bottomBar)) {
            bar.animate().cancel()
            if (show) {
                bar.visibility = View.VISIBLE
                bar.animate().alpha(1f).setDuration(150).withEndAction(null).start()
            } else {
                bar.animate().alpha(0f).setDuration(150).withEndAction { bar.visibility = View.GONE }.start()
            }
        }
        if (show && ::pagePill.isInitialized) {
            pagePill.removeCallbacks(hidePill)
            pagePill.animate().cancel()
            pagePill.alpha = 0f
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let { c ->
                if (show) c.show(WindowInsets.Type.systemBars())
                else {
                    c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    c.hide(WindowInsets.Type.systemBars())
                }
            }
        } else {
            val base = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            window.decorView.systemUiVisibility = if (show) base else base or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
        if (!show) pdfView.requestFocus()
    }

    private fun updateLabel(p: Int) {
        val n = pdfView.pageCount
        val pct = if (n > 0) ((p + 1) * 100 / n).coerceIn(0, 100) else 0
        val txt = "${getString(R.string.page_short, p + 1, n)} · $pct%"
        pageLabel.text = txt
        pagePill.text = txt
        updateBookmarkIcon(p)
    }

    private fun recordJumpFrom(fromPage: Int) {
        if (backStack.lastOrNull() != fromPage) {
            backStack.addLast(fromPage)
            while (backStack.size > 50) backStack.removeFirst()
        }
        forwardStack.clear()
        updateNavButtons()
    }

    private fun jumpToPage(target: Int) {
        val n = pdfView.pageCount
        if (n <= 0) return
        val p = target.coerceIn(0, n - 1)
        val cur = pdfView.page
        if (p != cur) recordJumpFrom(cur)
        pdfView.goTo(p)
        updateLabel(p)
    }

    private fun jumpHistoryBack() {
        if (backStack.isEmpty()) return
        val cur = pdfView.page
        val target = backStack.removeLast()
        if (forwardStack.lastOrNull() != cur) forwardStack.addLast(cur)
        pdfView.goTo(target)
        updateLabel(target)
        updateNavButtons()
    }

    private fun jumpHistoryForward() {
        if (forwardStack.isEmpty()) return
        val cur = pdfView.page
        val target = forwardStack.removeLast()
        if (backStack.lastOrNull() != cur) backStack.addLast(cur)
        pdfView.goTo(target)
        updateLabel(target)
        updateNavButtons()
    }

    private fun stepOnePage(dir: Int) {
        val next = pdfView.stepPage(dir = dir)
        pdfView.goTo(next)
        updateLabel(next)
    }

    private fun updateNavButtons() {
        if (!::navBackBtn.isInitialized) return
        navBackBtn.alpha = if (backStack.isEmpty()) 0.3f else 1f
        navBackBtn.isEnabled = backStack.isNotEmpty()
        navFwdBtn.alpha = if (forwardStack.isEmpty()) 0.3f else 1f
        navFwdBtn.isEnabled = forwardStack.isNotEmpty()
    }

    private fun updateBookmarkIcon(p: Int) {
        if (!::bookmarkBtn.isInitialized) return
        val marked = Library.isBookmarked(this, key, p)
        bookmarkBtn.setImageResource(if (marked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark)
        if (marked) bookmarkBtn.clearColorFilter() else bookmarkBtn.setColorFilter(Color.WHITE)
    }

    // ---- document ----------------------------------------------------------------------

    private fun open(password: String?) {
        docPassword = password
        progress.visibility = View.VISIBLE
        renderer.call({
            val old = bgDoc
            bgDoc = null
            old?.close()
            PdfDoc.open(this, uri, password).also { bgDoc = it }
        }) { r ->
            progress.visibility = View.GONE
            r.onSuccess { d -> onOpened(d) }
            r.onFailure { e ->
                android.util.Log.e("SahlPDF", "Failed to open $uri", e)
                if (e is PdfPasswordException) askPassword(password != null)
                else {
                    val msg = if (e is SecurityException || e is java.io.FileNotFoundException) R.string.file_gone else R.string.cannot_open
                    val detail = "${e.javaClass.simpleName}: ${e.message ?: ""}".trim()
                    fail(msg, detail)
                }
            }
        }
    }

    private fun onOpened(d: PdfDoc) {
        doc = d
        val saved = Library.get(this, key)
        val start = saved?.page?.coerceIn(0, d.pageCount - 1) ?: 0
        navThumbCache.evictAll()
        history.clear()
        seek.max = d.pageCount - 1
        pdfView.setDocument(d, start)
        pdfView.setAnnotations(Library.annotations(this, key))
        pdfView.setInks(Library.inks(this, key))
        pdfView.setShapes(Library.shapes(this, key))
        pdfView.setSignatures(Library.signatures(this, key))
        reloadEmbeddedAnnotations()
        updateLabel(start)
        Library.upsert(this, Book(key, uri.toString(), name, size, d.pageCount, start, System.currentTimeMillis()))
        if (Library.needsLocalCopy(uri.scheme, uri.authority, packageName, hasPersistableAccess)) {
            val appCtx = applicationContext
            val srcUri = uri
            val docKey = key
            val docName = name
            Thread({
                val cached = Library.cacheLocalCopy(appCtx, srcUri, docKey, docName)
                if (cached != null) {
                    Library.updateBookMeta(appCtx, docKey, newUri = cached.first.toString(), newSize = cached.second)
                }
            }, "sahl-cache-recent").start()
        }
        val thumb = Library.thumb(this, key)
        if (!thumb.exists()) {
            val w = dp(96)
            renderer.call({
                val bmp = d.renderThumb(0, w)
                FileOutputStream(thumb).use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            }) { }
        }
    }

    private fun reloadEmbeddedAnnotations() {
        val targetUri = uri
        val pwd = docPassword
        val gen = ++embeddedLoadGen
        Thread({
            val all = try { EmbeddedAnnotations.loadAll(this, targetUri, pwd) } catch (_: Throwable) {
                LoadedEmbedded(emptyList(), emptyList())
            }
            if (gen != embeddedLoadGen || isDestroyed) return@Thread
            val loaded = all.annotations
            val fields = all.formFields
            val textSubtypes = setOf("Highlight", "Underline", "StrikeOut", "Squiggly")
            val needIndices = loaded.withIndex()
                .filter { (_, ea) -> ea.contents.isBlank() && ea.subtype in textSubtypes }
                .take(250)
                .mapTo(HashSet()) { it.index }
            if (doc != null && needIndices.isNotEmpty()) {
                renderer.call({
                    val cur = bgDoc ?: return@call loaded
                    loaded.mapIndexed { idx, ea ->
                        if (idx in needIndices) {
                            val snip = cur.textInRect(ea.page, ea.bounds)
                            if (snip.isNotBlank()) ea.copy(snippet = snip) else ea
                        } else ea
                    }
                }) { r ->
                    val enriched = r.getOrDefault(loaded)
                    if (!isFinishing && gen == embeddedLoadGen && uri == targetUri) {
                        embeddedAnnotations = enriched
                        pdfView.setEmbeddedAnnotations(enriched)
                        formEditState.loadFromDisk(fields)
                        pdfView.setFormFields(formEditState.fields, formEditState.overriddenFieldNames())
                    }
                }
            } else {
                runOnUiThread {
                    if (isFinishing || gen != embeddedLoadGen || uri != targetUri) return@runOnUiThread
                    embeddedAnnotations = loaded
                    pdfView.setEmbeddedAnnotations(loaded)
                    formEditState.loadFromDisk(fields)
                    pdfView.setFormFields(formEditState.fields, formEditState.overriddenFieldNames())
                }
            }
        }, "sahl-load-embedded").start()
    }

    private fun askPassword(wrong: Boolean) {
        val input = SahlUi.styledInput(
            this,
            getString(R.string.password_hint),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )
        SahlUi.sahlDialog(
            activity = this,
            title = getString(R.string.password_title),
            message = if (wrong) getString(R.string.wrong_password) else null,
            content = input,
            positiveText = getString(R.string.open),
            onPositive = { open(input.text.toString()) },
            negativeText = getString(android.R.string.cancel),
            onNegative = { finish() },
            onCancel = { finish() },
        )
    }

    private fun fail(msg: Int, detail: String = "") {
        val text = if (detail.isBlank()) getString(msg) else "${getString(msg)}\n\n($detail)"
        SahlUi.sahlDialog(
            activity = this,
            message = text,
            positiveText = getString(android.R.string.ok),
            onPositive = { finish() },
            onCancel = { finish() },
        )
    }

    // ---- search ------------------------------------------------------------------------

    private fun openSearch() {
        searchOpen = true
        setBars(true)
        searchBar.visibility = View.VISIBLE
        searchInput.requestFocus()
        getSystemService(InputMethodManager::class.java)?.showSoftInput(searchInput, 0)
    }

    private fun closeSearch() {
        searchOpen = false
        searchGen++
        searchHits = emptyList()
        searchIdx = -1
        searchCount.text = ""
        searchBar.visibility = View.GONE
        pdfView.setSearchResults(emptyList(), -1)
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(searchInput.windowToken, 0)
        pdfView.requestFocus()
    }

    private fun runSearch() {
        val d = doc ?: return
        val q = searchInput.text.toString().trim()
        if (q.isEmpty()) return
        val gen = ++searchGen
        searchCount.text = "…"
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(searchInput.windowToken, 0)
        renderer.call({ d.search(q) { searchGen != gen || renderer.quit } }) { r ->
            if (gen != searchGen || isFinishing) return@call
            val hits = r.getOrDefault(emptyList())
            searchHits = hits
            if (hits.isEmpty()) {
                searchIdx = -1
                searchCount.text = getString(R.string.search_none)
                pdfView.setSearchResults(emptyList(), -1)
            } else {
                val cur = pdfView.page
                val firstOnOrAfter = hits.indexOfFirst { it.page >= cur }.let { if (it >= 0) it else 0 }
                searchIdx = firstOnOrAfter
                searchCount.text = getString(R.string.search_count, searchIdx + 1, hits.size)
                pdfView.setSearchResults(hits, searchIdx)
            }
        }
    }

    private fun stepSearch(delta: Int) {
        if (searchHits.isEmpty()) return
        searchIdx = (searchIdx + delta + searchHits.size) % searchHits.size
        searchCount.text = getString(R.string.search_count, searchIdx + 1, searchHits.size)
        pdfView.setSearchResults(searchHits, searchIdx)
    }

    // ---- bookmarks & actions -----------------------------------------------------------

    private fun toggleCurrentBookmark() {
        if (doc == null) return
        val p = pdfView.page
        val label = getString(R.string.page_of, p + 1, pdfView.pageCount)
        val added = Library.toggleBookmark(this, key, p, label)
        updateBookmarkIcon(p)
        Toast.makeText(this, if (added) R.string.bookmark_added else R.string.bookmark_removed, Toast.LENGTH_SHORT).show()
    }

    private fun showBookmarks() = showNavigator(2)

    private fun showContents() = showNavigator(1)

    private fun showAnnotations() = showNavigator(3)

    /**
     * Unified 4-tab Document Navigator bottom sheet:
     * 0 = Pages thumbnail grid, 1 = Contents (TOC), 2 = Bookmarks, 3 = Notes & Highlights (+ Export).
     */
    private fun showNavigator(initialTab: Int = 0) {
        val d = doc ?: return
        val pal = Palette(this)
        var dlgRef: android.app.Dialog? = null
        var activeTab = initialTab.coerceIn(0, 3)

        val rootBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(10))
        }
        val tabLabels = listOf(
            R.string.tab_pages,
            R.string.tab_contents,
            R.string.tab_bookmarks,
            R.string.tab_notes,
        )
        val tabViews = ArrayList<TextView>(4)
        val bodyHolder = FrameLayout(this)

        fun styleTabs() {
            for (i in tabViews.indices) {
                val on = i == activeTab
                Ui.focusable(
                    tabViews[i],
                    if (on) pal.accent else pal.surfaceAlt,
                    dp(14).toFloat(),
                    pal.gold,
                )
                tabViews[i].setTextColor(if (on) pal.onAccent else pal.text)
                SahlUi.applyFont(tabViews[i], bold = on)
            }
        }

        fun renderTab(tab: Int) {
            activeTab = tab
            styleTabs()
            bodyHolder.removeAllViews()
            when (tab) {
                0 -> {
                    val cols = if (resources.configuration.screenWidthDp >= 520) 4 else 3
                    val curPage = pdfView.page
                    val pageCount = d.pageCount
                    val grid = android.widget.GridView(this).apply {
                        numColumns = cols
                        horizontalSpacing = dp(8)
                        verticalSpacing = dp(8)
                        clipToPadding = false
                        setPadding(0, dp(2), 0, dp(8))
                        adapter = object : android.widget.BaseAdapter() {
                            override fun getCount() = pageCount
                            override fun getItem(p: Int) = p
                            override fun getItemId(p: Int) = p.toLong()
                            override fun getView(p: Int, cv: View?, parent: android.view.ViewGroup): View {
                                val cell = (cv as? LinearLayout) ?: LinearLayout(this@ReaderActivity).apply {
                                    orientation = LinearLayout.VERTICAL
                                    gravity = Gravity.CENTER_HORIZONTAL
                                    setPadding(dp(5), dp(5), dp(5), dp(5))
                                    addView(ImageView(context).apply {
                                        scaleType = ImageView.ScaleType.FIT_CENTER
                                        setBackgroundColor(Color.WHITE)
                                    }, LinearLayout.LayoutParams(-1, dp(112)))
                                    addView(TextView(context).apply {
                                        textSize = 12f
                                        SahlUi.applyFont(this, bold = true)
                                        gravity = Gravity.CENTER
                                        setPadding(0, dp(4), 0, 0)
                                    })
                                }
                                val isCur = p == curPage
                                cell.background = Ui.rounded(
                                    pal.surfaceAlt,
                                    dp(10).toFloat(),
                                    if (isCur) dp(2) else dp(1),
                                    if (isCur) pal.gold else pal.divider,
                                )
                                val img = cell.getChildAt(0) as ImageView
                                val lbl = cell.getChildAt(1) as TextView
                                lbl.text = "${p + 1}"
                                lbl.setTextColor(if (isCur) pal.gold else pal.text)
                                img.tag = p
                                val cached = navThumbCache.get(p)
                                if (cached != null) {
                                    img.setImageBitmap(cached)
                                } else {
                                    img.setImageBitmap(null)
                                    val wPx = dp(120)
                                    renderer.call({ d.renderThumb(p, wPx) }) { res ->
                                        val bmp = res.getOrNull() ?: return@call
                                        navThumbCache.put(p, bmp)
                                        if (img.tag == p) img.setImageBitmap(bmp)
                                    }
                                }
                                return cell
                            }
                        }
                        setOnItemClickListener { _, _, p, _ ->
                            dlgRef?.dismiss()
                            jumpToPage(p)
                        }
                    }
                    grid.post { grid.setSelection((curPage - cols).coerceAtLeast(0)) }
                    bodyHolder.addView(grid, FrameLayout.LayoutParams(-1, -1))
                }
                1 -> {
                    val status = TextView(this).apply {
                        text = getString(R.string.loading)
                        textSize = 14f
                        setTextColor(pal.sub)
                        SahlUi.applyFont(this)
                        gravity = Gravity.CENTER
                        setPadding(dp(16), dp(28), dp(16), dp(28))
                    }
                    bodyHolder.addView(status, FrameLayout.LayoutParams(-1, -1))
                    renderer.call({ d.toc() }) { r ->
                        if (activeTab != 1 || isFinishing) return@call
                        val items = r.getOrDefault(emptyList())
                        if (items.isEmpty()) {
                            status.text = getString(R.string.no_contents)
                            return@call
                        }
                        bodyHolder.removeAllViews()
                        val lv = android.widget.ListView(this).apply {
                            divider = null
                            adapter = object : android.widget.BaseAdapter() {
                                override fun getCount() = items.size
                                override fun getItem(p: Int) = items[p]
                                override fun getItemId(p: Int) = p.toLong()
                                override fun getView(p: Int, cv: View?, parent: android.view.ViewGroup): View {
                                    val tv = (cv as? TextView) ?: TextView(this@ReaderActivity).apply {
                                        textSize = 14.5f
                                        SahlUi.applyFont(this)
                                        setPadding(dp(12), dp(11), dp(12), dp(11))
                                    }
                                    val entry = items[p]
                                    tv.setTextColor(pal.text)
                                    tv.text = "\u2003".repeat(entry.depth) + entry.title + "  ·  " + (entry.page + 1)
                                    return tv
                                }
                            }
                            setOnItemClickListener { _, _, p, _ ->
                                dlgRef?.dismiss()
                                jumpToPage(items[p].page)
                            }
                        }
                        bodyHolder.addView(lv, FrameLayout.LayoutParams(-1, -1))
                    }
                }
                2 -> {
                    val list = Library.bookmarks(this, key).toMutableList()
                    if (list.isEmpty()) {
                        bodyHolder.addView(TextView(this).apply {
                            text = getString(R.string.no_bookmarks)
                            textSize = 14.5f
                            setTextColor(pal.sub)
                            SahlUi.applyFont(this)
                            gravity = Gravity.CENTER
                            setPadding(dp(16), dp(28), dp(16), dp(28))
                        }, FrameLayout.LayoutParams(-1, -1))
                    } else {
                        val lv = android.widget.ListView(this).apply {
                            divider = null
                            adapter = object : android.widget.BaseAdapter() {
                                override fun getCount() = list.size
                                override fun getItem(p: Int) = list[p]
                                override fun getItemId(p: Int) = p.toLong()
                                override fun getView(p: Int, cv: View?, parent: android.view.ViewGroup): View {
                                    val row = (cv as? LinearLayout) ?: LinearLayout(this@ReaderActivity).apply {
                                        orientation = LinearLayout.HORIZONTAL
                                        gravity = Gravity.CENTER_VERTICAL
                                        setPadding(dp(12), dp(10), dp(6), dp(10))
                                        addView(TextView(context).apply {
                                            textSize = 15f
                                            SahlUi.applyFont(this, bold = true)
                                        }, LinearLayout.LayoutParams(0, -2, 1f))
                                        addView(ImageView(context).apply {
                                            setImageResource(R.drawable.ic_close)
                                            setColorFilter(pal.sub)
                                            contentDescription = getString(R.string.delete)
                                            setPadding(dp(8), dp(8), dp(8), dp(8))
                                            isFocusable = false
                                        }, LinearLayout.LayoutParams(dp(36), dp(36)))
                                    }
                                    val bm = list[p]
                                    (row.getChildAt(0) as TextView).apply {
                                        setTextColor(pal.text)
                                        text = getString(R.string.page_of, bm.page + 1, d.pageCount)
                                    }
                                    (row.getChildAt(1) as ImageView).setOnClickListener {
                                        Library.removeBookmark(this@ReaderActivity, key, bm.page)
                                        updateBookmarkIcon(pdfView.page)
                                        renderTab(2)
                                    }
                                    return row
                                }
                            }
                            setOnItemClickListener { _, _, p, _ ->
                                dlgRef?.dismiss()
                                jumpToPage(list[p].page)
                            }
                        }
                        bodyHolder.addView(lv, FrameLayout.LayoutParams(-1, -1))
                    }
                }
                3 -> {
                    data class NoteRow(val page: Int, val label: String, val embedded: EmbeddedAnnotation? = null, val sahl: Library.AnnotationEntry? = null)
                    val sahlAnns = Library.annotations(this, key)
                    val items = ArrayList<NoteRow>()
                    for (a in sahlAnns) {
                        val pStr = getString(R.string.page_short, a.page + 1, d.pageCount)
                        val body = (if (a.note.isNotBlank()) NoteFormat.decode(a.note).toString() else a.text).replace('\n', ' ').take(70)
                        items += NoteRow(a.page, "$pStr  ·  $body", sahl = a)
                    }
                    for (ea in embeddedAnnotations) {
                        val pStr = getString(R.string.page_short, ea.page + 1, d.pageCount)
                        val body = ea.contents.ifBlank { ea.snippet }.ifBlank { ea.subtype }.replace('\n', ' ').take(70)
                        items += NoteRow(ea.page, "$pStr  ·  $body", embedded = ea)
                    }
                    if (items.isEmpty()) {
                        bodyHolder.addView(TextView(this).apply {
                            text = getString(R.string.no_notes)
                            textSize = 14.5f
                            setTextColor(pal.sub)
                            SahlUi.applyFont(this)
                            gravity = Gravity.CENTER
                            setPadding(dp(16), dp(28), dp(16), dp(28))
                        }, FrameLayout.LayoutParams(-1, -1))
                    } else {
                        items.sortBy { it.page }
                        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                        col.addView(SahlUi.pillButton(this, getString(R.string.export_notes), pal.accentSoft, pal.accent) {
                            exportAllNotes(sahlAnns, embeddedAnnotations)
                        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
                        val lv = android.widget.ListView(this).apply {
                            divider = null
                            adapter = object : android.widget.BaseAdapter() {
                                override fun getCount() = items.size
                                override fun getItem(p: Int) = items[p]
                                override fun getItemId(p: Int) = p.toLong()
                                override fun getView(p: Int, cv: View?, parent: android.view.ViewGroup): View {
                                    val tv = (cv as? TextView) ?: TextView(this@ReaderActivity).apply {
                                        textSize = 14f
                                        SahlUi.applyFont(this)
                                        setPadding(dp(12), dp(10), dp(12), dp(10))
                                    }
                                    tv.setTextColor(pal.text)
                                    tv.text = items[p].label
                                    return tv
                                }
                            }
                            setOnItemClickListener { _, _, p, _ ->
                                val item = items[p]
                                dlgRef?.dismiss()
                                jumpToPage(item.page)
                                item.embedded?.let { onEmbeddedAnnotationTap(it) }
                                item.sahl?.let { onAnnotationTap(it) }
                            }
                        }
                        col.addView(lv, LinearLayout.LayoutParams(-1, 0, 1f))
                        bodyHolder.addView(col, FrameLayout.LayoutParams(-1, -1))
                    }
                }
            }
        }

        for (i in tabLabels.indices) {
            val tv = TextView(this).apply {
                text = getString(tabLabels[i])
                textSize = 12.5f
                gravity = Gravity.CENTER
                isSingleLine = true
                setPadding(dp(8), dp(8), dp(8), dp(8))
                setOnClickListener { renderTab(i) }
            }
            tabViews += tv
            tabBar.addView(tv, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (i < tabLabels.lastIndex) marginEnd = dp(5)
            })
        }
        rootBox.addView(tabBar)
        rootBox.addView(bodyHolder, LinearLayout.LayoutParams(-1, 0, 1f))

        renderTab(activeTab)
        dlgRef = SahlUi.sahlBottomSheet(
            activity = this,
            title = getString(R.string.navigator_title),
            content = rootBox,
            wrapInScroll = false,
            maxHeightFraction = 0.64f,
        )
    }

    private fun exportAllNotes(sahlAnns: List<Library.AnnotationEntry>, embedded: List<EmbeddedAnnotation>) {
        val exportItems = ArrayList<NotesExporter.Item>()
        for (a in sahlAnns) {
            val notePlain = if (a.note.isNotBlank()) NoteFormat.decode(a.note).toString().trim() else ""
            exportItems += NotesExporter.Item(a.page, a.text, notePlain)
        }
        for (ea in embedded) {
            exportItems += NotesExporter.Item(ea.page, ea.snippet, ea.contents, ea.author)
        }
        val text = NotesExporter.format(
            docTitle = name,
            pageLabel = { p -> getString(R.string.page_of, p + 1, pdfView.pageCount) },
            items = exportItems,
        )
        if (text.isBlank()) {
            Toast.makeText(this, R.string.no_notes, Toast.LENGTH_SHORT).show()
            return
        }
        copyText(text)
        startSafely(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, name.removeSuffix(".pdf").removeSuffix(".PDF"))
                    .putExtra(Intent.EXTRA_TEXT, text),
                getString(R.string.export_notes),
            ),
        )
    }

    private fun toggleNight() {
        val labels = listOf(
            getString(R.string.theme_light),
            getString(R.string.theme_night),
            getString(R.string.theme_sepia),
            getString(R.string.theme_emerald),
        )
        val cur = pdfView.readingTheme.ordinal
        SahlUi.sahlChoiceSheet(
            activity = this,
            title = getString(R.string.reading_theme),
            selectedIndex = cur,
            items = labels.mapIndexed { which, lbl ->
                SahlUi.SheetItem(lbl) { applyReadingTheme(PdfView.ReadingTheme.entries[which]) }
            },
        )
    }

    private fun askPage() {
        val n = pdfView.pageCount
        if (n == 0) return
        val input = SahlUi.styledInput(
            this,
            getString(R.string.page_number_hint, n),
            InputType.TYPE_CLASS_NUMBER,
        )
        SahlUi.sahlDialog(
            activity = this,
            title = getString(R.string.go_to_page),
            content = input,
            positiveText = getString(android.R.string.ok),
            onPositive = {
                val p = input.text.toString().toIntOrNull() ?: return@sahlDialog
                jumpToPage((p - 1).coerceIn(0, n - 1))
            },
            negativeText = getString(android.R.string.cancel),
        )
    }

    private fun chooseFlowMode() {
        val labels = listOf(getString(R.string.mode_vertical), getString(R.string.mode_ltr), getString(R.string.mode_rtl))
        val cur = prefs.getInt(SettingsActivity.FLOW_MODE, 0).coerceIn(0, 2)
        SahlUi.sahlChoiceSheet(
            activity = this,
            title = getString(R.string.reading_mode),
            selectedIndex = cur,
            items = labels.mapIndexed { which, lbl ->
                SahlUi.SheetItem(lbl) {
                    prefs.edit().putInt(SettingsActivity.FLOW_MODE, which).apply()
                    pdfView.flowMode = FlowMode.entries[which]
                }
            },
        )
    }

    private fun chooseFitMode() {
        val labels = listOf(getString(R.string.fit_width), getString(R.string.fit_page))
        val cur = prefs.getInt(SettingsActivity.FIT_MODE, 0).coerceIn(0, 1)
        SahlUi.sahlChoiceSheet(
            activity = this,
            title = getString(R.string.fit_mode),
            selectedIndex = cur,
            items = labels.mapIndexed { which, lbl ->
                SahlUi.SheetItem(lbl) {
                    prefs.edit().putInt(SettingsActivity.FIT_MODE, which).apply()
                    pdfView.fitMode = FitMode.entries[which]
                }
            },
        )
    }

    private fun toggleTwoPage() {
        val next = !pdfView.twoPage
        if (next && pdfView.flowMode == FlowMode.VERTICAL) {
            prefs.edit().putInt(SettingsActivity.FLOW_MODE, FlowMode.HORIZONTAL_LTR.ordinal).apply()
            pdfView.flowMode = FlowMode.HORIZONTAL_LTR
        }
        prefs.edit().putBoolean(SettingsActivity.TWO_PAGE, next).apply()
        pdfView.twoPage = next
    }

    private fun showMenu(@Suppress("UNUSED_PARAMETER") anchor: View) {
        val items = ArrayList<SahlUi.SheetItem>()
        fun addRow(labelRes: Int, checked: Boolean? = null, action: () -> Unit) {
            items += SahlUi.SheetItem(getString(labelRes), checked = checked, onClick = action)
        }

        addRow(R.string.go_to_page) { askPage() }
        addRow(R.string.bookmarks) { showBookmarks() }
        addRow(R.string.notes_title) { showAnnotations() }
        addRow(R.string.reading_mode) { chooseFlowMode() }
        addRow(R.string.fit_mode) { chooseFitMode() }
        addRow(R.string.two_page, checked = pdfView.twoPage) { toggleTwoPage() }
        addRow(R.string.crop_margins, checked = pdfView.cropMargins) {
            val next = !pdfView.cropMargins
            prefs.edit().putBoolean(SettingsActivity.CROP_MARGINS, next).apply()
            pdfView.cropMargins = next
        }
        addRow(R.string.doc_info) { showInfo() }
        addRow(R.string.reading_theme) { toggleNight() }
        addRow(R.string.reflow_mode) { openReflowMode() }
        addRow(R.string.auto_scroll, checked = autoScrollActive) { toggleAutoScroll() }
        addRow(R.string.read_aloud) { startReadAloud() }
        addRow(R.string.signature_pad) { showSignaturePicker() }
        addRow(R.string.save_annotated) { withFormEditsFlushed { startExportAnnotated() } }
        addRow(R.string.organize_pages) {
            withFormEditsFlushed {
                startSafely(Intent(this, OrganizePagesActivity::class.java)
                    .setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(OrganizePagesActivity.EXTRA_NAME, name)
                    .putExtra(OrganizePagesActivity.EXTRA_PASSWORD, docPassword))
            }
        }
        addRow(R.string.protect_pdf) { withFormEditsFlushed { startProtectPdf() } }
        addRow(R.string.unlock_pdf) { withFormEditsFlushed { startUnlockPdf() } }
        if (uri.scheme == "content") {
            addRow(R.string.share) {
                withFormEditsFlushed {
                    startSafely(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/pdf")
                        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), getString(R.string.share)))
                }
            }
            addRow(R.string.open_with) {
                withFormEditsFlushed {
                    startSafely(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), getString(R.string.open_with)))
                }
            }
        }
        addRow(R.string.settings_title) { startActivity(Intent(this, SettingsActivity::class.java)) }

        SahlUi.sahlChoiceSheet(
            activity = this,
            title = getString(R.string.tv_menu),
            items = items,
        )
    }

    private fun startExportAnnotated() {
        val opts = listOf(
            getString(R.string.save_annotated_embedded),
            getString(R.string.save_annotated_flattened),
        )
        SahlUi.sahlChoiceSheet(
            activity = this,
            title = getString(R.string.save_annotated),
            items = opts.mapIndexed { which, lbl ->
                SahlUi.SheetItem(lbl) {
                    val base = name.removeSuffix(".pdf").removeSuffix(".PDF")
                    val suffix = if (which == 0) "-annotated-editable.pdf" else "-annotated.pdf"
                    val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/pdf")
                        .putExtra(Intent.EXTRA_TITLE, "$base$suffix")
                    try { startActivityForResult(i, if (which == 0) 46 else 44) } catch (_: Exception) {
                        Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 45 && pendingFormSaveAs) {
            handleFormSaveAsResult(resultCode, data)
            return
        }
        if (resultCode != RESULT_OK) return
        val outUri = data?.data ?: return
        if (requestCode == 45) {
            val edit = pendingEmbeddedEdit ?: return
            pendingEmbeddedEdit = null
            progress.visibility = View.VISIBLE
            Toast.makeText(this, R.string.saving_pdf, Toast.LENGTH_SHORT).show()
            Thread {
                val ok = try {
                    contentResolver.openOutputStream(outUri)?.use { os -> edit(os) } ?: false
                } catch (_: Throwable) { false }
                if (!ok) runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, outUri) }
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    progress.visibility = View.GONE
                    if (ok) {
                        Toast.makeText(this, R.string.saved_pdf, Toast.LENGTH_SHORT).show()
                        uri = outUri
                        reopenAtCurrentPage()
                    } else {
                        Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
            return
        }
        if (requestCode == 46) {
            val anns = Library.annotations(this, key)
            val inks = Library.inks(this, key)
            val shapes = Library.shapes(this, key)
            val sigs = Library.signatures(this, key)
            progress.visibility = View.VISIBLE
            Toast.makeText(this, R.string.saving_pdf, Toast.LENGTH_SHORT).show()
            Thread {
                val ok = try {
                    contentResolver.openOutputStream(outUri)?.use { os ->
                        EmbeddedAnnotations.saveAnnotations(this, uri, docPassword, anns, inks, shapes, sigs, os)
                    } ?: false
                } catch (_: Throwable) { false }
                if (!ok) runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, outUri) }
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    progress.visibility = View.GONE
                    Toast.makeText(this, if (ok) R.string.saved_pdf else R.string.cannot_open, Toast.LENGTH_SHORT).show()
                }
            }.start()
            return
        }
        if (requestCode == 47 || requestCode == 48) {
            val pwd = pendingProtectPassword
            pendingProtectPassword = null
            progress.visibility = View.VISIBLE
            Toast.makeText(this, R.string.saving_pdf, Toast.LENGTH_SHORT).show()
            Thread {
                val ok = try {
                    contentResolver.openOutputStream(outUri)?.use { os ->
                        if (requestCode == 47 && pwd != null) {
                            PdfTools.encryptPdf(this, uri, docPassword, pwd, os)
                        } else {
                            PdfTools.decryptPdf(this, uri, docPassword, os)
                        }
                    } ?: error("Cannot write")
                    true
                } catch (_: Throwable) { false }
                if (!ok) runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, outUri) }
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    progress.visibility = View.GONE
                    Toast.makeText(this, if (ok) R.string.saved_pdf else R.string.cannot_open, Toast.LENGTH_SHORT).show()
                }
            }.start()
            return
        }
        if (requestCode != 44) return
        val d = doc ?: return
        val anns = Library.annotations(this, key)
        val inks = Library.inks(this, key)
        val shapes = Library.shapes(this, key)
        val sigs = Library.signatures(this, key)
        Toast.makeText(this, R.string.saving_pdf, Toast.LENGTH_SHORT).show()
        progress.visibility = View.VISIBLE
        renderer.call({
            try {
                contentResolver.openOutputStream(outUri)?.use { os ->
                    PdfExporter.export(d, anns, inks, shapes, os, sigs)
                } ?: error("Cannot write")
            } catch (t: Throwable) {
                runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, outUri) }
                throw t
            }
        }) { r ->
            progress.visibility = View.GONE
            r.onSuccess { Toast.makeText(this, R.string.saved_pdf, Toast.LENGTH_SHORT).show() }
            r.onFailure { Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun showTvMenu() {
        val items = listOf(
            R.string.contents to { showContents() },
            R.string.go_to_page to { askPage() },
            R.string.bookmarks to { showBookmarks() },
            R.string.notes_title to { showAnnotations() },
            R.string.search to { openSearch() },
            R.string.one_or_two_pages to { toggleTwoPage() },
            R.string.reading_mode to { chooseFlowMode() },
            R.string.fit_mode to { chooseFitMode() },
            R.string.crop_margins to {
                val next = !pdfView.cropMargins
                prefs.edit().putBoolean(SettingsActivity.CROP_MARGINS, next).apply()
                pdfView.cropMargins = next
            },
            R.string.night_pages to { toggleNight() },
            R.string.toolbars to { setBars(!barsShown) },
            R.string.settings_title to { startActivity(Intent(this, SettingsActivity::class.java)) },
        )
        SahlUi.sahlChoiceSheet(
            activity = this,
            title = getString(R.string.tv_menu),
            items = items.map { (res, action) -> SahlUi.SheetItem(getString(res), onClick = action) },
        )
    }

    private fun copyText(text: String) {
        getSystemService(android.content.ClipboardManager::class.java)
            .setPrimaryClip(android.content.ClipData.newPlainText("pdf", text))
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
    }

    private fun copySelection() {
        val sel = pdfView.selection ?: return
        copyText(sel.text)
        pdfView.clearSelection()
    }

    private fun saveSelection(withNote: Boolean, color: Int = 0x66F5C84C, style: String = "highlight") {
        val sel = pdfView.selection ?: return
        if (!withNote) {
            val entry = Library.addAnnotation(this, key, sel.page, sel.rects, sel.text, "", color, style)
            history.record(AnnotationHistory.Action.AddAnnotation(entry))
            pdfView.setAnnotations(Library.annotations(this, key))
            refreshAnnotateUiCallback?.invoke()
            pdfView.clearSelection()
            return
        }
        showNoteEditor(R.string.add_note, sel.text, "") { note ->
            val entry = Library.addAnnotation(this, key, sel.page, sel.rects, sel.text, note, color, style)
            history.record(AnnotationHistory.Action.AddAnnotation(entry))
            pdfView.setAnnotations(Library.annotations(this, key))
            refreshAnnotateUiCallback?.invoke()
            pdfView.clearSelection()
        }
    }

    private fun showNoteEditor(titleRes: Int, quote: String, initialNote: String, onSave: (String) -> Unit) {
        val pal = Palette(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        if (quote.isNotBlank()) {
            val quoteBox = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = Ui.rounded(pal.surfaceAlt, dp(14).toFloat())
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            quoteBox.addView(View(this).apply {
                setBackgroundColor(pal.gold)
            }, LinearLayout.LayoutParams(dp(3), -1).apply { marginEnd = dp(10) })
            quoteBox.addView(TextView(this).apply {
                text = quote.take(220)
                textSize = 13f
                setTextColor(pal.sub)
                SahlUi.applyFont(this)
                maxLines = 3
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
            content.addView(quoteBox, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }

        var boldOn = false
        var italicOn = false
        var formatting = false
        var ready = false
        lateinit var bBtn: ImageView
        lateinit var iBtn: ImageView
        lateinit var bulletBtn: ImageView
        lateinit var checkBtn: ImageView
        lateinit var input: EditText

        fun styleFmtBtn(btn: ImageView, active: Boolean) {
            Ui.focusable(btn, if (active) pal.accent else pal.surfaceAlt, dp(12).toFloat(), pal.gold)
            btn.setColorFilter(if (active) pal.onAccent else pal.text)
        }

        fun currentLineStartsWith(prefix: String): Boolean {
            val edText = input.text ?: return false
            val pos = input.selectionStart.coerceAtLeast(0)
            val lineStart = edText.lastIndexOf('\n', (pos - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
            return edText.subSequence(lineStart, minOf(edText.length, lineStart + prefix.length)).toString() == prefix
        }

        fun updateFmtButtons() {
            if (!ready) return
            styleFmtBtn(bBtn, boldOn)
            styleFmtBtn(iBtn, italicOn)
            styleFmtBtn(bulletBtn, currentLineStartsWith("\u2022 "))
            styleFmtBtn(checkBtn, currentLineStartsWith("\u2610 ") || currentLineStartsWith("\u2611 "))
        }

        fun hasStyleAt(start: Int, end: Int, style: Int): Boolean {
            val edText = input.text ?: return false
            val a = minOf(start, end).coerceAtLeast(0)
            val b = maxOf(start, end).coerceAtLeast(a)
            if (a < b) {
                return edText.getSpans(a, b, StyleSpan::class.java).any { it.style == style }
            }
            if (a > 0) {
                return edText.getSpans(a - 1, a, StyleSpan::class.java).any { it.style == style }
            }
            return false
        }

        input = object : EditText(this) {
            override fun onSelectionChanged(selStart: Int, selEnd: Int) {
                super.onSelectionChanged(selStart, selEnd)
                if (!ready) return
                boldOn = hasStyleAt(selStart, selEnd, Typeface.BOLD)
                italicOn = hasStyleAt(selStart, selEnd, Typeface.ITALIC)
                updateFmtButtons()
            }
        }.apply {
            setText(NoteFormat.decode(initialNote))
            hint = getString(R.string.note_hint)
            setTextColor(pal.text)
            setHintTextColor(pal.sub)
            textSize = 15f
            SahlUi.applyFont(this)
            gravity = Gravity.TOP or Gravity.START
            minLines = 5
            maxLines = 10
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = false
            background = Ui.rounded(pal.surfaceAlt, dp(16).toFloat(), dp(1), pal.divider)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (formatting || count <= 0 || s !is Spannable) return
                    formatting = true
                    val end = start + count
                    for ((on, st) in listOf(boldOn to Typeface.BOLD, italicOn to Typeface.ITALIC)) {
                        val existing = s.getSpans(start, end, StyleSpan::class.java).filter { it.style == st }
                        if (on) {
                            if (existing.isEmpty()) s.setSpan(StyleSpan(st), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                        } else {
                            for (sp in existing) {
                                val ss = s.getSpanStart(sp)
                                val se = s.getSpanEnd(sp)
                                s.removeSpan(sp)
                                if (ss < start) s.setSpan(StyleSpan(st), ss, start, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                                if (se > end) s.setSpan(StyleSpan(st), end, se, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                        }
                    }
                    formatting = false
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }

        val fmtBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        fun fmtIconBtn(res: Int, descRes: Int, click: () -> Unit) = SahlUi.iconButton(
            this,
            res,
            getString(descRes),
            pal.text,
            pal.surfaceAlt,
            sizeDp = 38,
            iconPaddingDp = 8,
            radiusDp = 12,
        ) { click() }
        bBtn = fmtIconBtn(R.drawable.ic_format_bold, R.string.format_bold) {
            if (input.selectionStart != input.selectionEnd) {
                NoteFormat.toggleStyle(input, Typeface.BOLD)
                boldOn = hasStyleAt(input.selectionStart, input.selectionEnd, Typeface.BOLD)
            } else {
                boldOn = !boldOn
            }
            updateFmtButtons()
        }
        iBtn = fmtIconBtn(R.drawable.ic_format_italic, R.string.format_italic) {
            if (input.selectionStart != input.selectionEnd) {
                NoteFormat.toggleStyle(input, Typeface.ITALIC)
                italicOn = hasStyleAt(input.selectionStart, input.selectionEnd, Typeface.ITALIC)
            } else {
                italicOn = !italicOn
            }
            updateFmtButtons()
        }
        bulletBtn = fmtIconBtn(R.drawable.ic_format_bullet, R.string.format_bullet) {
            NoteFormat.toggleLinePrefix(input, "\u2022 ")
            updateFmtButtons()
        }
        checkBtn = fmtIconBtn(R.drawable.ic_format_checklist, R.string.format_checklist) {
            NoteFormat.toggleLinePrefix(input, "\u2610 ")
            updateFmtButtons()
        }
        fmtBar.addView(bBtn, LinearLayout.LayoutParams(dp(40), dp(36)).apply { marginEnd = dp(6) })
        fmtBar.addView(iBtn, LinearLayout.LayoutParams(dp(40), dp(36)).apply { marginEnd = dp(6) })
        fmtBar.addView(bulletBtn, LinearLayout.LayoutParams(dp(40), dp(36)).apply { marginEnd = dp(6) })
        fmtBar.addView(checkBtn, LinearLayout.LayoutParams(dp(40), dp(36)))
        ready = true
        updateFmtButtons()
        content.addView(fmtBar)
        content.addView(input, LinearLayout.LayoutParams(-1, -2))

        SahlUi.sahlDialog(
            activity = this,
            title = getString(titleRes),
            content = content,
            positiveText = getString(android.R.string.ok),
            onPositive = { onSave(NoteFormat.encode(input.text)) },
            negativeText = getString(android.R.string.cancel),
        )
        input.requestFocus()
    }

    override fun onEmbeddedAnnotationTap(entry: EmbeddedAnnotation) {
        val pal = Palette(this)
        val titleParts = ArrayList<String>()
        titleParts += getString(R.string.note)
        titleParts += getString(R.string.page_short, entry.page + 1, pdfView.pageCount)
        if (entry.author.isNotBlank()) titleParts += entry.author

        val displayBody = entry.contents.ifBlank { entry.snippet }.ifBlank { entry.subtype }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        content.addView(TextView(this).apply {
            text = displayBody
            textSize = 16f
            setTextColor(pal.text)
            SahlUi.applyFont(this)
            setTextIsSelectable(true)
            setLineSpacing(dp(4).toFloat(), 1f)
            background = Ui.rounded(pal.surfaceAlt, dp(16).toFloat(), dp(1), pal.divider)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        var dlgRef: android.app.Dialog? = null
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val copyText = entry.contents.ifBlank { entry.snippet }
        if (copyText.isNotBlank()) {
            actions.addView(SahlUi.pillButton(this, getString(R.string.copy), pal.surfaceAlt, pal.text) {
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Note", copyText))
                Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
        actions.addView(SahlUi.pillButton(this, getString(R.string.edit_note), pal.surfaceAlt, pal.text) {
            dlgRef?.dismiss()
            showNoteEditor(R.string.edit_note, "", entry.contents) { html ->
                val plain = NoteFormat.decode(html).toString().trim()
                withFormEditsFlushed {
                    applyEmbeddedEdit { os ->
                        EmbeddedAnnotations.updateContents(this, uri, docPassword, entry.page, entry.indexOnPage, plain, os)
                    }
                }
            }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        actions.addView(SahlUi.pillButton(this, getString(R.string.delete), pal.danger, pal.onAccent) {
            dlgRef?.dismiss()
            withFormEditsFlushed {
                applyEmbeddedEdit { os ->
                    EmbeddedAnnotations.deleteAnnotation(this, uri, docPassword, entry.page, entry.indexOnPage, os)
                }
            }
        })
        content.addView(actions)

        dlgRef = SahlUi.sahlDialog(
            activity = this,
            title = titleParts.joinToString(" · "),
            content = content,
            positiveText = getString(android.R.string.ok),
        )
    }

    private fun isReadablePdfFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || !file.canRead() || file.length() < 5L) return false
        return try {
            file.inputStream().use { ins ->
                val hdr = ByteArray(5)
                val n = ins.read(hdr)
                n >= 5 &&
                    hdr[0] == '%'.code.toByte() &&
                    hdr[1] == 'P'.code.toByte() &&
                    hdr[2] == 'D'.code.toByte() &&
                    hdr[3] == 'F'.code.toByte() &&
                    hdr[4] == '-'.code.toByte()
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Safely overwrites [targetUri] from [tmp] by verifying [tmp] is a readable non-empty PDF,
     * backing up the original [targetUri] first when readable, and attempting to restore from
     * the backup if writing fails mid-stream.
     */
    private fun safeOverwriteUri(appCtx: android.content.Context, targetUri: Uri, tmp: File): Boolean {
        if (!isReadablePdfFile(tmp)) return false
        val expectedLen = tmp.length()
        val backup = File(appCtx.cacheDir, "bak_${System.nanoTime()}.pdf")
        val hasBackup = try {
            appCtx.contentResolver.openInputStream(targetUri)?.use { ins ->
                FileOutputStream(backup).use { bos -> ins.copyTo(bos) }
            } != null && backup.exists() && backup.length() > 0L
        } catch (_: Throwable) {
            false
        }
        var openedOut = false
        var wroteOk = false
        var restoredOk = false
        try {
            val os = appCtx.contentResolver.openOutputStream(targetUri, "wt") ?: return false
            openedOut = true
            os.use { out ->
                tmp.inputStream().use { ins ->
                    val copied = ins.copyTo(out)
                    out.flush()
                    if (copied != expectedLen) error("Short write: $copied != $expectedLen")
                }
            }
            wroteOk = true
            return true
        } catch (_: Throwable) {
            if (openedOut && hasBackup) {
                restoredOk = try {
                    val bakLen = backup.length()
                    appCtx.contentResolver.openOutputStream(targetUri, "wt")?.use { out ->
                        backup.inputStream().use { ins ->
                            val copied = ins.copyTo(out)
                            out.flush()
                            copied == bakLen
                        }
                    } == true
                } catch (_: Throwable) {
                    false
                }
            }
            return false
        } finally {
            if (wroteOk || !openedOut || restoredOk || !hasBackup) {
                runCatching { backup.delete() }
            }
        }
    }

    private fun applyEmbeddedEdit(edit: (java.io.OutputStream) -> Boolean) {
        progress.visibility = View.VISIBLE
        val appCtx = applicationContext
        val targetUri = uri
        val pwd = docPassword
        val tmp = File(appCtx.cacheDir, "edit_${System.nanoTime()}.pdf")
        Thread {
            val wroteTmp = try {
                FileOutputStream(tmp).use { os -> edit(os) } && isReadablePdfFile(tmp)
            } catch (_: Throwable) { false }
            if (!wroteTmp) {
                tmp.delete()
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    progress.visibility = View.GONE
                    Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
                }
                return@Thread
            }
            val posted = renderer.callOrDrop(
                block = {
                    renderer.clearWaiting()
                    val old = bgDoc
                    bgDoc = null
                    old?.close()
                    val wroteInPlace = safeOverwriteUri(appCtx, targetUri, tmp)
                    tmp.delete()
                    val reopened = if (renderer.quit) null else runCatching {
                        PdfDoc.open(appCtx, targetUri, pwd).also { bgDoc = it }
                    }.getOrNull()
                    wroteInPlace to reopened
                },
                onDropped = {
                    tmp.delete()
                },
            ) { r ->
                if (isFinishing) return@callOrDrop
                progress.visibility = View.GONE
                val pair = r.getOrNull()
                val wroteInPlace = pair?.first == true
                val reopened = pair?.second
                if (reopened != null) {
                    doc = reopened
                    val updatedSize = Library.describe(this, uri).second
                    if (updatedSize > 0L) {
                        size = updatedSize
                        Library.updateBookMeta(this, key, newSize = updatedSize)
                    }
                    val p = pdfView.page.coerceIn(0, reopened.pageCount - 1)
                    seek.max = reopened.pageCount - 1
                    pdfView.setDocument(reopened, p)
                    reloadEmbeddedAnnotations()
                    updateLabel(p)
                }
                if (wroteInPlace) {
                    Toast.makeText(this, R.string.saved_pdf, Toast.LENGTH_SHORT).show()
                    if (reopened == null) reopenAtCurrentPage()
                } else {
                    // Original URI is read-only; ask user where to save updated copy
                    pendingEmbeddedEdit = edit
                    val base = name.removeSuffix(".pdf").removeSuffix(".PDF")
                    val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/pdf")
                        .putExtra(Intent.EXTRA_TITLE, "$base-edited.pdf")
                    try { startActivityForResult(i, 45) } catch (_: Exception) {
                        Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            if (!posted) {
                tmp.delete()
            }
        }.start()
    }

    private fun reopenAtCurrentPage() {
        val curPage = pdfView.page
        doc = null
        progress.visibility = View.VISIBLE
        renderer.clearWaiting()
        renderer.call({
            val old = bgDoc
            bgDoc = null
            old?.close()
            PdfDoc.open(this, uri, docPassword).also { bgDoc = it }
        }) { r ->
            progress.visibility = View.GONE
            r.onSuccess { d ->
                doc = d
                val updatedSize = Library.describe(this, uri).second
                if (updatedSize > 0L) {
                    size = updatedSize
                    Library.updateBookMeta(this, key, newSize = updatedSize)
                }
                val p = curPage.coerceIn(0, d.pageCount - 1)
                seek.max = d.pageCount - 1
                pdfView.setDocument(d, p)
                reloadEmbeddedAnnotations()
                updateLabel(p)
            }
            r.onFailure { Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun startSafely(i: Intent) {
        try { startActivity(i) } catch (_: Exception) { Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show() }
    }

    private fun showInfo() {
        val d = doc ?: return
        renderer.call({ d.title() }) { r ->
            val lines = buildList {
                r.getOrNull()?.let { add(getString(R.string.info_title) + ": " + it) }
                add(getString(R.string.info_file) + ": " + name)
                add(getString(R.string.info_pages) + ": " + d.pageCount)
                val bytes = this@ReaderActivity.size
                if (bytes > 0) add(getString(R.string.info_size) + ": " + Formatter.formatShortFileSize(this@ReaderActivity, bytes))
            }
            SahlUi.sahlDialog(
                activity = this,
                title = getString(R.string.doc_info),
                message = lines.joinToString("\n"),
                positiveText = getString(android.R.string.ok),
            )
        }
    }

    // ---- PdfView.Listener --------------------------------------------------------------

    override fun onPageChanged(page: Int, count: Int) {
        updateLabel(page)
        if (!seekTracking()) seek.progress = page
        if (!barsShown) {
            pagePill.removeCallbacks(hidePill)
            pagePill.animate().cancel()
            pagePill.alpha = 1f
            pagePill.postDelayed(hidePill, 1200)
        }
    }

    private fun seekTracking() = seek.isTracking

    override fun onTap() {
        if (chromeState.onDocumentTap(searchOpen)) {
            applyBarsVisibility(chromeState.visible)
        }
    }

    override fun onLinkTap(link: PageLink) {
        if (link.destPage != null) {
            jumpToPage(link.destPage)
        } else if (link.uri != null) {
            SahlUi.sahlDialog(
                activity = this,
                title = getString(R.string.open_link),
                message = link.uri,
                positiveText = getString(R.string.open),
                onPositive = { startSafely(Intent(Intent.ACTION_VIEW, Uri.parse(link.uri))) },
                negativeText = getString(android.R.string.cancel),
            )
        }
    }

    override fun onSelectionChanged(selection: TextSelection?) {
        selectionBar.visibility = if (selection != null) View.VISIBLE else View.GONE
    }

    override fun onHighlightDragged(page: Int, text: String, rects: List<NormRect>) {
        val entry = Library.addAnnotation(this, key, page, rects, text, "", pdfView.penColor, "highlight")
        history.record(AnnotationHistory.Action.AddAnnotation(entry))
        pdfView.setAnnotations(Library.annotations(this, key))
        refreshAnnotateUiCallback?.invoke()
        onAnnotationTap(entry)
    }

    override fun onZoomChanged(zoom: Float) {
        if (!::zoomPill.isInitialized) return
        zoomPill.removeCallbacks(hideZoomPill)
        if (zoom > 1.05f) {
            zoomPill.text = "${(zoom * 100f).toInt()}%"
            zoomPill.visibility = View.VISIBLE
            zoomPill.animate().cancel()
            zoomPill.alpha = 1f
            zoomPill.postDelayed(hideZoomPill, 1800)
        } else {
            zoomPill.animate().cancel()
            zoomPill.alpha = 0f
            zoomPill.visibility = View.GONE
        }
    }

    override fun onUserScrollInteract() {
        if (autoScrollActive && !autoScrollPaused) {
            autoScrollPaused = true
            updateAutoScrollUi()
        }
    }

    private fun showScrubberPreview(pageIdx: Int) {
        val d = doc ?: return
        val p = pageIdx.coerceIn(0, d.pageCount - 1)
        val pct = ((p + 1) * 100 / d.pageCount).coerceIn(0, 100)
        scrubberText.text = "${p + 1} / ${d.pageCount} · $pct%"
        scrubberPreview.visibility = View.VISIBLE
        val cached = navThumbCache.get(p)
        if (cached != null) {
            scrubberThumb.setImageBitmap(cached)
            return
        }
        val gen = ++scrubberThumbGen
        val wPx = dp(120)
        renderer.call({ d.renderThumb(p, wPx) }) { res ->
            val bmp = res.getOrNull() ?: return@call
            navThumbCache.put(p, bmp)
            if (gen == scrubberThumbGen && scrubberPreview.visibility == View.VISIBLE) {
                scrubberThumb.setImageBitmap(bmp)
            }
        }
    }

    private fun hideScrubberPreview() {
        scrubberThumbGen++
        scrubberPreview.visibility = View.GONE
    }

    private fun buildAutoScrollBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.rounded(Color.parseColor("#EB0F1715"), dp(22).toFloat(), dp(1), Color.parseColor("#33FFFFFF"))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = View.GONE
        }
        bar.addView(barIcon(R.drawable.ic_remove, R.string.auto_scroll_slower) {
            autoScrollSpeedDpPerSec = (autoScrollSpeedDpPerSec - 14f).coerceAtLeast(14f)
            updateAutoScrollUi()
        })
        autoScrollPlayBtn = barIcon(R.drawable.ic_pause, R.string.tts_pause) {
            autoScrollPaused = !autoScrollPaused
            updateAutoScrollUi()
            if (!autoScrollPaused) {
                autoScrollLastNs = 0L
                pdfView.postOnAnimation(autoScrollFrame)
            }
        }
        bar.addView(autoScrollPlayBtn)
        bar.addView(barIcon(R.drawable.ic_add, R.string.auto_scroll_faster) {
            autoScrollSpeedDpPerSec = (autoScrollSpeedDpPerSec + 14f).coerceAtMost(180f)
            updateAutoScrollUi()
        })
        autoScrollSpeedLabel = TextView(this).apply {
            setTextColor(Color.parseColor("#E2C25B"))
            textSize = 12.5f
            SahlUi.applyFont(this, bold = true)
            setPadding(dp(8), 0, dp(8), 0)
        }
        bar.addView(autoScrollSpeedLabel)
        bar.addView(icon(R.drawable.ic_close, android.R.string.cancel) { stopAutoScroll() })
        return bar
    }

    private fun updateAutoScrollUi() {
        if (!::autoScrollPlayBtn.isInitialized) return
        autoScrollPlayBtn.setImageResource(if (autoScrollPaused) R.drawable.ic_play else R.drawable.ic_pause)
        autoScrollPlayBtn.contentDescription = getString(if (autoScrollPaused) R.string.tts_play else R.string.tts_pause)
        val mult = (autoScrollSpeedDpPerSec / 42f)
        autoScrollSpeedLabel.text = String.format(Locale.US, "%.1f×", mult)
    }

    private fun toggleAutoScroll() {
        if (autoScrollActive) {
            stopAutoScroll()
            return
        }
        if (pdfView.flowMode != FlowMode.VERTICAL) {
            pdfView.flowMode = FlowMode.VERTICAL
        }
        autoScrollActive = true
        autoScrollPaused = false
        autoScrollLastNs = 0L
        autoScrollBar.visibility = View.VISIBLE
        updateAutoScrollUi()
        setBars(false)
        pdfView.postOnAnimation(autoScrollFrame)
    }

    private fun stopAutoScroll() {
        autoScrollActive = false
        autoScrollPaused = false
        if (::pdfView.isInitialized) pdfView.removeCallbacks(autoScrollFrame)
        if (::autoScrollBar.isInitialized) autoScrollBar.visibility = View.GONE
    }

    override fun onAnnotationTap(entry: Library.AnnotationEntry) {
        val pal = Palette(this)
        var current = entry
        var dlgRef: android.app.Dialog? = null

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (entry.text.isNotBlank()) {
            content.addView(TextView(this).apply {
                text = entry.text
                textSize = 13.5f
                setTextColor(pal.sub)
                SahlUi.applyFont(this)
                maxLines = 3
                ellipsize = android.text.TextUtils.TruncateAt.END
                background = Ui.rounded(pal.surfaceAlt, dp(12).toFloat())
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        if (entry.note.isNotBlank()) {
            content.addView(TextView(this).apply {
                text = NoteFormat.decode(entry.note)
                textSize = 15f
                setTextColor(pal.text)
                SahlUi.applyFont(this)
                setPadding(dp(4), dp(2), dp(4), dp(10))
            })
        }

        val paletteColors = intArrayOf(
            0xFFFFF04D.toInt(), // Yellow
            0xFF5CE6FF.toInt(), // Cyan
            0xFF7BFF6B.toInt(), // Green
            0xFFFF85B3.toInt(), // Pink
            0xFFFFBE55.toInt(), // Orange
        )
        val dotViews = ArrayList<View>()
        val colorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(10))
        }
        fun refreshPalette() {
            for (i in dotViews.indices) {
                val c = paletteColors[i]
                val sel = (current.color or 0xFF000000.toInt()) == c
                dotViews[i].background = Ui.rounded(c, dp(14).toFloat(), if (sel) dp(2) else dp(1), if (sel) pal.text else pal.divider)
            }
        }
        for (c in paletteColors) {
            val dot = View(this).apply {
                setOnClickListener {
                    current = current.copy(color = c)
                    pdfView.setAnnotations(Library.updateAnnotationColor(this@ReaderActivity, key, current.id, c))
                    refreshPalette()
                }
            }
            dotViews += dot
            colorRow.addView(dot, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(10) })
        }
        refreshPalette()
        content.addView(colorRow)

        if (entry.style != "sticky") {
            val styles = listOf(
                "highlight" to R.string.highlight,
                "underline" to R.string.underline,
                "strikeout" to R.string.strikeout,
                "squiggly" to R.string.squiggly,
            )
            val styleViews = LinkedHashMap<String, TextView>()
            fun refreshStyles() {
                for ((st, tv) in styleViews) {
                    val on = current.style == st
                    Ui.focusable(tv, if (on) pal.accent else pal.surfaceAlt, dp(12).toFloat(), pal.gold)
                    tv.setTextColor(if (on) pal.onAccent else pal.text)
                }
            }
            val styleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, dp(12))
            }
            for ((st, res) in styles) {
                val tv = TextView(this).apply {
                    text = getString(res)
                    textSize = 12.5f
                    SahlUi.applyFont(this, bold = true)
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(7), dp(8), dp(7))
                    setOnClickListener {
                        current = current.copy(style = st)
                        pdfView.setAnnotations(Library.updateAnnotationStyle(this@ReaderActivity, key, current.id, st))
                        refreshStyles()
                    }
                }
                styleViews[st] = tv
                styleRow.addView(tv, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
            }
            refreshStyles()
            content.addView(styleRow)
        }

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        row.addView(SahlUi.pillButton(this, getString(R.string.delete), pal.danger, pal.onAccent) {
            history.record(AnnotationHistory.Action.RemoveAnnotation(current))
            Library.removeAnnotation(this, key, current.id)
            pdfView.setAnnotations(Library.annotations(this, key))
            refreshAnnotateUiCallback?.invoke()
            dlgRef?.dismiss()
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        if (entry.text.isNotBlank()) {
            row.addView(SahlUi.pillButton(this, getString(R.string.copy), pal.surfaceAlt, pal.text) {
                copyText(entry.text)
                dlgRef?.dismiss()
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
        row.addView(SahlUi.pillButton(this, getString(R.string.edit_note), pal.surfaceAlt, pal.text) {
            dlgRef?.dismiss()
            showNoteEditor(R.string.edit_note, current.text, current.note) { updated ->
                Library.updateAnnotationNote(this, key, current.id, updated)
                pdfView.setAnnotations(Library.annotations(this, key))
            }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        row.addView(SahlUi.pillButton(this, getString(android.R.string.ok), pal.accent, pal.onAccent) {
            dlgRef?.dismiss()
        })
        content.addView(row)

        dlgRef = SahlUi.sahlBottomSheet(
            activity = this,
            title = getString(R.string.page_of, entry.page + 1, pdfView.pageCount),
            content = content,
        )
    }

    // ---- Xodo-style annotate bar (Highlight, Pen, Marker, Shapes, Text, Sticky, Eraser, Colors)

    private fun buildAnnotateBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(2), dp(8), dp(6))
            visibility = View.GONE
        }
        val toolsScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val toolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val penColors = intArrayOf(
            0xFFFFF04D.toInt(), // Vivid Yellow
            0xFF5CE6FF.toInt(), // Bright Cyan
            0xFF7BFF6B.toInt(), // Bright Green
            0xFFFF85B3.toInt(), // Bright Pink
            0xFFE53935.toInt(), // Red
            0xFF111C18.toInt(), // Ink Black
        )
        val penWidths = listOf(
            0.0025f to R.string.stroke_thin,
            0.0045f to R.string.stroke_medium,
            0.0080f to R.string.stroke_thick,
        )
        pdfView.penColor = penColors[0]
        pdfView.penWidth = penWidths[1].first
        val colorDots = ArrayList<View>()
        val widthBtns = ArrayList<TextView>()
        val toolBtns = LinkedHashMap<PdfView.ToolMode, TextView>()
        lateinit var undoBtn: TextView
        lateinit var redoBtn: TextView

        fun refreshAnnotateUi() {
            for ((m, tv) in toolBtns) {
                val active = pdfView.toolMode == m
                tv.background = Ui.rounded(if (active) getColor(R.color.sahl_emerald) else Color.parseColor("#22FFFFFF"), dp(14).toFloat())
                tv.setTextColor(Color.WHITE)
            }
            for (i in colorDots.indices) {
                val c = penColors[i]
                val sel = pdfView.penColor == c
                colorDots[i].background = Ui.rounded(c, dp(11).toFloat(), if (sel) dp(2) else 0, Color.WHITE)
            }
            for (i in widthBtns.indices) {
                val sel = kotlin.math.abs(pdfView.penWidth - penWidths[i].first) < 0.0005f
                widthBtns[i].background = Ui.rounded(if (sel) getColor(R.color.sahl_gold) else Color.parseColor("#22FFFFFF"), dp(12).toFloat())
                widthBtns[i].setTextColor(if (sel) Color.parseColor("#111C18") else Color.WHITE)
            }
            undoBtn.alpha = if (history.canUndo) 1f else 0.35f
            undoBtn.isEnabled = history.canUndo
            redoBtn.alpha = if (history.canRedo) 1f else 0.35f
            redoBtn.isEnabled = history.canRedo
        }
        refreshAnnotateUiCallback = ::refreshAnnotateUi

        fun toolBtn(mode: PdfView.ToolMode, label: Int) = TextView(this).apply {
            text = getString(label)
            textSize = 12.5f
            SahlUi.applyFont(this, bold = true)
            setPadding(dp(11), dp(6), dp(11), dp(6))
            setOnClickListener {
                pdfView.toolMode = if (pdfView.toolMode == mode) PdfView.ToolMode.NONE else mode
                refreshAnnotateUi()
                when (pdfView.toolMode) {
                    PdfView.ToolMode.STICKY -> Toast.makeText(this@ReaderActivity, R.string.tap_to_place_note, Toast.LENGTH_SHORT).show()
                    PdfView.ToolMode.HIGHLIGHT -> Toast.makeText(this@ReaderActivity, R.string.drag_to_highlight, Toast.LENGTH_SHORT).show()
                    else -> Unit
                }
            }
            toolBtns[mode] = this
        }

        val lp = { LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) } }
        toolsRow.addView(toolBtn(PdfView.ToolMode.HIGHLIGHT, R.string.highlight), lp())
        toolsRow.addView(toolBtn(PdfView.ToolMode.PEN, R.string.pen), lp())
        toolsRow.addView(toolBtn(PdfView.ToolMode.MARKER, R.string.marker), lp())
        toolsRow.addView(toolBtn(PdfView.ToolMode.RECT, R.string.shape_rect), lp())
        toolsRow.addView(toolBtn(PdfView.ToolMode.CIRCLE, R.string.shape_circle), lp())
        toolsRow.addView(toolBtn(PdfView.ToolMode.ARROW, R.string.shape_arrow), lp())
        toolsRow.addView(toolBtn(PdfView.ToolMode.TEXT, R.string.free_text), lp())
        toolsRow.addView(toolBtn(PdfView.ToolMode.STICKY, R.string.sticky_note), lp())
        toolsRow.addView(TextView(this).apply {
            text = getString(R.string.sign_tool)
            textSize = 12.5f
            SahlUi.applyFont(this, bold = true)
            setTextColor(Color.WHITE)
            background = Ui.rounded(Color.parseColor("#22FFFFFF"), dp(14).toFloat())
            setPadding(dp(11), dp(6), dp(11), dp(6))
            setOnClickListener { showSignaturePicker() }
        }, lp())
        toolsRow.addView(toolBtn(PdfView.ToolMode.ERASER, R.string.eraser), lp())

        undoBtn = TextView(this).apply {
            text = getString(R.string.undo)
            textSize = 12.5f
            SahlUi.applyFont(this, bold = true)
            setTextColor(Color.WHITE)
            background = Ui.rounded(Color.parseColor("#22FFFFFF"), dp(14).toFloat())
            setPadding(dp(11), dp(6), dp(11), dp(6))
            setOnClickListener { performAnnotationUndo() }
        }
        toolsRow.addView(undoBtn, lp())

        redoBtn = TextView(this).apply {
            text = getString(R.string.redo)
            textSize = 12.5f
            SahlUi.applyFont(this, bold = true)
            setTextColor(Color.WHITE)
            background = Ui.rounded(Color.parseColor("#22FFFFFF"), dp(14).toFloat())
            setPadding(dp(11), dp(6), dp(11), dp(6))
            setOnClickListener { performAnnotationRedo() }
        }
        toolsRow.addView(redoBtn, lp())

        for ((wVal, lblRes) in penWidths) {
            val wb = TextView(this).apply {
                text = getString(lblRes)
                textSize = 11.5f
                SahlUi.applyFont(this, bold = true)
                setPadding(dp(9), dp(5), dp(9), dp(5))
                setOnClickListener {
                    pdfView.penWidth = wVal
                    refreshAnnotateUi()
                }
            }
            widthBtns += wb
            toolsRow.addView(wb, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(5) })
        }

        for (c in penColors) {
            val dot = View(this).apply {
                setOnClickListener {
                    pdfView.penColor = c
                    if (pdfView.toolMode == PdfView.ToolMode.NONE || pdfView.toolMode == PdfView.ToolMode.ERASER) {
                        pdfView.toolMode = PdfView.ToolMode.HIGHLIGHT
                    }
                    refreshAnnotateUi()
                }
            }
            colorDots += dot
            toolsRow.addView(dot, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(6) })
        }

        toolsRow.addView(TextView(this).apply {
            text = getString(R.string.done)
            textSize = 12.5f
            SahlUi.applyFont(this, bold = true)
            setTextColor(Color.parseColor("#E2C25B"))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { toggleAnnotateBar(forceClose = true) }
        })

        refreshAnnotateUi()
        toolsScroll.addView(toolsRow)
        bar.addView(toolsScroll)
        return bar
    }

    private fun toggleAnnotateBar(forceClose: Boolean = false) {
        val open = if (forceClose) false else annotateBar.visibility != View.VISIBLE
        if (open) {
            setBars(true)
            annotateBar.visibility = View.VISIBLE
            if (pdfView.toolMode == PdfView.ToolMode.NONE) pdfView.toolMode = PdfView.ToolMode.PEN
            refreshAnnotateUiCallback?.invoke()
        } else {
            annotateBar.visibility = View.GONE
            pdfView.toolMode = PdfView.ToolMode.NONE
            refreshAnnotateUiCallback?.invoke()
        }
    }

    private fun performAnnotationUndo() {
        val act = history.popUndo() ?: return
        when (act) {
            is AnnotationHistory.Action.AddAnnotation -> {
                Library.removeAnnotation(this, key, act.entry.id)
                pdfView.setAnnotations(Library.annotations(this, key))
            }
            is AnnotationHistory.Action.RemoveAnnotation -> {
                pdfView.setAnnotations(Library.restoreAnnotation(this, key, act.entry))
            }
            is AnnotationHistory.Action.AddInk -> {
                pdfView.setInks(Library.removeInk(this, key, act.stroke.id))
            }
            is AnnotationHistory.Action.RemoveInk -> {
                pdfView.setInks(Library.restoreInk(this, key, act.stroke))
            }
            is AnnotationHistory.Action.AddShape -> {
                pdfView.setShapes(Library.removeShape(this, key, act.shape.id))
            }
            is AnnotationHistory.Action.RemoveShape -> {
                pdfView.setShapes(Library.restoreShape(this, key, act.shape))
            }
            is AnnotationHistory.Action.AddSignature -> {
                pdfView.setSignatures(Library.removeSignature(this, key, act.sig.id))
            }
            is AnnotationHistory.Action.RemoveSignature -> {
                pdfView.setSignatures(Library.restoreSignature(this, key, act.sig))
            }
        }
        refreshAnnotateUiCallback?.invoke()
    }

    private fun performAnnotationRedo() {
        val act = history.popRedo() ?: return
        when (act) {
            is AnnotationHistory.Action.AddAnnotation -> {
                pdfView.setAnnotations(Library.restoreAnnotation(this, key, act.entry))
            }
            is AnnotationHistory.Action.RemoveAnnotation -> {
                Library.removeAnnotation(this, key, act.entry.id)
                pdfView.setAnnotations(Library.annotations(this, key))
            }
            is AnnotationHistory.Action.AddInk -> {
                pdfView.setInks(Library.restoreInk(this, key, act.stroke))
            }
            is AnnotationHistory.Action.RemoveInk -> {
                pdfView.setInks(Library.removeInk(this, key, act.stroke.id))
            }
            is AnnotationHistory.Action.AddShape -> {
                pdfView.setShapes(Library.restoreShape(this, key, act.shape))
            }
            is AnnotationHistory.Action.RemoveShape -> {
                pdfView.setShapes(Library.removeShape(this, key, act.shape.id))
            }
            is AnnotationHistory.Action.AddSignature -> {
                pdfView.setSignatures(Library.restoreSignature(this, key, act.sig))
            }
            is AnnotationHistory.Action.RemoveSignature -> {
                pdfView.setSignatures(Library.removeSignature(this, key, act.sig.id))
            }
        }
        refreshAnnotateUiCallback?.invoke()
    }

    override fun onInkAdded(page: Int, color: Int, width: Float, points: List<Float>) {
        val stroke = Library.addInk(this, key, page, color, width, points)
        history.record(AnnotationHistory.Action.AddInk(stroke))
        pdfView.setInks(Library.inks(this, key))
        refreshAnnotateUiCallback?.invoke()
    }

    override fun onInkErased(id: String) {
        val existing = Library.inks(this, key).firstOrNull { it.id == id }
        if (existing != null) history.record(AnnotationHistory.Action.RemoveInk(existing))
        pdfView.setInks(Library.removeInk(this, key, id))
        refreshAnnotateUiCallback?.invoke()
    }

    override fun onStickyTap(page: Int, nx: Float, ny: Float) {
        val rect = NormRect(nx, ny, (nx + 0.04f).coerceAtMost(1f), (ny + 0.04f).coerceAtMost(1f))
        showNoteEditor(R.string.sticky_note, "", "") { note ->
            if (note.isNotBlank()) {
                val entry = Library.addAnnotation(this, key, page, listOf(rect), getString(R.string.sticky_note), note, 0xFFF5C84C.toInt(), "sticky")
                history.record(AnnotationHistory.Action.AddAnnotation(entry))
                pdfView.setAnnotations(Library.annotations(this, key))
                refreshAnnotateUiCallback?.invoke()
            }
            toggleAnnotateBar(forceClose = true)
        }
    }

    override fun onShapeAdded(page: Int, kind: String, x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float) {
        val shape = Library.addShape(this, key, page, kind, x1, y1, x2, y2, color, width)
        history.record(AnnotationHistory.Action.AddShape(shape))
        pdfView.setShapes(Library.shapes(this, key))
        refreshAnnotateUiCallback?.invoke()
    }

    override fun onShapeErased(id: String) {
        val existing = Library.shapes(this, key).firstOrNull { it.id == id }
        if (existing != null) history.record(AnnotationHistory.Action.RemoveShape(existing))
        pdfView.setShapes(Library.removeShape(this, key, id))
        refreshAnnotateUiCallback?.invoke()
    }

    override fun onTextTap(page: Int, nx: Float, ny: Float) {
        showNoteEditor(R.string.free_text, "", "") { raw ->
            val plain = NoteFormat.decode(raw).toString().trim()
            if (plain.isNotBlank()) {
                val shape = Library.addShape(
                    this, key, page, "text",
                    nx, ny, (nx + 0.25f).coerceAtMost(1f), (ny + 0.06f).coerceAtMost(1f),
                    pdfView.penColor, pdfView.penWidth, plain,
                )
                history.record(AnnotationHistory.Action.AddShape(shape))
                pdfView.setShapes(Library.shapes(this, key))
                refreshAnnotateUiCallback?.invoke()
            }
            toggleAnnotateBar(forceClose = true)
        }
    }

    override fun onShapeTap(entry: Library.ShapeEntry) {
        if (entry.kind == "text") {
            showNoteEditor(R.string.free_text, "", entry.text) { updated ->
                val plain = NoteFormat.decode(updated).toString().trim()
                if (plain.isBlank()) {
                    history.record(AnnotationHistory.Action.RemoveShape(entry))
                    pdfView.setShapes(Library.removeShape(this, key, entry.id))
                    refreshAnnotateUiCallback?.invoke()
                } else {
                    pdfView.setShapes(Library.updateShapeText(this, key, entry.id, plain))
                }
            }
            return
        }
        val pal = Palette(this)
        var current = entry
        var dlgRef: android.app.Dialog? = null
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val colors = intArrayOf(
            0xFFFFF04D.toInt(),
            0xFF5CE6FF.toInt(),
            0xFF7BFF6B.toInt(),
            0xFFFF85B3.toInt(),
            0xFFE53935.toInt(),
            0xFF111C18.toInt(),
        )
        val dots = ArrayList<View>()
        val colorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(12))
        }
        fun refreshDots() {
            for (i in dots.indices) {
                val sel = current.color == colors[i]
                dots[i].background = Ui.rounded(colors[i], dp(14).toFloat(), if (sel) dp(2) else dp(1), if (sel) pal.text else pal.divider)
            }
        }
        for (c in colors) {
            val dot = View(this).apply {
                setOnClickListener {
                    current = current.copy(color = c)
                    pdfView.setShapes(Library.updateShapeColor(this@ReaderActivity, key, current.id, c))
                    refreshDots()
                }
            }
            dots += dot
            colorRow.addView(dot, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(10) })
        }
        refreshDots()
        content.addView(colorRow)
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        actions.addView(SahlUi.pillButton(this, getString(R.string.delete), pal.danger, pal.onAccent) {
            history.record(AnnotationHistory.Action.RemoveShape(current))
            pdfView.setShapes(Library.removeShape(this, key, current.id))
            refreshAnnotateUiCallback?.invoke()
            dlgRef?.dismiss()
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        actions.addView(SahlUi.pillButton(this, getString(android.R.string.ok), pal.accent, pal.onAccent) {
            dlgRef?.dismiss()
        })
        content.addView(actions)
        dlgRef = SahlUi.sahlDialog(
            activity = this,
            title = getString(R.string.shape_options),
            content = content,
        )
    }

    override fun onAnnotationMoved(id: String, rects: List<NormRect>) {
        pdfView.setAnnotations(Library.moveAnnotation(this, key, id, rects))
    }

    override fun onShapeMoved(id: String, x1: Float, y1: Float, x2: Float, y2: Float) {
        pdfView.setShapes(Library.moveShape(this, key, id, x1, y1, x2, y2))
    }

    // ---- Search Results Preview Sheet --------------------------------------------------

    private fun showSearchResultsSheet() {
        if (searchHits.isEmpty()) return
        val pal = Palette(this)
        var dlgRef: android.app.Dialog? = null

        val listView = android.widget.ListView(this).apply {
            divider = null
            adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = searchHits.size
                override fun getItem(pos: Int) = searchHits[pos]
                override fun getItemId(pos: Int) = pos.toLong()
                override fun getView(pos: Int, cv: View?, parent: android.view.ViewGroup): View {
                    val row = (cv as? LinearLayout) ?: LinearLayout(this@ReaderActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        addView(TextView(context).apply {
                            textSize = 12.5f
                            SahlUi.applyFont(this, bold = true)
                        })
                        addView(TextView(context).apply {
                            textSize = 14f
                            SahlUi.applyFont(this)
                            maxLines = 2
                            setPadding(0, dp(3), 0, 0)
                        })
                    }
                    val hit = searchHits[pos]
                    val active = pos == searchIdx
                    row.background = Ui.rounded(pal.surfaceAlt, dp(12).toFloat(), if (active) dp(2) else dp(1), if (active) pal.gold else pal.divider)
                    (row.getChildAt(0) as TextView).apply {
                        setTextColor(pal.gold)
                        text = getString(R.string.page_of, hit.page + 1, pdfView.pageCount)
                    }
                    (row.getChildAt(1) as TextView).apply {
                        setTextColor(pal.text)
                        val snip = hit.snippet
                        if (snip.isNotEmpty() && hit.matchEnd > hit.matchStart && hit.matchEnd <= snip.length) {
                            val sp = SpannableString(snip)
                            sp.setSpan(BackgroundColorSpan(0x66E2C25B), hit.matchStart, hit.matchEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                            sp.setSpan(ForegroundColorSpan(pal.text), hit.matchStart, hit.matchEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                            sp.setSpan(StyleSpan(Typeface.BOLD), hit.matchStart, hit.matchEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                            text = sp
                        } else {
                            text = snip.ifBlank { getString(R.string.page_of, hit.page + 1, pdfView.pageCount) }
                        }
                    }
                    return row
                }
            }
            setOnItemClickListener { _, _, pos, _ ->
                searchIdx = pos
                searchCount.text = getString(R.string.search_count, searchIdx + 1, searchHits.size)
                pdfView.setSearchResults(searchHits, searchIdx)
                dlgRef?.dismiss()
            }
        }
        dlgRef = SahlUi.sahlBottomSheet(
            activity = this,
            title = getString(R.string.search_results, searchHits.size),
            content = listView,
            wrapInScroll = false,
            maxHeightFraction = 0.54f,
        )
    }

    // ---- Digital Signature Pad & Stamps ------------------------------------------------

    private fun showSignaturePicker() {
        val pal = Palette(this)
        val saved = Library.savedSignatures(this)
        var dlgRef: android.app.Dialog? = null

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun itemRow(label: String, bg: Int = pal.surfaceAlt, fg: Int = pal.text, onClick: () -> Unit, onLong: (() -> Unit)? = null) = TextView(this).apply {
            text = label
            textSize = 14.5f
            SahlUi.applyFont(this, bold = true)
            setTextColor(fg)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            Ui.focusable(this, bg, dp(14).toFloat(), pal.gold)
            setOnClickListener { dlgRef?.dismiss(); onClick() }
            if (onLong != null) setOnLongClickListener { onLong(); true }
        }

        val lp = { LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) } }
        content.addView(
            SahlUi.iconPillButton(
                this,
                R.drawable.ic_add,
                label = getString(R.string.draw_signature),
                contentDesc = getString(R.string.draw_signature),
                bgColor = pal.accent,
                fgColor = pal.onAccent,
            ) {
                dlgRef?.dismiss()
                showSignaturePad()
            },
            lp(),
        )

        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val stampsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        stampsRow.addView(itemRow(getString(R.string.stamp_date) + " ($today)", pal.surfaceAlt, pal.text, onClick = {
            pendingSignature = null
            pendingStampText = today
            pendingStampColor = 0xFF111C18.toInt()
            pdfView.toolMode = PdfView.ToolMode.SIGNATURE
            Toast.makeText(this, R.string.tap_to_place_signature, Toast.LENGTH_SHORT).show()
        }), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        stampsRow.addView(itemRow(getString(R.string.stamp_approved), pal.surfaceAlt, pal.accent, onClick = {
            pendingSignature = null
            pendingStampText = getString(R.string.stamp_approved)
            pendingStampColor = 0xFF0B5D4B.toInt()
            pdfView.toolMode = PdfView.ToolMode.SIGNATURE
            Toast.makeText(this, R.string.tap_to_place_signature, Toast.LENGTH_SHORT).show()
        }), LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(stampsRow, lp())

        if (saved.isNotEmpty()) {
            content.addView(TextView(this).apply {
                text = getString(R.string.saved_signatures)
                textSize = 12.5f
                SahlUi.applyFont(this)
                setTextColor(pal.sub)
                setPadding(dp(2), dp(4), 0, dp(6))
            })
            for (sig in saved) {
                content.addView(itemRow(sig.name, pal.surfaceAlt, pal.text, onClick = {
                    pendingSignature = sig
                    pendingStampText = null
                    pdfView.toolMode = PdfView.ToolMode.SIGNATURE
                    Toast.makeText(this, R.string.tap_to_place_signature, Toast.LENGTH_SHORT).show()
                }, onLong = {
                    Library.removeSavedSignature(this, sig.id)
                    dlgRef?.dismiss()
                    showSignaturePicker()
                }), lp())
            }
        }
        dlgRef = SahlUi.sahlBottomSheet(
            activity = this,
            title = getString(R.string.signature_pad),
            content = content,
        )
    }

    private fun showSignaturePad() {
        val pal = Palette(this)
        val inkColors = intArrayOf(0xFF111C18.toInt(), 0xFF1565C0.toInt(), 0xFF0B5D4B.toInt())
        var activeInk = inkColors[0]
        val rawStrokes = ArrayList<MutableList<Float>>()
        var curStroke: MutableList<Float>? = null

        val padView = object : View(this) {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.STROKE
                strokeCap = android.graphics.Paint.Cap.ROUND
                strokeJoin = android.graphics.Paint.Join.ROUND
                strokeWidth = dp(4).toFloat()
            }
            private val p = android.graphics.Path()
            override fun onDraw(canvas: android.graphics.Canvas) {
                canvas.drawColor(Color.WHITE)
                paint.color = activeInk
                for (st in rawStrokes) {
                    if (st.size < 2) continue
                    p.reset()
                    for (k in 0 until st.size - 1 step 2) {
                        if (k == 0) p.moveTo(st[k], st[k + 1]) else p.lineTo(st[k], st[k + 1])
                    }
                    if (st.size == 2) canvas.drawPoint(st[0], st[1], paint) else canvas.drawPath(p, paint)
                }
            }
            @android.annotation.SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
                when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        parent?.requestDisallowInterceptTouchEvent(true)
                        val st = ArrayList<Float>().apply { add(ev.x); add(ev.y) }
                        rawStrokes += st
                        curStroke = st
                        invalidate()
                        return true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        curStroke?.apply { add(ev.x); add(ev.y) }
                        invalidate()
                        return true
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        curStroke = null
                        return true
                    }
                }
                return super.onTouchEvent(ev)
            }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val colorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        val dots = ArrayList<View>()
        fun refreshDots() {
            for (i in dots.indices) {
                val sel = inkColors[i] == activeInk
                dots[i].background = Ui.rounded(inkColors[i], dp(13).toFloat(), if (sel) dp(2) else dp(1), if (sel) pal.gold else pal.divider)
            }
            padView.invalidate()
        }
        for (c in inkColors) {
            val d = View(this).apply { setOnClickListener { activeInk = c; refreshDots() } }
            dots += d
            colorRow.addView(d, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(10) })
        }
        refreshDots()
        content.addView(colorRow)

        val padWrap = FrameLayout(this).apply {
            background = Ui.rounded(Color.WHITE, dp(14).toFloat(), dp(1), pal.divider)
            clipToOutline = true
            addView(padView, FrameLayout.LayoutParams(-1, dp(180)))
        }
        content.addView(padWrap, LinearLayout.LayoutParams(-1, -2))

        SahlUi.sahlDialog(
            activity = this,
            title = getString(R.string.draw_signature),
            content = content,
            neutralText = getString(R.string.clear),
            onNeutral = {
                rawStrokes.clear()
                padView.invalidate()
                showSignaturePad()
            },
            positiveText = getString(R.string.save_and_place),
            onPositive = {
                var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
                var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
                for (st in rawStrokes) {
                    for (k in 0 until st.size - 1 step 2) {
                        minX = min(minX, st[k]); maxX = max(maxX, st[k])
                        minY = min(minY, st[k + 1]); maxY = max(maxY, st[k + 1])
                    }
                }
                if (maxX <= minX || maxY <= minY) return@sahlDialog
                val bw = max(1f, maxX - minX)
                val bh = max(1f, maxY - minY)
                val normStrokes = rawStrokes.map { st ->
                    val out = ArrayList<Float>(st.size)
                    for (k in 0 until st.size - 1 step 2) {
                        out += ((st[k] - minX) / bw).coerceIn(0f, 1f)
                        out += ((st[k + 1] - minY) / bh).coerceIn(0f, 1f)
                    }
                    out
                }
                val label = getString(R.string.sign_tool) + " #" + (Library.savedSignatures(this).size + 1)
                val savedSig = Library.addSavedSignature(this, label, activeInk, normStrokes)
                pendingSignature = savedSig
                pendingStampText = null
                pdfView.toolMode = PdfView.ToolMode.SIGNATURE
                Toast.makeText(this, R.string.tap_to_place_signature, Toast.LENGTH_SHORT).show()
            },
            negativeText = getString(android.R.string.cancel),
        )
    }

    override fun onSignaturePlaceTap(page: Int, nx: Float, ny: Float) {
        val w = 0.24f
        val h = if (pendingStampText != null) 0.055f else 0.09f
        val left = (nx - w / 2f).coerceIn(0f, 1f - w)
        val top = (ny - h / 2f).coerceIn(0f, 1f - h)
        val rect = NormRect(left, top, left + w, top + h)
        val sig = pendingSignature
        val stamp = pendingStampText
        val addedSig = when {
            sig != null -> Library.addSignature(this, key, page, rect, sig.color, sig.strokes)
            stamp != null -> Library.addSignature(this, key, page, rect, pendingStampColor, emptyList(), stamp)
            else -> null
        }
        if (addedSig != null) history.record(AnnotationHistory.Action.AddSignature(addedSig))
        pdfView.setSignatures(Library.signatures(this, key))
        refreshAnnotateUiCallback?.invoke()
        pdfView.toolMode = PdfView.ToolMode.NONE
        pendingSignature = null
        pendingStampText = null
    }

    override fun onSignatureTap(sig: Library.SignaturePlacement) {
        val pal = Palette(this)
        var dlgRef: android.app.Dialog? = null
        fun scaleSig(factor: Float) {
            val cur = Library.signatures(this, key).firstOrNull { it.id == sig.id } ?: return
            val cx = (cur.rect.left + cur.rect.right) / 2f
            val cy = (cur.rect.top + cur.rect.bottom) / 2f
            val nw = (cur.rect.width * factor).coerceIn(0.08f, 0.7f)
            val nh = (cur.rect.height * factor).coerceIn(0.03f, 0.4f)
            val l = (cx - nw / 2f).coerceIn(0f, 1f - nw)
            val t = (cy - nh / 2f).coerceIn(0f, 1f - nh)
            pdfView.setSignatures(Library.updateSignatureRect(this, key, sig.id, NormRect(l, t, l + nw, t + nh)))
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row.addView(
            SahlUi.iconPillButton(
                this,
                R.drawable.ic_remove,
                contentDesc = getString(R.string.decrease_size),
                bgColor = pal.surfaceAlt,
                fgColor = pal.text,
            ) { scaleSig(0.85f) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) },
        )
        row.addView(
            SahlUi.iconPillButton(
                this,
                R.drawable.ic_add,
                contentDesc = getString(R.string.increase_size),
                bgColor = pal.surfaceAlt,
                fgColor = pal.text,
            ) { scaleSig(1.18f) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) },
        )
        row.addView(
            SahlUi.pillButton(this, getString(R.string.delete), pal.danger, pal.onAccent) {
                history.record(AnnotationHistory.Action.RemoveSignature(sig))
                pdfView.setSignatures(Library.removeSignature(this, key, sig.id))
                refreshAnnotateUiCallback?.invoke()
                dlgRef?.dismiss()
            },
            LinearLayout.LayoutParams(0, -2, 1.3f),
        )
        dlgRef = SahlUi.sahlDialog(
            activity = this,
            title = getString(R.string.resize_signature),
            content = row,
            positiveText = getString(R.string.done),
        )
    }

    override fun onSignatureMoved(id: String, rect: NormRect) {
        pdfView.setSignatures(Library.updateSignatureRect(this, key, id, rect))
    }

    // ---- AcroForm Filling --------------------------------------------------------------

    override fun onFormFieldTap(field: FormField) {
        if (field.kind == "checkbox") {
            if (formEditState.toggleCheckbox(field.fieldName) != null) {
                pdfView.setFormFields(formEditState.fields, formEditState.overriddenFieldNames())
                scheduleFormFlush(immediate = false)
            }
            return
        }
        val current = formEditState.fields.firstOrNull { it.fieldName == field.fieldName } ?: field
        val input = SahlUi.styledInput(
            this,
            field.fieldName,
            InputType.TYPE_CLASS_TEXT,
            initialText = current.value,
        )
        SahlUi.sahlDialog(
            activity = this,
            title = getString(R.string.fill_field) + " · " + field.fieldName,
            content = input,
            positiveText = getString(android.R.string.ok),
            onPositive = {
                val v = input.text.toString()
                if (formEditState.recordEdit(field.fieldName, FormFieldEdit(textValue = v))) {
                    pdfView.setFormFields(formEditState.fields, formEditState.overriddenFieldNames())
                    scheduleFormFlush(immediate = false)
                }
            },
            negativeText = getString(android.R.string.cancel),
        )
    }

    private fun scheduleFormFlush(immediate: Boolean) {
        formFlushHandler.removeCallbacks(formFlushRunnable)
        if (!formEditState.hasPendingEdits()) {
            if (!formEditState.isFlushInFlight) drainFlushCallbacks()
            return
        }
        if (uriReadOnly && readOnlySavePromptDismissed) {
            if (!formEditState.isFlushInFlight) drainFlushCallbacks()
            return
        }
        if (immediate) {
            flushFormEditsNow()
        } else {
            formFlushHandler.postDelayed(formFlushRunnable, FORM_SAVE_DEBOUNCE_MS)
        }
    }

    private fun flushFormEditsNow() {
        if (pendingFormSaveAs) return
        val batch = formEditState.beginFlush()
        if (batch == null) {
            if (!formEditState.hasPendingOrInFlight()) drainFlushCallbacks()
            return
        }
        val appCtx = applicationContext
        val targetUri = uri
        val pwd = docPassword
        val knownSizes = doc?.sizes
        val docKey = key
        val tmp = File(appCtx.cacheDir, "form_${System.nanoTime()}.pdf")

        formSaveExecutor.execute {
            val wroteTmp = try {
                FileOutputStream(tmp).use { os ->
                    EmbeddedAnnotations.fillFormFields(appCtx, targetUri, pwd, batch.edits, os)
                } && isReadablePdfFile(tmp)
            } catch (_: Throwable) {
                false
            }

            if (!wroteTmp) {
                tmp.delete()
                formFlushHandler.post {
                    if (isDestroyed) return@post
                    formEditState.completeFlushFailure(batch)
                    if (flushBlockingSpinner) {
                        Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
                    }
                    drainFlushCallbacks()
                }
                return@execute
            }

            val posted = renderer.callOrDrop(
                block = {
                    renderer.clearWaiting()
                    val old = bgDoc
                    bgDoc = null
                    old?.close()

                    val wroteInPlace = safeOverwriteUri(appCtx, targetUri, tmp)

                    if (wroteInPlace) {
                        val newSize = tmp.length()
                        tmp.delete()
                        if (renderer.quit) {
                            if (newSize > 0L) Library.updateBookMeta(appCtx, docKey, newSize = newSize)
                            FormSwapResult.SavedAfterQuit(newSize)
                        } else {
                            val reopened = try {
                                PdfDoc.open(appCtx, targetUri, pwd, knownSizes).also { bgDoc = it }
                            } catch (_: Throwable) {
                                null
                            }
                            if (reopened != null) {
                                FormSwapResult.Saved(reopened, newSize)
                            } else {
                                FormSwapResult.Error(null, null)
                            }
                        }
                    } else {
                        if (renderer.quit) {
                            tmp.delete()
                            FormSwapResult.Error(null, null)
                        } else {
                            val reopened = runCatching {
                                PdfDoc.open(appCtx, targetUri, pwd, knownSizes)
                            }.getOrNull().also { bgDoc = it }
                            FormSwapResult.ReadOnly(reopened, tmp)
                        }
                    }
                },
                onDropped = { res ->
                    when (val swap = res.getOrNull()) {
                        is FormSwapResult.ReadOnly -> swap.tmpFile.delete()
                        is FormSwapResult.Error -> swap.tmpFile?.delete()
                        null -> tmp.delete()
                        else -> Unit
                    }
                },
            ) { r ->
                handleFormSwapResult(batch, r)
            }

            if (!posted) {
                try {
                    docClosedLatch.await(3, TimeUnit.SECONDS)
                    val wroteInPlace = safeOverwriteUri(appCtx, targetUri, tmp)
                    if (wroteInPlace) {
                        val newSize = tmp.length()
                        if (newSize > 0L) Library.updateBookMeta(appCtx, docKey, newSize = newSize)
                    }
                } catch (_: Throwable) {
                } finally {
                    tmp.delete()
                }
            }
        }
    }

    private fun handleFormSwapResult(batch: FormEditState.FlushBatch, res: Result<FormSwapResult>) {
        if (isDestroyed) {
            when (val swap = res.getOrNull()) {
                is FormSwapResult.ReadOnly -> swap.tmpFile.delete()
                is FormSwapResult.Error -> swap.tmpFile?.delete()
                else -> Unit
            }
            return
        }
        when (val r = res.getOrNull()) {
            is FormSwapResult.Saved -> {
                doc = r.doc
                if (r.newSize > 0L) {
                    size = r.newSize
                    Library.updateBookMeta(this, key, newSize = r.newSize)
                }
                formEditState.completeFlushSuccess(batch)
                pdfView.setFormFields(formEditState.fields, formEditState.overriddenFieldNames())
                pdfView.replaceDocumentPreservingViewport(r.doc, batch.dirtyPages, batch.fieldsByPage)
                if (formEditState.hasPendingEdits() && !uriReadOnly) {
                    if (flushCompleteCallbacks.isNotEmpty() || !activityResumed || flushBlockingSpinner) {
                        flushFormEditsNow()
                    } else {
                        scheduleFormFlush(immediate = false)
                    }
                } else {
                    drainFlushCallbacks()
                }
            }
            is FormSwapResult.SavedAfterQuit -> {
                formEditState.completeFlushSuccess(batch)
                drainFlushCallbacks()
            }
            is FormSwapResult.ReadOnly -> {
                if (r.doc != null) {
                    doc = r.doc
                    pdfView.replaceDocumentPreservingViewport(r.doc, emptySet(), emptyMap())
                }
                formEditState.completeFlushFailure(batch)
                uriReadOnly = true
                if (!readOnlySavePromptDismissed && activityResumed && !isFinishing) {
                    pendingFormTmpFile?.delete()
                    pendingFormTmpFile = r.tmpFile
                    pendingFormTmpBatch = batch
                    pendingFormSaveAs = true
                    if (flushBlockingSpinner) progress.visibility = View.GONE
                    val base = name.removeSuffix(".pdf").removeSuffix(".PDF")
                    val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/pdf")
                        .putExtra(Intent.EXTRA_TITLE, "$base-edited.pdf")
                    try {
                        startActivityForResult(i, 45)
                    } catch (_: Exception) {
                        pendingFormSaveAs = false
                        pendingFormTmpFile?.delete()
                        pendingFormTmpFile = null
                        pendingFormTmpBatch = null
                        readOnlySavePromptDismissed = true
                        Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
                        drainFlushCallbacks()
                    }
                } else {
                    r.tmpFile.delete()
                    drainFlushCallbacks()
                }
            }
            is FormSwapResult.Error, null -> {
                if (r is FormSwapResult.Error) {
                    if (r.doc != null) {
                        doc = r.doc
                        pdfView.replaceDocumentPreservingViewport(r.doc, emptySet(), emptyMap())
                    }
                    r.tmpFile?.delete()
                }
                formEditState.completeFlushFailure(batch)
                if (flushBlockingSpinner) {
                    Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
                }
                drainFlushCallbacks()
            }
        }
    }

    private fun handleFormSaveAsResult(resultCode: Int, data: Intent?) {
        pendingFormSaveAs = false
        val tmpFile = pendingFormTmpFile
        val tmpBatch = pendingFormTmpBatch
        pendingFormTmpFile = null
        pendingFormTmpBatch = null
        val outUri = if (resultCode == RESULT_OK) data?.data else null
        if (outUri == null) {
            tmpFile?.delete()
            readOnlySavePromptDismissed = true
            drainFlushCallbacks()
            return
        }

        val grantFlags = data?.flags ?: 0
        val rwMask = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (grantFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0) {
            try {
                contentResolver.takePersistableUriPermission(outUri, grantFlags and rwMask)
            } catch (_: Exception) {
                try {
                    contentResolver.takePersistableUriPermission(outUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) { }
            }
        }
        val persistedRw = try {
            contentResolver.persistedUriPermissions.any { it.uri == outUri && it.isReadPermission }
        } catch (_: Exception) { false }

        val batch = formEditState.beginFlush()
        if (batch == null) {
            tmpFile?.delete()
            drainFlushCallbacks()
            return
        }

        flushBlockingSpinner = true
        progress.visibility = View.VISIBLE
        val appCtx = applicationContext
        val srcUri = uri
        val pwd = docPassword
        val knownSizes = doc?.sizes
        val docKey = key

        formSaveExecutor.execute {
            val canReuse = tmpFile != null && tmpBatch != null && tmpBatch.edits == batch.edits &&
                isReadablePdfFile(tmpFile)
            val wrote = if (canReuse) {
                val ok = try {
                    appCtx.contentResolver.openOutputStream(outUri)?.use { out ->
                        tmpFile!!.inputStream().use { ins -> ins.copyTo(out) }
                    } != null
                } catch (_: Throwable) { false }
                tmpFile?.delete()
                ok
            } else {
                tmpFile?.delete()
                try {
                    appCtx.contentResolver.openOutputStream(outUri)?.use { out ->
                        EmbeddedAnnotations.fillFormFields(appCtx, srcUri, pwd, batch.edits, out)
                    } ?: false
                } catch (_: Throwable) { false }
            }

            if (!wrote) {
                runCatching { android.provider.DocumentsContract.deleteDocument(appCtx.contentResolver, outUri) }
                formFlushHandler.post {
                    if (isDestroyed) return@post
                    formEditState.completeFlushFailure(batch)
                    Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
                    drainFlushCallbacks()
                }
                return@execute
            }

            val posted = renderer.callOrDrop(
                block = {
                    renderer.clearWaiting()
                    val old = bgDoc
                    bgDoc = null
                    old?.close()
                    if (renderer.quit) null
                    else PdfDoc.open(appCtx, outUri, pwd, knownSizes).also { bgDoc = it }
                },
                onDropped = { },
            ) { res ->
                if (isDestroyed) return@callOrDrop
                val newDoc = res.getOrNull()
                if (newDoc != null) {
                    doc = newDoc
                    uri = outUri
                    hasPersistableAccess = persistedRw
                    uriReadOnly = false
                    readOnlySavePromptDismissed = false
                    val (newName, newSize) = Library.describe(this, outUri)
                    if (newName.isNotBlank()) {
                        name = newName
                        titleView.text = name.removeSuffix(".pdf").removeSuffix(".PDF")
                    }
                    if (newSize > 0L) size = newSize
                    Library.updateBookMeta(this, docKey, newUri = outUri.toString(), newSize = newSize)
                    formEditState.completeFlushSuccess(batch)
                    pdfView.setFormFields(formEditState.fields, formEditState.overriddenFieldNames())
                    pdfView.replaceDocumentPreservingViewport(newDoc, batch.dirtyPages, batch.fieldsByPage)
                    Toast.makeText(this, R.string.saved_pdf, Toast.LENGTH_SHORT).show()
                    if (formEditState.hasPendingEdits()) {
                        flushFormEditsNow()
                    } else {
                        drainFlushCallbacks()
                    }
                } else {
                    formEditState.completeFlushFailure(batch)
                    Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
                    drainFlushCallbacks()
                }
            }
            if (!posted) {
                val (_, newSize) = Library.describe(appCtx, outUri)
                Library.updateBookMeta(appCtx, docKey, newUri = outUri.toString(), newSize = newSize)
            }
        }
    }

    private fun withFormEditsFlushed(showSpinner: Boolean = true, action: () -> Unit) {
        if (!formEditState.hasPendingOrInFlight() ||
            (uriReadOnly && readOnlySavePromptDismissed && !formEditState.isFlushInFlight)
        ) {
            action()
            return
        }
        flushCompleteCallbacks.add(action)
        if (showSpinner) {
            flushBlockingSpinner = true
            progress.visibility = View.VISIBLE
        }
        scheduleFormFlush(immediate = true)
    }

    private fun drainFlushCallbacks() {
        if (flushBlockingSpinner) {
            flushBlockingSpinner = false
            progress.visibility = View.GONE
        }
        if (flushCompleteCallbacks.isEmpty()) return
        val callbacks = ArrayList(flushCompleteCallbacks)
        flushCompleteCallbacks.clear()
        for (cb in callbacks) cb()
    }

    private fun requestClose() {
        if (closeRequested) return
        closeRequested = true
        withFormEditsFlushed(showSpinner = true) {
            finish()
        }
    }

    // ---- Text Reflow Mode --------------------------------------------------------------

    private fun buildReflowOverlay(): LinearLayout {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            isClickable = true
        }
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(getColor(R.color.reader_bar))
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        hdr.addView(icon(R.drawable.ic_back, R.string.app_name) { closeReflowMode() })
        reflowPageLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14.5f
            SahlUi.applyFont(this, bold = true)
            setPadding(dp(6), 0, dp(6), 0)
        }
        hdr.addView(reflowPageLabel, LinearLayout.LayoutParams(0, -2, 1f))
        hdr.addView(barIcon(R.drawable.ic_text_decrease, R.string.decrease_size) {
            reflowTextSp = (reflowTextSp - 2f).coerceAtLeast(13f)
            reflowText.setTextSize(TypedValue.COMPLEX_UNIT_SP, reflowTextSp)
            prefs.edit().putFloat(SettingsActivity.REFLOW_TEXT_SP, reflowTextSp).apply()
        })
        hdr.addView(barIcon(R.drawable.ic_text_increase, R.string.increase_size) {
            reflowTextSp = (reflowTextSp + 2f).coerceAtMost(28f)
            reflowText.setTextSize(TypedValue.COMPLEX_UNIT_SP, reflowTextSp)
            prefs.edit().putFloat(SettingsActivity.REFLOW_TEXT_SP, reflowTextSp).apply()
        })
        hdr.addView(barIcon(R.drawable.ic_volume_up, R.string.read_aloud) { startReadAloud() })
        wrap.addView(hdr, LinearLayout.LayoutParams(-1, -2))

        reflowText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, reflowTextSp)
            SahlUi.applyFont(this)
            setLineSpacing(dp(6).toFloat(), 1.15f)
            setTextIsSelectable(true)
            setPadding(dp(20), dp(18), dp(20), dp(24))
        }
        wrap.addView(android.widget.ScrollView(this).apply { addView(reflowText) }, LinearLayout.LayoutParams(-1, 0, 1f))

        val foot = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(getColor(R.color.reader_bar))
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        foot.addView(barIcon(R.drawable.ic_chevron_prev, R.string.prev_page) {
            val prev = (pdfView.page - 1).coerceAtLeast(0)
            pdfView.goTo(prev)
            loadReflowPage(prev)
        }, LinearLayout.LayoutParams(0, dp(40), 1f))
        foot.addView(barIcon(R.drawable.ic_chevron_next, R.string.next_page) {
            val next = (pdfView.page + 1).coerceAtMost((pdfView.pageCount - 1).coerceAtLeast(0))
            pdfView.goTo(next)
            loadReflowPage(next)
        }, LinearLayout.LayoutParams(0, dp(40), 1f))
        wrap.addView(foot, LinearLayout.LayoutParams(-1, -2))
        return wrap
    }

    private fun styleReflowTheme() {
        val (bg, fg) = when (pdfView.readingTheme) {
            PdfView.ReadingTheme.NIGHT -> Color.rgb(16, 20, 18) to Color.rgb(230, 235, 232)
            PdfView.ReadingTheme.SEPIA -> Color.rgb(245, 236, 215) to Color.rgb(62, 46, 28)
            PdfView.ReadingTheme.EMERALD -> Color.rgb(224, 240, 232) to Color.rgb(17, 36, 28)
            PdfView.ReadingTheme.LIGHT -> Color.parseColor("#F7F5EE") to Color.parseColor("#111C18")
        }
        reflowOverlay.setBackgroundColor(bg)
        reflowText.setTextColor(fg)
    }

    private fun openReflowMode() {
        reflowOpen = true
        styleReflowTheme()
        reflowOverlay.visibility = View.VISIBLE
        loadReflowPage(pdfView.page)
    }

    private fun closeReflowMode() {
        reflowOpen = false
        reflowOverlay.visibility = View.GONE
    }

    private fun loadReflowPage(pageIdx: Int) {
        val d = doc ?: return
        reflowPageLabel.text = getString(R.string.page_of, pageIdx + 1, d.pageCount)
        reflowText.text = getString(R.string.loading)
        renderer.call({ d.pageText(pageIdx) }) { r ->
            if (!reflowOpen || isFinishing) return@call
            val txt = r.getOrDefault("").trim()
            if (txt.isEmpty()) {
                reflowText.text = getString(R.string.tts_empty_page)
                reflowText.textDirection = View.TEXT_DIRECTION_LOCALE
            } else {
                val hasArabic = txt.any { it in '\u0600'..'\u06FF' }
                reflowText.textDirection = if (hasArabic) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR
                reflowText.text = txt
            }
        }
    }

    // ---- Offline Read-Aloud (TextToSpeech) ---------------------------------------------

    private fun setTtsPlayIcon(playing: Boolean) {
        ttsPlayBtn.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        ttsPlayBtn.contentDescription = getString(if (playing) R.string.tts_pause else R.string.tts_play)
    }

    private fun buildTtsBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.rounded(Color.parseColor("#EB0F1715"), dp(22).toFloat(), dp(1), Color.parseColor("#33FFFFFF"))
            setPadding(dp(12), dp(6), dp(10), dp(6))
            visibility = View.GONE
        }
        ttsStatus = TextView(this).apply {
            setTextColor(Color.parseColor("#E2C25B"))
            textSize = 12.5f
            SahlUi.applyFont(this, bold = true)
            setPadding(dp(4), 0, dp(8), 0)
        }
        bar.addView(ttsStatus)
        bar.addView(barIcon(R.drawable.ic_chevron_prev, R.string.prev_page) {
            if (ttsPage > 0) speakPage(ttsPage - 1)
        })
        ttsPlayBtn = barIcon(R.drawable.ic_pause, R.string.tts_pause) {
            if (ttsPlaying) {
                ttsPlaying = false
                tts?.stop()
                setTtsPlayIcon(false)
            } else {
                ttsPlaying = true
                setTtsPlayIcon(true)
                speakNextChunk()
            }
        }
        bar.addView(ttsPlayBtn)
        bar.addView(barIcon(R.drawable.ic_chevron_next, R.string.next_page) {
            val n = pdfView.pageCount
            if (ttsPage + 1 < n) speakPage(ttsPage + 1)
        })
        ttsSpeedBtn = TextView(this).apply {
            text = "1.0×"
            setTextColor(Color.WHITE)
            textSize = 12.5f
            SahlUi.applyFont(this, bold = true)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener {
                val speeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                val curIdx = speeds.indexOfFirst { kotlin.math.abs(it - ttsSpeed) < 0.05f }.let { if (it < 0) 1 else it }
                ttsSpeed = speeds[(curIdx + 1) % speeds.size]
                text = "${ttsSpeed}×"
                tts?.setSpeechRate(ttsSpeed)
                if (ttsPlaying) {
                    tts?.stop()
                    speakNextChunk()
                }
            }
        }
        bar.addView(ttsSpeedBtn)
        bar.addView(icon(R.drawable.ic_close, android.R.string.cancel) { stopReadAloud() })
        return bar
    }

    private fun startReadAloud() {
        val pageIdx = pdfView.page
        ttsBar.visibility = View.VISIBLE
        if (tts == null) {
            ttsStatus.text = "…"
            tts = TextToSpeech(this) { status ->
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    if (status == TextToSpeech.SUCCESS) {
                        ttsReady = true
                        tts?.setSpeechRate(ttsSpeed)
                        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {}
                            override fun onError(utteranceId: String?) {}
                            override fun onDone(utteranceId: String?) {
                                runOnUiThread {
                                    if (!ttsPlaying || isFinishing) return@runOnUiThread
                                    ttsChunkIdx++
                                    if (ttsChunkIdx < ttsChunks.size) {
                                        speakNextChunk()
                                    } else if (ttsPage + 1 < pdfView.pageCount) {
                                        speakPage(ttsPage + 1)
                                    } else {
                                        stopReadAloud()
                                    }
                                }
                            }
                        })
                        speakPage(pageIdx)
                    } else {
                        Toast.makeText(this, R.string.tts_unavailable, Toast.LENGTH_SHORT).show()
                        stopReadAloud()
                    }
                }
            }
        } else if (ttsReady) {
            speakPage(pageIdx)
        }
    }

    private fun speakPage(pageIdx: Int) {
        val d = doc ?: return
        ttsPage = pageIdx.coerceIn(0, d.pageCount - 1)
        pdfView.goTo(ttsPage)
        if (reflowOpen) loadReflowPage(ttsPage)
        ttsStatus.text = getString(R.string.page_short, ttsPage + 1, d.pageCount)
        renderer.call({ d.pageText(ttsPage) }) { r ->
            if (isFinishing || !ttsReady) return@call
            val txt = r.getOrDefault("").trim()
            if (txt.isEmpty()) {
                Toast.makeText(this, R.string.tts_empty_page, Toast.LENGTH_SHORT).show()
                ttsPlaying = false
                setTtsPlayIcon(false)
                return@call
            }
            val hasArabic = txt.any { it in '\u0600'..'\u06FF' }
            tts?.language = if (hasArabic) Locale("ar") else Locale.US
            ttsChunks = txt.split(Regex("(?<=[.!?؟\\n])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
            if (ttsChunks.isEmpty()) ttsChunks = listOf(txt)
            ttsChunkIdx = 0
            ttsPlaying = true
            setTtsPlayIcon(true)
            speakNextChunk()
        }
    }

    private fun speakNextChunk() {
        if (!ttsReady || !ttsPlaying || ttsChunkIdx !in ttsChunks.indices) return
        val chunk = ttsChunks[ttsChunkIdx].take(3800)
        tts?.speak(chunk, TextToSpeech.QUEUE_FLUSH, null, "sahl_tts_${ttsPage}_$ttsChunkIdx")
    }

    private fun stopReadAloud() {
        ttsPlaying = false
        tts?.stop()
        if (::ttsBar.isInitialized) ttsBar.visibility = View.GONE
    }

    // ---- Password Protect & Unlock -----------------------------------------------------

    private fun startProtectPdf() {
        val p1 = SahlUi.styledInput(
            this,
            getString(R.string.new_password_hint),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )
        val p2 = SahlUi.styledInput(
            this,
            getString(R.string.confirm_password_hint),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(p1, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            addView(p2, LinearLayout.LayoutParams(-1, -2))
        }
        var dlgRef: android.app.Dialog? = null
        dlgRef = SahlUi.sahlDialog(
            activity = this,
            title = getString(R.string.protect_pdf),
            content = box,
            positiveText = getString(R.string.save_copy),
            dismissOnPositive = false,
            onPositive = {
                val a = p1.text.toString()
                val b = p2.text.toString()
                if (a.isEmpty()) {
                    Toast.makeText(this, R.string.password_empty, Toast.LENGTH_SHORT).show()
                    return@sahlDialog
                }
                if (a != b) {
                    Toast.makeText(this, R.string.passwords_mismatch, Toast.LENGTH_SHORT).show()
                    return@sahlDialog
                }
                dlgRef?.dismiss()
                pendingProtectPassword = a
                val base = name.removeSuffix(".pdf").removeSuffix(".PDF")
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/pdf")
                    .putExtra(Intent.EXTRA_TITLE, "$base-protected.pdf")
                try { startActivityForResult(i, 47) } catch (_: Exception) {
                    Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
                }
            },
            negativeText = getString(android.R.string.cancel),
        )
    }

    private fun startUnlockPdf() {
        pendingProtectPassword = null
        val base = name.removeSuffix(".pdf").removeSuffix(".PDF")
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_TITLE, "$base-unlocked.pdf")
        try { startActivityForResult(i, 48) } catch (_: Exception) {
            Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show()
        }
    }

    // ---- keys (TV remote, keyboards) -----------------------------------------------------

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (doc == null) return super.onKeyDown(keyCode, event)
        val rtl = pdfView.flowMode == FlowMode.HORIZONTAL_RTL
        val step = pdfView.height * 0.3f
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> if (volumeKeysTurn && !ttsPlaying) {
                pdfView.goTo(pdfView.stepPage(dir = 1)); return true
            }
            KeyEvent.KEYCODE_VOLUME_UP -> if (volumeKeysTurn && !ttsPlaying) {
                pdfView.goTo(pdfView.stepPage(dir = -1)); return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> if (!barsShown) { pdfView.scrollByAnimated(step); return true }
            KeyEvent.KEYCODE_DPAD_UP -> if (!barsShown) { pdfView.scrollByAnimated(-step); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (!barsShown) { pdfView.goTo(pdfView.stepPage(dir = if (rtl) -1 else 1)); return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> if (!barsShown) { pdfView.goTo(pdfView.stepPage(dir = if (rtl) 1 else -1)); return true }
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                pdfView.goTo(pdfView.stepPage(dir = 1)); return true
            }
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_CHANNEL_UP -> {
                pdfView.goTo(pdfView.stepPage(dir = -1)); return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (!barsShown) {
                if (Ui.isTv(this)) showTvMenu() else { setBars(true); topBar.getChildAt(0).requestFocus() }
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                if (Ui.isTv(this)) showTvMenu() else setBars(!barsShown)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (autoScrollActive) { stopAutoScroll(); return }
        if (reflowOpen) { closeReflowMode(); return }
        if (::annotateBar.isInitialized && annotateBar.visibility == View.VISIBLE) { toggleAnnotateBar(forceClose = true); return }
        if (searchOpen) { closeSearch(); return }
        if (!barsShown && Ui.isTv(this)) { setBars(true); return }
        requestClose()
    }

    // ---- lifecycle ---------------------------------------------------------------------

    override fun onPause() {
        activityResumed = false
        stopAutoScroll()
        super.onPause()
        val d = doc
        if (d != null) {
            Library.setPage(this, key, pdfView.page, d.pageCount)
        }
        if (!isFinishing && formEditState.hasPendingEdits() && !uriReadOnly) {
            scheduleFormFlush(immediate = true)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAutoScroll()
        if (::pagePill.isInitialized) pagePill.removeCallbacks(hidePill)
        if (::zoomPill.isInitialized) zoomPill.removeCallbacks(hideZoomPill)
        navThumbCache.evictAll()
        formFlushHandler.removeCallbacks(formFlushRunnable)
        pendingFormTmpFile?.delete()
        pendingFormTmpFile = null
        pendingFormTmpBatch = null
        stopReadAloud()
        runCatching { tts?.shutdown() }
        tts = null
        if (::pdfView.isInitialized) pdfView.release()
        doc = null
        renderer.shutdown {
            try {
                bgDoc?.close()
                bgDoc = null
            } finally {
                docClosedLatch.countDown()
            }
        }
        formSaveExecutor.shutdown()
    }

    companion object {
        const val EXTRA_BOOK_KEY = "book_key"
        private const val FORM_SAVE_DEBOUNCE_MS = 1500L
    }
}

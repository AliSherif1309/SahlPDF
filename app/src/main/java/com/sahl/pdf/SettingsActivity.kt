package com.sahl.pdf

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class SettingsActivity : Activity() {
    companion object {
        const val PREFS = "sahl_pdf_prefs"
        const val NIGHT = "night_pages"
        const val READING_THEME = "reading_theme"
        const val REFLOW_TEXT_SP = "reflow_text_sp"
        const val KEEP_SCREEN = "keep_screen_on"
        const val FLOW_MODE = "flow_mode"
        const val FIT_MODE = "fit_mode"
        const val TWO_PAGE = "two_page"
        const val CROP_MARGINS = "crop_margins"
        const val VOLUME_KEYS_TURN = "volume_keys_turn"
        const val TV_DEFAULTS_DONE = "tv_defaults_done"

        private const val REQ_EXPORT_BACKUP = 4101
        private const val REQ_IMPORT_BACKUP = 4102
        private const val REQ_PERM_STORAGE = 4103
        private const val REQ_PERM_CAMERA = 4104
    }

    private val io = Executors.newSingleThreadExecutor()
    private var refreshReadingUi: (() -> Unit)? = null
    private var unionRefresh: (() -> Unit)? = null
    private var healthRefresh: (() -> Unit)? = null
    private var requestedStorageOnce = false
    private var requestedCameraOnce = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        SahlCore.enableEdgeToEdge(this)
        val sp = getSharedPreferences(PREFS, MODE_PRIVATE)
        val pal = Palette(this)
        fun dp(v: Number) = Ui.dp(this, v)
        val radius = dp(22).toFloat()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
        }
        SahlCore.applySafeInsets(root)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(12), dp(16), dp(8))
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(pal.text)
            contentDescription = getString(R.string.app_name)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            Ui.focusable(this, 0, dp(24).toFloat(), pal.gold)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(TextView(this).apply {
            text = getString(R.string.settings_title)
            textSize = 20f
            setTextColor(pal.text)
            SahlUi.applyFont(this, bold = true)
            setPadding(dp(8), 0, 0, 0)
        })
        root.addView(header)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }

        fun card() = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(pal.card, radius, dp(1), pal.divider)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
        }
        fun divider() = View(this).apply {
            setBackgroundColor(pal.divider)
            layoutParams = LinearLayout.LayoutParams(-1, dp(1))
        }
        fun toggleRow(labelRes: Int, key: String, def: Boolean): SahlUi.SahlToggleRow =
            SahlUi.SahlToggleRow(this, getString(labelRes), sp.getBoolean(key, def)) { checked ->
                sp.edit().putBoolean(key, checked).apply()
            }
        fun textRowWithSub(title: String, subtitle: String, subColor: Int, click: (TextView) -> Unit): Pair<View, TextView> {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), dp(14), dp(4), dp(14))
            }
            row.addView(TextView(this).apply {
                text = title
                textSize = 15.5f
                setTextColor(pal.text)
                SahlUi.applyFont(this)
            })
            val sub = TextView(this).apply {
                text = subtitle
                textSize = 13f
                setTextColor(subColor)
                SahlUi.applyFont(this)
                setPadding(0, dp(2), 0, 0)
            }
            row.addView(sub)
            Ui.focusable(row, 0, dp(12).toFloat(), pal.gold)
            row.setOnClickListener { click(sub) }
            return row to sub
        }
        fun textRow(title: String, subtitle: String, subColor: Int, click: (TextView) -> Unit): View =
            textRowWithSub(title, subtitle, subColor, click).first

        val reading = card()
        val flowLabels = arrayOf(getString(R.string.mode_vertical), getString(R.string.mode_ltr), getString(R.string.mode_rtl))
        val curFlow = sp.getInt(FLOW_MODE, 0).coerceIn(0, 2)
        val (flowRow, flowSub) = textRowWithSub(getString(R.string.reading_mode), flowLabels[curFlow], pal.accent) { sub ->
            val current = sp.getInt(FLOW_MODE, 0).coerceIn(0, 2)
            SahlUi.sahlChoiceSheet(
                activity = this,
                title = getString(R.string.reading_mode),
                selectedIndex = current,
                items = flowLabels.mapIndexed { w, lbl ->
                    SahlUi.SheetItem(lbl) {
                        sp.edit().putInt(FLOW_MODE, w).apply()
                        sub.text = flowLabels[w]
                    }
                },
            )
        }
        reading.addView(flowRow)
        reading.addView(divider())
        val fitLabels = arrayOf(getString(R.string.fit_width), getString(R.string.fit_page))
        val curFit = sp.getInt(FIT_MODE, 0).coerceIn(0, 1)
        val (fitRow, fitSub) = textRowWithSub(getString(R.string.fit_mode), fitLabels[curFit], pal.accent) { sub ->
            val current = sp.getInt(FIT_MODE, 0).coerceIn(0, 1)
            SahlUi.sahlChoiceSheet(
                activity = this,
                title = getString(R.string.fit_mode),
                selectedIndex = current,
                items = fitLabels.mapIndexed { w, lbl ->
                    SahlUi.SheetItem(lbl) {
                        sp.edit().putInt(FIT_MODE, w).apply()
                        sub.text = fitLabels[w]
                    }
                },
            )
        }
        reading.addView(fitRow)
        reading.addView(divider())
        val twoPageToggle = toggleRow(R.string.two_page, TWO_PAGE, false)
        reading.addView(twoPageToggle)
        reading.addView(divider())
        val cropMarginsToggle = toggleRow(R.string.crop_margins, CROP_MARGINS, false)
        reading.addView(cropMarginsToggle)
        reading.addView(divider())
        val themeLabels = arrayOf(
            getString(R.string.theme_light),
            getString(R.string.theme_night),
            getString(R.string.theme_sepia),
            getString(R.string.theme_emerald),
        )
        val curTheme = sp.getInt(READING_THEME, if (sp.getBoolean(NIGHT, false)) 1 else 0).coerceIn(0, 3)
        val (themeRow, themeSub) = textRowWithSub(getString(R.string.reading_theme), themeLabels[curTheme], pal.accent) { sub ->
            val current = sp.getInt(READING_THEME, if (sp.getBoolean(NIGHT, false)) 1 else 0).coerceIn(0, 3)
            SahlUi.sahlChoiceSheet(
                activity = this,
                title = getString(R.string.reading_theme),
                selectedIndex = current,
                items = themeLabels.mapIndexed { w, lbl ->
                    SahlUi.SheetItem(lbl) {
                        sp.edit()
                            .putInt(READING_THEME, w)
                            .putBoolean(NIGHT, w == 1)
                            .apply()
                        sub.text = themeLabels[w]
                    }
                },
            )
        }
        reading.addView(themeRow)
        reading.addView(divider())
        val keepScreenToggle = toggleRow(R.string.set_keep_screen, KEEP_SCREEN, true)
        reading.addView(keepScreenToggle)
        reading.addView(divider())
        val volumeKeysToggle = toggleRow(R.string.set_volume_keys, VOLUME_KEYS_TURN, false)
        reading.addView(volumeKeysToggle)
        content.addView(reading)

        refreshReadingUi = {
            flowSub.text = flowLabels[sp.getInt(FLOW_MODE, 0).coerceIn(0, 2)]
            fitSub.text = fitLabels[sp.getInt(FIT_MODE, 0).coerceIn(0, 1)]
            twoPageToggle.setChecked(sp.getBoolean(TWO_PAGE, false), animate = false)
            cropMarginsToggle.setChecked(sp.getBoolean(CROP_MARGINS, false), animate = false)
            val themeIdx = sp.getInt(READING_THEME, if (sp.getBoolean(NIGHT, false)) 1 else 0).coerceIn(0, 3)
            themeSub.text = themeLabels[themeIdx]
            keepScreenToggle.setChecked(sp.getBoolean(KEEP_SCREEN, true), animate = false)
            volumeKeysToggle.setChecked(sp.getBoolean(VOLUME_KEYS_TURN, false), animate = false)
        }

        val tools = card()
        tools.addView(textRow(getString(R.string.setup_permissions), getString(R.string.setup_permissions_sub), pal.sub) {
            healthRefresh = PdfHealthCheck.showSheet(
                activity = this,
                onRequestStorage = { requestLegacyStoragePermission() },
                onRequestCamera = { requestCameraPermission() },
                onDismiss = { healthRefresh = null },
            )
        })
        tools.addView(divider())
        tools.addView(textRow(getString(R.string.backup_export), getString(R.string.backup_export_sub), pal.sub) {
            launchExportBackup()
        })
        tools.addView(divider())
        tools.addView(textRow(getString(R.string.backup_import), getString(R.string.backup_import_sub), pal.sub) {
            launchImportBackup()
        })
        content.addView(tools)

        val updates = card()
        updates.addView(textRow(Updater.checkText(this), getString(R.string.version_label, BuildConfig.VERSION_NAME), pal.sub) { sub ->
            sub.text = Updater.checkingText(this)
            Thread {
                val rel = Updater.fetchNewer(this)
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    if (rel != null) {
                        sub.text = Updater.availableText(this, rel)
                        SahlUi.sahlDialog(
                            activity = this,
                            title = Updater.availableText(this, rel),
                            message = rel.notes.ifBlank { Updater.updateNowText(this) },
                            positiveText = Updater.updateNowText(this),
                            onPositive = { Updater.download(this, rel) },
                            negativeText = getString(android.R.string.cancel),
                        )
                    } else {
                        sub.text = Updater.upToDateText(this)
                        Toast.makeText(this, Updater.upToDateText(this), Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        })
        content.addView(updates)

        val about = card()
        about.addView(TextView(this).apply {
            text = getString(R.string.about_title)
            textSize = 15.5f
            setTextColor(pal.text)
            SahlUi.applyFont(this, bold = true)
            setPadding(dp(4), dp(14), dp(4), dp(4))
        })
        about.addView(TextView(this).apply {
            text = getString(R.string.about_body)
            textSize = 13.5f
            setTextColor(pal.sub)
            SahlUi.applyFont(this)
            setPadding(dp(4), 0, dp(4), dp(10))
        })
        about.addView(divider())
        about.addView(textRow(getString(R.string.licences), "PDFium · PDFBox · ZXing · Kotlin", pal.accent) {
            SahlUi.sahlDialog(
                activity = this,
                title = getString(R.string.licences),
                message = getString(R.string.licences_body),
                positiveText = getString(android.R.string.ok),
            )
        })
        content.addView(about)

        val union = card()
        union.addView(TextView(this).apply {
            text = getString(R.string.sahl_union)
            textSize = 13f
            setTextColor(pal.gold)
            SahlUi.applyFont(this, bold = true)
            setPadding(0, dp(8), 0, dp(4))
        })
        unionRefresh = {
            if (union.childCount > 1) union.removeViewAt(1)
            union.addView(SahlUnionApps.strip(this, pal.sub))
        }
        content.addView(union)

        root.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        healthRefresh?.invoke()
        unionRefresh?.invoke()
    }

    override fun onDestroy() {
        healthRefresh = null
        unionRefresh = null
        io.shutdown()
        super.onDestroy()
    }

    private fun requestLegacyStoragePermission() {
        val perm = Manifest.permission.READ_EXTERNAL_STORAGE
        if (requestedStorageOnce && !shouldShowRequestPermissionRationale(perm)) {
            PdfHealthCheck.openAppDetailsSettings(this)
            return
        }
        requestedStorageOnce = true
        requestPermissions(arrayOf(perm), REQ_PERM_STORAGE)
    }

    private fun requestCameraPermission() {
        val perm = Manifest.permission.CAMERA
        if (requestedCameraOnce && !shouldShowRequestPermissionRationale(perm)) {
            PdfHealthCheck.openAppDetailsSettings(this)
            return
        }
        requestedCameraOnce = true
        requestPermissions(arrayOf(perm), REQ_PERM_CAMERA)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            REQ_PERM_STORAGE -> {
                if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.READ_EXTERNAL_STORAGE)) {
                    PdfHealthCheck.openAppDetailsSettings(this)
                }
                healthRefresh?.invoke()
            }
            REQ_PERM_CAMERA -> {
                if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                    PdfHealthCheck.openAppDetailsSettings(this)
                }
                healthRefresh?.invoke()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun launchExportBackup() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, PdfBackup.DEFAULT_FILE_NAME)
        }
        try {
            startActivityForResult(intent, REQ_EXPORT_BACKUP)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.no_picker, Toast.LENGTH_LONG).show()
        }
    }

    @Suppress("DEPRECATION")
    private fun launchImportBackup() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        try {
            startActivityForResult(intent, REQ_IMPORT_BACKUP)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.no_picker, Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Platform Activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_EXPORT_BACKUP -> {
                io.execute {
                    val json = PdfBackup.exportFromContext(this)
                    val ok = PdfBackup.writeToUri(this, uri, json)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        Toast.makeText(
                            this,
                            if (ok) R.string.backup_export_done else R.string.backup_export_failed,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
            REQ_IMPORT_BACKUP -> {
                io.execute {
                    val raw = PdfBackup.readFromUri(this, uri)
                    if (raw == null) {
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            Toast.makeText(this, R.string.backup_import_failed, Toast.LENGTH_SHORT).show()
                        }
                        return@execute
                    }
                    val parsed = PdfBackup.parseAndValidate(raw)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        when (parsed) {
                            is PdfBackup.ParseResult.Invalid -> {
                                Toast.makeText(this, R.string.backup_import_invalid, Toast.LENGTH_SHORT).show()
                            }
                            is PdfBackup.ParseResult.Valid -> {
                                SahlUi.sahlDialog(
                                    activity = this,
                                    title = getString(R.string.backup_import_confirm_title),
                                    message = getString(R.string.backup_import_confirm_body, parsed.entryCount),
                                    positiveText = getString(R.string.backup_import_restore),
                                    onPositive = {
                                        io.execute {
                                            val count = PdfBackup.applyToContext(this, parsed)
                                            runOnUiThread {
                                                if (isFinishing || isDestroyed) return@runOnUiThread
                                                refreshReadingUi?.invoke()
                                                Toast.makeText(
                                                    this,
                                                    getString(R.string.backup_import_done, count),
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            }
                                        }
                                    },
                                    negativeText = getString(android.R.string.cancel),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        SahlUi.reconfigureOpenDialogs()
        unionRefresh?.invoke()
    }
}

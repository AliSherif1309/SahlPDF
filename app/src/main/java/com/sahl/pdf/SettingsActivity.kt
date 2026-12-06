package com.sahl.pdf

import android.app.Activity
import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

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
        const val TV_DEFAULTS_DONE = "tv_defaults_done"
    }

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
        fun toggleRow(labelRes: Int, key: String, def: Boolean): View =
            SahlUi.SahlToggleRow(this, getString(labelRes), sp.getBoolean(key, def)) { checked ->
                sp.edit().putBoolean(key, checked).apply()
            }
        fun textRow(title: String, subtitle: String, subColor: Int, click: (TextView) -> Unit): View {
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
            return row
        }

        val reading = card()
        val flowLabels = arrayOf(getString(R.string.mode_vertical), getString(R.string.mode_ltr), getString(R.string.mode_rtl))
        val curFlow = sp.getInt(FLOW_MODE, 0).coerceIn(0, 2)
        reading.addView(textRow(getString(R.string.reading_mode), flowLabels[curFlow], pal.accent) { sub ->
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
        })
        reading.addView(divider())
        val fitLabels = arrayOf(getString(R.string.fit_width), getString(R.string.fit_page))
        val curFit = sp.getInt(FIT_MODE, 0).coerceIn(0, 1)
        reading.addView(textRow(getString(R.string.fit_mode), fitLabels[curFit], pal.accent) { sub ->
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
        })
        reading.addView(divider())
        reading.addView(toggleRow(R.string.two_page, TWO_PAGE, false))
        reading.addView(divider())
        reading.addView(toggleRow(R.string.crop_margins, CROP_MARGINS, false))
        reading.addView(divider())
        val themeLabels = arrayOf(
            getString(R.string.theme_light),
            getString(R.string.theme_night),
            getString(R.string.theme_sepia),
            getString(R.string.theme_emerald),
        )
        val curTheme = sp.getInt(READING_THEME, if (sp.getBoolean(NIGHT, false)) 1 else 0).coerceIn(0, 3)
        reading.addView(textRow(getString(R.string.reading_theme), themeLabels[curTheme], pal.accent) { sub ->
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
        })
        reading.addView(divider())
        reading.addView(toggleRow(R.string.set_keep_screen, KEEP_SCREEN, true))
        content.addView(reading)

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
        union.addView(SahlUnionApps.strip(this, pal.sub))
        content.addView(union)

        root.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        SahlUi.reconfigureOpenDialogs()
    }
}

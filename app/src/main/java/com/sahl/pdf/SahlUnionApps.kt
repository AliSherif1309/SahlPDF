package com.sahl.pdf

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.Collator

object SahlUnionApps {
    private const val ACTION = "com.sahl.action.UNION_APP"
    private const val LABEL = "com.sahl.union.short_label"
    private const val ORDER = "com.sahl.union.order"

    internal data class Entry(val pkg: String, val label: String, val order: Int, val intent: Intent)
    private data class Legacy(val pkg: String, val label: Int, val order: Int)

    private val legacy = listOf(
        Legacy("com.sahl.phone", R.string.union_phone, 10),
        Legacy("com.sahl.contacts", R.string.union_contacts, 20),
        Legacy("com.sahl.messages", R.string.union_messages, 30),
        Legacy("com.sahl.camera", R.string.union_camera, 40),
        Legacy("com.sahl.gallery", R.string.union_gallery, 50),
        Legacy("com.sahl.adhan", R.string.union_adhan, 60),
        Legacy("com.sahl.tasks", R.string.union_tasks, 70),
        Legacy("com.sahl.voice", R.string.union_voice, 75),
        Legacy("com.sahl.tools", R.string.union_tools, 80),
        Legacy("com.sahl.pdf", R.string.union_short_label, 90),
        Legacy("com.aly.sahlpdf", R.string.union_short_label, 90),
        Legacy("com.sahl.files", R.string.union_files, 100),
        Legacy("com.sahl.sync", R.string.union_sync, 110),
        Legacy("com.aly.sahlsync", R.string.union_sync, 110),
        Legacy("com.sahl.home", R.string.union_home, 120),
        Legacy("com.sahl.qibla", R.string.union_qibla, 130),
        Legacy("com.aly.trueqibla", R.string.union_qibla, 130)
    )

    @Suppress("DEPRECATION")
    internal fun discover(c: Context): List<Entry> {
        val pm = c.packageManager
        val locale = c.resources.configuration.locales[0]
        val query = Intent(ACTION).addCategory(Intent.CATEGORY_DEFAULT)
        val flags = PackageManager.GET_META_DATA or PackageManager.MATCH_DEFAULT_ONLY
        val found = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(flags.toLong()))
        } else {
            pm.queryIntentActivities(query, flags)
        }
        val entries = linkedMapOf<String, Entry>()
        for (result in found.sortedWith(compareBy({ it.activityInfo.packageName }, { it.activityInfo.name }))) {
            val info = result.activityInfo
            val pkg = info.packageName
            if (pkg == c.packageName || !info.exported || !info.enabled || pkg in entries) continue
            val known = legacy.firstOrNull { it.pkg == pkg }
            val metadata = info.metaData
            val labelId = metadata?.getInt(LABEL, 0) ?: 0
            val localized = if (labelId != 0) {
                runCatching {
                    val foreign = c.createPackageContext(pkg, 0)
                    val config = android.content.res.Configuration(foreign.resources.configuration)
                    config.setLocale(locale)
                    foreign.createConfigurationContext(config).getString(labelId)
                }.getOrNull()
            } else null
            val label = localized?.takeIf { it.isNotBlank() }
                ?: metadata?.getString(LABEL)?.takeIf { it.isNotBlank() }
                ?: known?.let { c.getString(it.label) }
                ?: result.loadLabel(pm).toString().removePrefix("Sahl ").removePrefix("سهل ")
            val order = metadata?.getInt(ORDER, known?.order ?: Int.MAX_VALUE)
                ?: known?.order ?: Int.MAX_VALUE
            entries[pkg] = Entry(pkg, label, order, Intent(query).setComponent(ComponentName(pkg, info.name)))
        }
        for (app in legacy) {
            if (app.pkg == c.packageName || app.pkg in entries) continue
            val launch = pm.getLaunchIntentForPackage(app.pkg) ?: pm.getLeanbackLaunchIntentForPackage(app.pkg) ?: continue
            entries[app.pkg] = Entry(app.pkg, c.getString(app.label), app.order, launch)
        }
        val collator = Collator.getInstance(locale)
        return entries.values.sortedWith(compareBy<Entry> { it.order }
            .thenComparator { a, b -> collator.compare(a.label, b.label) }
            .thenBy { it.pkg })
    }

    fun strip(c: Context, textColor: Int): View {
        val pm = c.packageManager
        val density = c.resources.displayMetrics.density
        fun dp(v: Float) = (v * density + 0.5f).toInt()
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10f), 0, dp(8f))
        }
        val entries = discover(c)
        if (entries.isEmpty()) {
            row.addView(TextView(c).apply {
                setText(R.string.union_empty)
                setTextColor(textColor)
                SahlUi.applyFont(this)
            })
        }
        for (entry in entries) {
            val item = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                minimumWidth = dp(72f)
                setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
                Ui.focusable(this, Color.TRANSPARENT, dp(14f).toFloat(), 0xFFD4A359.toInt())
                contentDescription = entry.label
                setOnClickListener {
                    try {
                        c.startActivity(Intent(entry.intent))
                    } catch (_: Exception) {
                        Toast.makeText(c, R.string.union_open_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            item.addView(ImageView(c).apply {
                background = GradientDrawable().apply {
                    setColor(0xFF0E4D3B.toInt())
                    cornerRadius = dp(14f).toFloat()
                    setStroke(dp(1.5f).coerceAtLeast(1), 0xFFD4A359.toInt())
                }
                setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                setImageDrawable(runCatching { pm.getApplicationIcon(entry.pkg) }.getOrElse { pm.defaultActivityIcon })
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(56f), dp(56f)))
            item.addView(TextView(c).apply {
                text = entry.label
                textSize = 12f
                setTextColor(textColor)
                gravity = Gravity.CENTER
                SahlUi.applyFont(this)
                setPadding(0, dp(4f), 0, 0)
            }, LinearLayout.LayoutParams(-2, -2))
            row.addView(item, LinearLayout.LayoutParams(-2, -2))
        }
        return HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }
}

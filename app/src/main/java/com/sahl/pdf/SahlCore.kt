package com.sahl.pdf

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsetsController
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

object SahlCore {
    const val UNION = "com.sahl.permission.UNION"

    fun catchCrashes(c: Context) {
        val app = c.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        if (prev is Handler) return
        Thread.setDefaultUncaughtExceptionHandler(Handler(app, prev))
    }

    /**
     * Enables explicit edge-to-edge drawing on API 30+ (and transparent bars on older APIs)
     * with automatic light/dark system bar icon contrast.
     */
    fun enableEdgeToEdge(activity: Activity, darkBars: Boolean? = null) {
        val pal = Palette(activity)
        val useDarkBars = darkBars ?: pal.dark
        if (Build.VERSION.SDK_INT >= 30) {
            activity.window.setDecorFitsSystemWindows(false)
            activity.window.decorView.post {
                val flags = if (useDarkBars) 0 else (
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    )
                activity.window.insetsController?.setSystemBarsAppearance(
                    flags,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                )
            }
        } else {
            @Suppress("DEPRECATION")
            var vis = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            if (!useDarkBars) {
                @Suppress("DEPRECATION")
                vis = vis or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                if (Build.VERSION.SDK_INT >= 27) {
                    @Suppress("DEPRECATION")
                    vis = vis or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                }
            }
            @Suppress("DEPRECATION")
            activity.window.decorView.systemUiVisibility = vis
        }
    }

    fun applySafeInsets(view: View, includeIme: Boolean = false) {
        val l = view.paddingLeft; val t = view.paddingTop; val r = view.paddingRight; val b = view.paddingBottom
        view.setOnApplyWindowInsetsListener { v, insets ->
            val (il, it, ir, ib) = if (Build.VERSION.SDK_INT >= 30) {
                val mask = android.view.WindowInsets.Type.systemBars() or
                    android.view.WindowInsets.Type.displayCutout() or
                    (if (includeIme) android.view.WindowInsets.Type.ime() else 0)
                val ins = insets.getInsets(mask)
                intArrayOf(ins.left, ins.top, ins.right, ins.bottom)
            } else {
                @Suppress("DEPRECATION")
                intArrayOf(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            v.setPadding(l + il, t + it, r + ir, b + ib)
            insets
        }
        view.requestApplyInsets()
    }

    private class Handler(val app: Context, val prev: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            try {
                val v = try { app.packageManager.getPackageInfo(app.packageName, 0).versionName } catch (_: Exception) { "?" }
                val log = "${app.packageName} v$v\n" + android.util.Log.getStackTraceString(e).take(6000)
                app.startActivity(
                    Intent(app, SahlCrashActivity::class.java)
                        .putExtra("log", log)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                )
                android.os.Process.killProcess(android.os.Process.myPid())
                System.exit(10)
            } catch (_: Exception) {
                prev?.uncaughtException(t, e)
            }
        }
    }
}

class SahlCrashActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.enableEdgeToEdge(this)
        val pal = Palette(this)
        fun dp(v: Number) = Ui.dp(this, v)

        val log = intent.getStringExtra("log") ?: getString(R.string.crash_no_report)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
            setPadding(dp(20), dp(16), dp(20), dp(20))
        }
        SahlCore.applySafeInsets(box)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(14))
        }
        header.addView(TextView(this).apply {
            text = getString(R.string.crash_report_title)
            textSize = 21f
            setTextColor(pal.text)
            SahlUi.applyFont(this, bold = true)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(SahlUi.pillButton(this, getString(R.string.crash_copy_report), pal.accent, pal.onAccent) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("crash", log))
            Toast.makeText(this@SahlCrashActivity, R.string.copied, Toast.LENGTH_SHORT).show()
        })
        box.addView(header)

        val logCard = ScrollView(this).apply {
            background = Ui.rounded(pal.card, dp(18).toFloat(), dp(1), pal.divider)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            addView(TextView(this@SahlCrashActivity).apply {
                text = log
                textSize = 11.5f
                typeface = Typeface.MONOSPACE
                setTextColor(pal.text)
                setTextIsSelectable(true)
            })
        }
        box.addView(logCard, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(box)
    }
}

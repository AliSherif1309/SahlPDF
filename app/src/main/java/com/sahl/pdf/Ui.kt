package com.sahl.pdf

import android.app.UiModeManager
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View

/** Sahl family colours backed by light/night colors.xml resources. */
class Palette(c: Context) {
    val dark = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val bg = c.getColor(R.color.sahl_bg)
    val card = c.getColor(R.color.sahl_card)
    val surfaceAlt = c.getColor(R.color.sahl_surface_alt)
    val text = c.getColor(R.color.sahl_text)
    val sub = c.getColor(R.color.sahl_sub)
    val divider = c.getColor(R.color.sahl_divider)
    val accent = c.getColor(R.color.sahl_emerald)
    val accentSoft = c.getColor(R.color.sahl_emerald_soft)
    val gold = c.getColor(R.color.sahl_gold)
    val danger = c.getColor(R.color.sahl_danger)
    val onAccent = c.getColor(R.color.sahl_on_accent)
}

object Ui {
    fun dp(c: Context, v: Number) = (v.toFloat() * c.resources.displayMetrics.density).toInt()

    fun isTv(c: Context) =
        c.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION

    fun isArabic(c: Context) = c.resources.configuration.locales[0].language == "ar"

    fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

    fun roundedCorners(color: Int, topRadius: Float, bottomRadius: Float, stroke: Int = 0, strokeColor: Int = 0) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadii = floatArrayOf(
                topRadius, topRadius,
                topRadius, topRadius,
                bottomRadius, bottomRadius,
                bottomRadius, bottomRadius,
            )
            if (stroke > 0) setStroke(stroke, strokeColor)
        }

    /** Background that shows a Material ripple on touch and a gold ring when focused (TV remote). */
    fun focusable(v: View, fill: Int, radius: Float, ring: Int, stroke: Int = 0, strokeColor: Int = 0) {
        val w = dp(v.context, 2)
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), rounded(fill, radius, w, ring))
            addState(intArrayOf(android.R.attr.state_pressed), rounded(fill, radius, w, ring))
            addState(intArrayOf(), rounded(fill, radius, stroke, strokeColor))
        }
        val rippleColor = Color.argb(44, Color.red(ring), Color.green(ring), Color.blue(ring))
        val mask = rounded(Color.WHITE, radius)
        v.background = RippleDrawable(ColorStateList.valueOf(rippleColor), states, mask)
        v.isFocusable = true
        v.isClickable = true
    }
}

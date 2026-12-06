package com.sahl.pdf

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.WeakHashMap
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-platform Material-inspired Sahl visual kit (zero AndroidX/Material dependencies).
 * Provides Thmanyah typography, responsive dialogs/bottom sheets, animated toggle rows,
 * custom emerald/gold slider, single-line status pills, and icon/pill buttons.
 */
object SahlUi {

    @Volatile private var cachedRegular: Typeface? = null
    @Volatile private var cachedBold: Typeface? = null
    @Volatile private var cachedItalic: Typeface? = null
    @Volatile private var cachedBoldItalic: Typeface? = null
    @Volatile private var fontLoaded = false

    private val openDialogs = WeakHashMap<Dialog, () -> Unit>()

    private fun ensureFonts(c: Context) {
        if (fontLoaded) return
        synchronized(this) {
            if (fontLoaded) return
            val base = try {
                c.resources.getFont(R.font.thmanyah)
            } catch (_: Throwable) {
                null
            }
            if (base != null) {
                cachedRegular = base
                cachedBold = try {
                    if (Build.VERSION.SDK_INT >= 28) Typeface.create(base, 700, false)
                    else Typeface.create(base, Typeface.BOLD)
                } catch (_: Throwable) {
                    Typeface.DEFAULT_BOLD
                }
                cachedItalic = try {
                    Typeface.create(base, Typeface.ITALIC)
                } catch (_: Throwable) {
                    Typeface.create(Typeface.DEFAULT, Typeface.ITALIC)
                }
                cachedBoldItalic = try {
                    Typeface.create(base, Typeface.BOLD_ITALIC)
                } catch (_: Throwable) {
                    Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
                }
            }
            fontLoaded = true
        }
    }

    fun font(c: Context, bold: Boolean = false, italic: Boolean = false): Typeface {
        ensureFonts(c)
        return when {
            bold && italic -> cachedBoldItalic ?: Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
            bold -> cachedBold ?: Typeface.DEFAULT_BOLD
            italic -> cachedItalic ?: Typeface.create(Typeface.DEFAULT, Typeface.ITALIC)
            else -> cachedRegular ?: Typeface.DEFAULT
        }
    }

    fun applyFont(tv: TextView, bold: Boolean = tv.typeface?.isBold == true, italic: Boolean = tv.typeface?.isItalic == true) {
        tv.typeface = font(tv.context, bold = bold, italic = italic)
    }

    fun applyFontTree(root: View) {
        if (root is TextView) {
            if (root.typeface != Typeface.MONOSPACE) {
                applyFont(root)
            }
        } else if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                applyFontTree(root.getChildAt(i))
            }
        }
    }

    /** Re-measures any currently showing SahlUi dialogs/sheets on orientation or window size change. */
    fun reconfigureOpenDialogs() {
        val callbacks = synchronized(openDialogs) { openDialogs.values.toList() }
        for (cb in callbacks) {
            try { cb() } catch (_: Throwable) { }
        }
    }

    private fun registerDialog(dlg: Dialog, relayout: () -> Unit, onDismissExtra: (() -> Unit)? = null) {
        synchronized(openDialogs) { openDialogs[dlg] = relayout }
        dlg.setOnDismissListener {
            synchronized(openDialogs) { openDialogs.remove(dlg) }
            onDismissExtra?.invoke()
        }
    }

    private fun applyDialogWindowSize(activity: Activity, dlg: Dialog, isSheet: Boolean) {
        val dm = activity.resources.displayMetrics
        val w = dm.widthPixels
        val maxW = Ui.dp(activity, if (isSheet) 560 else 460)
        val targetW = if (isSheet) min(w, maxW) else min((w * 0.90f).roundToInt(), maxW)
        dlg.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setDimAmount(0.54f)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setGravity(if (isSheet) Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL else Gravity.CENTER)
            setLayout(targetW, WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }

    /**
     * Rounded Sahl dialog with ScrollView-wrapped body, emerald primary & subtle secondary pills,
     * TV D-pad focusability, and responsive width that adapts on rotation.
     */
    fun sahlDialog(
        activity: Activity,
        title: String? = null,
        message: String? = null,
        content: View? = null,
        positiveText: String? = null,
        onPositive: (() -> Unit)? = null,
        negativeText: String? = null,
        onNegative: (() -> Unit)? = null,
        neutralText: String? = null,
        onNeutral: (() -> Unit)? = null,
        destructivePositive: Boolean = false,
        cancelable: Boolean = true,
        dismissOnPositive: Boolean = true,
        onCancel: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
    ): Dialog {
        val pal = Palette(activity)
        fun dp(v: Number) = Ui.dp(activity, v)

        val dlg = Dialog(activity)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(cancelable)
        dlg.setCanceledOnTouchOutside(cancelable)
        if (onCancel != null) dlg.setOnCancelListener { onCancel() }

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(pal.card, dp(22).toFloat(), dp(1), pal.divider)
            setPadding(dp(20), dp(18), dp(20), dp(16))
        }

        if (!title.isNullOrBlank()) {
            card.addView(TextView(activity).apply {
                text = title
                textSize = 18.5f
                setTextColor(pal.text)
                applyFont(this, bold = true)
                setPadding(0, 0, 0, dp(10))
            })
        }

        val bodyBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (!message.isNullOrBlank()) {
            bodyBox.addView(TextView(activity).apply {
                text = message
                textSize = 14.5f
                setTextColor(pal.sub)
                setLineSpacing(dp(3).toFloat(), 1.05f)
                applyFont(this)
                setPadding(0, 0, 0, if (content != null) dp(12) else dp(4))
            })
        }
        if (content != null) {
            bodyBox.addView(content, LinearLayout.LayoutParams(-1, -2))
        }

        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(bodyBox, FrameLayout.LayoutParams(-1, -2))
        }
        card.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        if (positiveText != null || negativeText != null || neutralText != null) {
            val btnRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setPadding(0, dp(14), 0, 0)
            }
            if (neutralText != null) {
                btnRow.addView(pillButton(activity, neutralText, pal.surfaceAlt, pal.text) {
                    dlg.dismiss()
                    onNeutral?.invoke()
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
            }
            if (negativeText != null) {
                btnRow.addView(pillButton(activity, negativeText, pal.surfaceAlt, pal.text) {
                    dlg.dismiss()
                    onNegative?.invoke()
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = if (positiveText != null) dp(8) else 0 })
            }
            if (positiveText != null) {
                val bg = if (destructivePositive) pal.danger else pal.accent
                btnRow.addView(pillButton(activity, positiveText, bg, pal.onAccent) {
                    if (dismissOnPositive) dlg.dismiss()
                    onPositive?.invoke()
                })
            }
            card.addView(btnRow)
        }

        val relayout = {
            applyDialogWindowSize(activity, dlg, isSheet = false)
            val maxBodyH = (activity.resources.displayMetrics.heightPixels * 0.62f).roundToInt()
            scroll.layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                // Constrain scroll height only when needed by measuring on layout
            }
            card.post {
                if (scroll.height > maxBodyH) {
                    scroll.layoutParams = LinearLayout.LayoutParams(-1, maxBodyH)
                }
            }
        }

        dlg.setContentView(card)
        registerDialog(dlg, relayout, onDismiss)
        dlg.show()
        relayout()
        return dlg
    }

    /**
     * Rounded Sahl bottom sheet with drag handle, optional title & close icon, ScrollView-wrapped
     * body with navigationBars() inset padding, and responsive width/height on rotation.
     */
    fun sahlBottomSheet(
        activity: Activity,
        title: String? = null,
        content: View,
        footer: View? = null,
        wrapInScroll: Boolean = true,
        maxHeightFraction: Float = 0.72f,
        onDismiss: (() -> Unit)? = null,
    ): Dialog {
        val pal = Palette(activity)
        fun dp(v: Number) = Ui.dp(activity, v)

        val dlg = Dialog(activity)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val sheet = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.roundedCorners(pal.card, dp(24).toFloat(), 0f, dp(1), pal.divider)
            setPadding(dp(18), dp(10), dp(18), dp(14))
        }

        val handle = View(activity).apply {
            background = Ui.rounded(pal.divider, dp(3).toFloat())
        }
        sheet.addView(handle, LinearLayout.LayoutParams(dp(38), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(10)
        })

        if (!title.isNullOrBlank()) {
            val hdr = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), 0, 0, dp(10))
            }
            hdr.addView(TextView(activity).apply {
                text = title
                textSize = 18f
                setTextColor(pal.text)
                applyFont(this, bold = true)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            hdr.addView(iconButton(
                activity,
                R.drawable.ic_close,
                activity.getString(android.R.string.cancel),
                pal.sub,
                Color.TRANSPARENT,
                sizeDp = 38,
                iconPaddingDp = 8,
            ) { dlg.dismiss() })
            sheet.addView(hdr)
        }

        val bodyContainer: View = if (wrapInScroll) {
            ScrollView(activity).apply {
                isVerticalScrollBarEnabled = true
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                addView(content, FrameLayout.LayoutParams(-1, -2))
            }
        } else {
            content
        }
        sheet.addView(bodyContainer, LinearLayout.LayoutParams(-1, -2))

        if (footer != null) {
            sheet.addView(footer, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }

        val baseBottom = dp(14)
        sheet.setOnApplyWindowInsetsListener { v, insets ->
            val navBottom = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.ime()).bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetBottom
            }
            v.setPadding(dp(18), dp(10), dp(18), baseBottom + navBottom)
            insets
        }

        val relayout = {
            applyDialogWindowSize(activity, dlg, isSheet = true)
            val dm = activity.resources.displayMetrics
            val isWide = dm.widthPixels > dp(560)
            sheet.background = Ui.roundedCorners(
                pal.card,
                dp(24).toFloat(),
                if (isWide) dp(24).toFloat() else 0f,
                dp(1),
                pal.divider,
            )
            val maxBodyH = (dm.heightPixels * maxHeightFraction).roundToInt()
            if (wrapInScroll) {
                bodyContainer.layoutParams = LinearLayout.LayoutParams(-1, -2)
                sheet.post {
                    if (bodyContainer.height > maxBodyH) {
                        bodyContainer.layoutParams = LinearLayout.LayoutParams(-1, maxBodyH)
                    }
                }
            } else {
                bodyContainer.layoutParams = LinearLayout.LayoutParams(-1, maxBodyH)
            }
        }

        dlg.setContentView(sheet)
        sheet.requestApplyInsets()
        registerDialog(dlg, relayout, onDismiss)
        dlg.show()
        relayout()
        return dlg
    }

    data class SheetItem(
        val label: String,
        val subtitle: String? = null,
        val checked: Boolean? = null,
        val onClick: () -> Unit,
    )

    /** Bottom sheet presenting selectable rows (single-choice or action list). */
    fun sahlChoiceSheet(
        activity: Activity,
        title: String,
        items: List<SheetItem>,
        selectedIndex: Int = -1,
    ): Dialog {
        val pal = Palette(activity)
        fun dp(v: Number) = Ui.dp(activity, v)
        var dlgRef: Dialog? = null

        val listBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        items.forEachIndexed { idx, item ->
            val isSelected = idx == selectedIndex
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                val fill = if (isSelected) pal.accentSoft else Color.TRANSPARENT
                Ui.focusable(this, fill, dp(14).toFloat(), pal.gold)
                setOnClickListener {
                    dlgRef?.dismiss()
                    item.onClick()
                }
            }

            val textCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }
            textCol.addView(TextView(activity).apply {
                text = item.label
                textSize = 15.5f
                setTextColor(if (isSelected) pal.accent else pal.text)
                applyFont(this, bold = isSelected)
            })
            if (!item.subtitle.isNullOrBlank()) {
                textCol.addView(TextView(activity).apply {
                    text = item.subtitle
                    textSize = 12.5f
                    setTextColor(pal.sub)
                    applyFont(this)
                    setPadding(0, dp(2), 0, 0)
                })
            }
            row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))

            val showCheck = item.checked != null || isSelected
            if (showCheck) {
                val on = item.checked ?: isSelected
                row.addView(checkBadge(activity, on), LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                    marginStart = dp(10)
                })
            }
            listBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(2) })
        }

        val dlg = sahlBottomSheet(activity, title = title, content = listBox)
        dlgRef = dlg
        return dlg
    }

    /** Crisp vector check badge for menus and selection lists. */
    fun checkBadge(c: Context, checked: Boolean): FrameLayout {
        val pal = Palette(c)
        val dp = { v: Number -> Ui.dp(c, v) }
        return FrameLayout(c).apply {
            background = Ui.rounded(
                if (checked) pal.accent else pal.surfaceAlt,
                dp(12).toFloat(),
                dp(1),
                if (checked) pal.accent else pal.divider,
            )
            addView(ImageView(c).apply {
                setImageResource(R.drawable.ic_check)
                setColorFilter(pal.onAccent)
                visibility = if (checked) View.VISIBLE else View.INVISIBLE
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }, FrameLayout.LayoutParams(-1, -1))
        }
    }

    fun updateCheckBadge(badge: FrameLayout, checked: Boolean) {
        val pal = Palette(badge.context)
        val dp = { v: Number -> Ui.dp(badge.context, v) }
        badge.background = Ui.rounded(
            if (checked) pal.accent else pal.surfaceAlt,
            dp(12).toFloat(),
            dp(1),
            if (checked) pal.accent else pal.divider,
        )
        (badge.getChildAt(0) as? ImageView)?.visibility = if (checked) View.VISIBLE else View.INVISIBLE
    }

    /** Single-line unclipped status pill (never wraps or ellipsizes). */
    fun statusPill(c: Context, label: String, bgColor: Int, textColor: Int, strokeColor: Int = 0): TextView {
        val dp = { v: Number -> Ui.dp(c, v) }
        return TextView(c).apply {
            text = label
            setTextColor(textColor)
            textSize = 12.5f
            isSingleLine = true
            maxLines = 1
            ellipsize = null
            gravity = Gravity.CENTER
            applyFont(this, bold = true)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = Ui.rounded(bgColor, dp(16).toFloat(), if (strokeColor != 0) dp(1) else 0, strokeColor)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
    }

    /** Pill button with Thmanyah font and focusable ripple background. */
    fun pillButton(
        c: Context,
        label: String,
        bgColor: Int,
        fgColor: Int,
        strokeColor: Int = 0,
        click: () -> Unit,
    ): TextView {
        val pal = Palette(c)
        val dp = { v: Number -> Ui.dp(c, v) }
        return TextView(c).apply {
            text = label
            setTextColor(fgColor)
            textSize = 14f
            gravity = Gravity.CENTER
            applyFont(this, bold = true)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            Ui.focusable(this, bgColor, dp(16).toFloat(), pal.gold, if (strokeColor != 0) dp(1) else 0, strokeColor)
            setOnClickListener { click() }
        }
    }

    /** Icon + optional text pill button (replaces Unicode arrows/rotate/plus glyphs in toolbars). */
    fun iconPillButton(
        c: Context,
        drawableRes: Int,
        label: String? = null,
        contentDesc: String,
        bgColor: Int,
        fgColor: Int,
        strokeColor: Int = 0,
        iconSizeDp: Int = 18,
        click: () -> Unit,
    ): LinearLayout {
        val pal = Palette(c)
        val dp = { v: Number -> Ui.dp(c, v) }
        return LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            contentDescription = contentDesc
            setPadding(dp(12), dp(9), dp(12), dp(9))
            Ui.focusable(this, bgColor, dp(14).toFloat(), pal.gold, if (strokeColor != 0) dp(1) else 0, strokeColor)
            addView(ImageView(c).apply {
                setImageResource(drawableRes)
                setColorFilter(fgColor)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(dp(iconSizeDp), dp(iconSizeDp)))
            if (!label.isNullOrBlank()) {
                addView(TextView(c).apply {
                    text = label
                    setTextColor(fgColor)
                    textSize = 13.5f
                    isSingleLine = true
                    maxLines = 1
                    applyFont(this, bold = true)
                    setPadding(dp(6), 0, 0, 0)
                })
            }
            setOnClickListener { click() }
        }
    }

    /** Crisp 24dp vector icon button with touch ripple and TV focus ring. */
    fun iconButton(
        c: Context,
        drawableRes: Int,
        contentDesc: String,
        tint: Int,
        bgColor: Int = Color.TRANSPARENT,
        sizeDp: Int = 40,
        iconPaddingDp: Int = 9,
        radiusDp: Int = 18,
        click: (View) -> Unit,
    ): ImageView {
        val pal = Palette(c)
        val dp = { v: Number -> Ui.dp(c, v) }
        return ImageView(c).apply {
            setImageResource(drawableRes)
            contentDescription = contentDesc
            setColorFilter(tint)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(iconPaddingDp), dp(iconPaddingDp), dp(iconPaddingDp), dp(iconPaddingDp))
            Ui.focusable(this, bgColor, dp(radiusDp).toFloat(), pal.gold)
            setOnClickListener(click)
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        }
    }

    /** Styled rounded text input for dialogs. */
    fun styledInput(
        c: Context,
        hintText: String,
        inputTypeFlags: Int = InputType.TYPE_CLASS_TEXT,
        initialText: String = "",
    ): EditText {
        val pal = Palette(c)
        val dp = { v: Number -> Ui.dp(c, v) }
        return EditText(c).apply {
            hint = hintText
            inputType = inputTypeFlags
            if (initialText.isNotEmpty()) {
                setText(initialText)
                setSelection(initialText.length)
            }
            setTextColor(pal.text)
            setHintTextColor(pal.sub)
            textSize = 15f
            applyFont(this)
            background = Ui.rounded(pal.surfaceAlt, dp(14).toFloat(), dp(1), pal.divider)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
    }

    /**
     * Custom animated emerald/gold pill toggle row.
     */
    class SahlToggleRow(
        context: Context,
        label: String,
        initialChecked: Boolean,
        private val onChanged: (Boolean) -> Unit,
    ) : LinearLayout(context) {

        private val pal = Palette(context)
        private val pill: TogglePill
        var isChecked: Boolean = initialChecked
            private set

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val dp = { v: Number -> Ui.dp(context, v) }
            setPadding(dp(4), dp(12), dp(4), dp(12))
            Ui.focusable(this, Color.TRANSPARENT, dp(14).toFloat(), pal.gold)

            addView(TextView(context).apply {
                text = label
                textSize = 15.5f
                setTextColor(pal.text)
                applyFont(this)
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12) })

            pill = TogglePill(context, initialChecked, pal)
            addView(pill, LayoutParams(dp(50), dp(28)))

            setOnClickListener {
                setChecked(!isChecked, animate = true)
                onChanged(isChecked)
            }
        }

        fun setChecked(checked: Boolean, animate: Boolean = true) {
            isChecked = checked
            pill.setChecked(checked, animate)
        }

        private class TogglePill(
            context: Context,
            checked: Boolean,
            private val pal: Palette,
        ) : View(context) {
            private var progress = if (checked) 1f else 0f
            private var animator: ValueAnimator? = null
            private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = Ui.dp(context, 1).toFloat()
            }
            private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            private val rect = RectF()

            fun setChecked(checked: Boolean, animate: Boolean) {
                val target = if (checked) 1f else 0f
                animator?.cancel()
                if (!animate) {
                    progress = target
                    invalidate()
                    return
                }
                animator = ValueAnimator.ofFloat(progress, target).apply {
                    duration = 180L
                    interpolator = DecelerateInterpolator()
                    addUpdateListener {
                        progress = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }

            override fun onDraw(canvas: Canvas) {
                val w = width.toFloat()
                val h = height.toFloat()
                val r = h / 2f
                val inset = borderPaint.strokeWidth / 2f
                rect.set(inset, inset, w - inset, h - inset)

                trackPaint.color = blendColor(pal.surfaceAlt, pal.accent, progress)
                canvas.drawRoundRect(rect, r, r, trackPaint)

                borderPaint.color = blendColor(pal.divider, pal.gold, progress)
                canvas.drawRoundRect(rect, r, r, borderPaint)

                val pad = h * 0.14f
                val thumbR = (h - pad * 2f) / 2f
                val isRtl = layoutDirection == LAYOUT_DIRECTION_RTL
                val startX = if (isRtl) w - pad - thumbR else pad + thumbR
                val endX = if (isRtl) pad + thumbR else w - pad - thumbR
                val cx = startX + (endX - startX) * progress
                thumbPaint.color = blendColor(pal.sub, pal.gold, progress)
                canvas.drawCircle(cx, h / 2f, thumbR, thumbPaint)
            }
        }
    }

    /**
     * Custom emerald/gold drawn page slider.
     */
    class SahlSlider(context: Context) : View(context) {

        interface OnChangeListener {
            fun onProgressChanged(progress: Int, fromUser: Boolean)
            fun onStartTracking()
            fun onStopTracking()
        }

        private val pal = Palette(context)
        private val trackInactivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#44FFFFFF")
        }
        private val trackActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.accent
        }
        private val thumbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.gold
        }
        private val thumbRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = Ui.dp(context, 2).toFloat()
        }
        private val trackRect = RectF()

        var max: Int = 100
            set(value) {
                field = value.coerceAtLeast(0)
                if (progress > field) progress = field
                invalidate()
            }

        var progress: Int = 0
            set(value) {
                val clamped = value.coerceIn(0, max)
                if (field != clamped) {
                    field = clamped
                    invalidate()
                }
            }

        var isTracking: Boolean = false
            private set

        private var listener: OnChangeListener? = null

        init {
            isFocusable = true
            isClickable = true
        }

        fun setOnChangeListener(l: OnChangeListener?) {
            listener = l
        }

        private fun progressForX(x: Float): Int {
            val pad = Ui.dp(context, 12).toFloat()
            val span = (width - pad * 2f).coerceAtLeast(1f)
            var frac = ((x - pad) / span).coerceIn(0f, 1f)
            if (layoutDirection == LAYOUT_DIRECTION_RTL) frac = 1f - frac
            return (frac * max).roundToInt().coerceIn(0, max)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (max <= 0) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    isTracking = true
                    isPressed = true
                    listener?.onStartTracking()
                    val next = progressForX(event.x)
                    if (next != progress) {
                        progress = next
                        listener?.onProgressChanged(progress, true)
                    } else {
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val next = progressForX(event.x)
                    if (next != progress) {
                        progress = next
                        listener?.onProgressChanged(progress, true)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isTracking = false
                    isPressed = false
                    listener?.onStopTracking()
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            if (max <= 0) return super.onKeyDown(keyCode, event)
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            val delta = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (rtl) -1 else 1
                KeyEvent.KEYCODE_DPAD_LEFT -> if (rtl) 1 else -1
                else -> 0
            }
            if (delta != 0) {
                val next = (progress + delta).coerceIn(0, max)
                if (next != progress) {
                    listener?.onStartTracking()
                    progress = next
                    listener?.onProgressChanged(progress, true)
                    listener?.onStopTracking()
                }
                return true
            }
            return super.onKeyDown(keyCode, event)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val pad = Ui.dp(context, 12).toFloat()
            val cy = h / 2f
            val trackH = Ui.dp(context, 4).toFloat()
            val r = trackH / 2f

            trackRect.set(pad, cy - r, w - pad, cy + r)
            canvas.drawRoundRect(trackRect, r, r, trackInactivePaint)

            val frac = if (max > 0) progress.toFloat() / max.toFloat() else 0f
            val isRtl = layoutDirection == LAYOUT_DIRECTION_RTL
            val thumbX = if (isRtl) (w - pad) - frac * (w - pad * 2f) else pad + frac * (w - pad * 2f)

            if (isRtl) {
                trackRect.set(thumbX, cy - r, w - pad, cy + r)
            } else {
                trackRect.set(pad, cy - r, thumbX, cy + r)
            }
            canvas.drawRoundRect(trackRect, r, r, trackActivePaint)

            val thumbR = Ui.dp(context, if (isTracking || isFocused) 9 else 7).toFloat()
            canvas.drawCircle(thumbX, cy, thumbR, thumbFillPaint)
            canvas.drawCircle(thumbX, cy, thumbR, thumbRingPaint)
        }
    }

    private fun blendColor(a: Int, b: Int, f: Float): Int {
        val inv = 1f - f
        return Color.argb(
            (Color.alpha(a) * inv + Color.alpha(b) * f).roundToInt(),
            (Color.red(a) * inv + Color.red(b) * f).roundToInt(),
            (Color.green(a) * inv + Color.green(b) * f).roundToInt(),
            (Color.blue(a) * inv + Color.blue(b) * f).roundToInt(),
        )
    }
}

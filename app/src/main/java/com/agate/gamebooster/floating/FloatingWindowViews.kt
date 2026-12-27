package com.agate.gamebooster.floating

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import com.agate.gamebooster.ui.theme.ThemeManager

/**
 * Dynamic Material 3 Dark palette resolved from [ThemeManager.buildM3DarkColorScheme].
 */
internal data class FloatingWindowPalette(
    val frameBg: Int,
    val headerBg: Int,
    val canvasBg: Int,
    val headerDivider: Int,
    val borderColor: Int,
    val borderHighlightColor: Int,
    val titleColor: Int,
    val subtitleColor: Int,
    val iconColor: Int,
    val closeIconColor: Int,
    val buttonPressedBg: Int,
    val resizeGripColor: Int,
    val bubbleBg: Int,
    val bubbleRingColor: Int
) {
    companion object {
        fun resolve(context: Context): FloatingWindowPalette {
            val sc = ThemeManager.buildM3DarkColorScheme(context, ThemeManager.currentColorMode)
            return FloatingWindowPalette(
                frameBg = sc.surfaceContainerLow.toArgb(),
                headerBg = sc.surfaceContainer.toArgb(),
                canvasBg = sc.surfaceContainerLowest.toArgb(),
                headerDivider = sc.outlineVariant.copy(alpha = 0.45f).toArgb(),
                borderColor = sc.primary.copy(alpha = 0.58f).toArgb(),
                borderHighlightColor = sc.primary.toArgb(),
                titleColor = sc.onSurface.toArgb(),
                subtitleColor = sc.onSurfaceVariant.toArgb(),
                iconColor = sc.onSurfaceVariant.toArgb(),
                closeIconColor = sc.error.toArgb(),
                buttonPressedBg = sc.surfaceContainerHighest.toArgb(),
                resizeGripColor = sc.primary.copy(alpha = 0.78f).toArgb(),
                bubbleBg = sc.surfaceContainerHigh.toArgb(),
                bubbleRingColor = sc.primary.toArgb()
            )
        }
    }
}

internal enum class HeaderActionKind(val description: String) {
    BACK("Back"),
    MINIMIZE("Minimize"),
    EXPAND("Expand to fullscreen"),
    CLOSE("Close floating window")
}

/**
 * Razor-sharp Canvas-drawn vector action button (`34dp x 34dp`) for the floating window header.
 */
@SuppressLint("ViewConstructor")
internal class HeaderActionIconView(
    context: Context,
    val kind: HeaderActionKind
) : View(context) {

    private val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.85f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val path = Path()

    private var normalColor: Int = Color.WHITE
    private var pressedBgColor: Int = Color.DKGRAY
    private var isTouchPressed: Boolean = false

    init {
        contentDescription = kind.description
        isClickable = true
        isFocusable = false
    }

    fun applyColors(iconColor: Int, pressedBg: Int) {
        normalColor = iconColor
        pressedBgColor = pressedBg
        strokePaint.color = iconColor
        bgPaint.color = pressedBg
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isTouchPressed = true
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isTouchPressed = false
                invalidate()
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val minDim = minOf(width, height).toFloat()
        if (minDim <= 0f) return

        if (isTouchPressed) {
            canvas.drawCircle(cx, cy, minDim * 0.41f, bgPaint)
        }

        val r = minDim * 0.21f
        strokePaint.color = normalColor
        path.reset()

        when (kind) {
            HeaderActionKind.BACK -> {
                // Crisp left arrow (<-)
                path.moveTo(cx + r * 0.95f, cy)
                path.lineTo(cx - r * 0.85f, cy)
                path.moveTo(cx - r * 0.15f, cy - r * 0.78f)
                path.lineTo(cx - r * 0.92f, cy)
                path.lineTo(cx - r * 0.15f, cy + r * 0.78f)
                canvas.drawPath(path, strokePaint)
            }
            HeaderActionKind.MINIMIZE -> {
                // Clean centered horizontal dash (-)
                canvas.drawLine(cx - r * 0.9f, cy, cx + r * 0.9f, cy, strokePaint)
            }
            HeaderActionKind.EXPAND -> {
                // Crisp opposite corner arrows (diagonal expand)
                // Top-right corner
                path.moveTo(cx + r * 0.15f, cy - r * 0.85f)
                path.lineTo(cx + r * 0.85f, cy - r * 0.85f)
                path.lineTo(cx + r * 0.85f, cy - r * 0.15f)
                path.moveTo(cx + r * 0.80f, cy - r * 0.80f)
                path.lineTo(cx + r * 0.15f, cy - r * 0.15f)
                // Bottom-left corner
                path.moveTo(cx - r * 0.15f, cy + r * 0.85f)
                path.lineTo(cx - r * 0.85f, cy + r * 0.85f)
                path.lineTo(cx - r * 0.85f, cy + r * 0.15f)
                path.moveTo(cx - r * 0.80f, cy + r * 0.80f)
                path.lineTo(cx - r * 0.15f, cy + r * 0.15f)
                canvas.drawPath(path, strokePaint)
            }
            HeaderActionKind.CLOSE -> {
                // Symmetrical cross (X)
                val d = r * 0.78f
                canvas.drawLine(cx - d, cy - d, cx + d, cy + d, strokePaint)
                canvas.drawLine(cx + d, cy - d, cx - d, cy + d, strokePaint)
            }
        }
    }
}

/**
 * Visible subtle bottom-right corner resize grip (`28dp x 28dp`) styled like Mi-Freeform.
 */
internal class ResizeCornerHandleView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val arcBounds = RectF()

    init {
        contentDescription = "Resize floating window"
    }

    fun applyColor(primaryAccent: Int) {
        arcPaint.color = primaryAccent
        val alpha = ((Color.alpha(primaryAccent) * 0.65f).toInt()).coerceIn(60, 255)
        gripPaint.color = (primaryAccent and 0x00FFFFFF) or (alpha shl 24)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val inset = 4.5f * density
        val radius = 12f * density
        arcBounds.set(
            w - inset - radius * 2f,
            h - inset - radius * 2f,
            w - inset,
            h - inset
        )
        // Curved bottom-right corner highlight matching the 18dp frame
        canvas.drawArc(arcBounds, 8f, 74f, false, arcPaint)

        // Subtle inner diagonal resize tick
        val tickInset = 10.5f * density
        val tickSpan = 6.5f * density
        canvas.drawLine(
            w - tickInset - tickSpan,
            h - tickInset,
            w - tickInset,
            h - tickInset - tickSpan,
            gripPaint
        )
    }
}

/**
 * Holds references to the assembled floating window Android Views for clean styling and updates.
 */
internal class FloatingWindowViewHolder(
    val rootFrame: FrameLayout,
    val headerBar: LinearLayout,
    val appIconView: ImageView,
    val appTitleView: TextView,
    val backButton: HeaderActionIconView,
    val minimizeButton: HeaderActionIconView,
    val expandButton: HeaderActionIconView,
    val closeButton: HeaderActionIconView,
    val headerDivider: View,
    val surfaceContainer: FrameLayout,
    val textureView: TextureView,
    val loadingOverlay: LinearLayout,
    val loadingIconView: ImageView,
    val loadingLabelView: TextView,
    val resizeHandle: ResizeCornerHandleView,
    val borderOverlay: View,
    private val cornerRadiusPx: Float,
    private val borderWidthPx: Int
) {
    private val rootBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = cornerRadiusPx
    }
    private val borderDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = cornerRadiusPx
        setColor(Color.TRANSPARENT)
    }

    private var currentPalette: FloatingWindowPalette? = null

    init {
        rootFrame.background = rootBg
        borderOverlay.background = borderDrawable
    }

    fun applyPalette(palette: FloatingWindowPalette, highlightBorder: Boolean = false) {
        currentPalette = palette
        rootBg.setColor(palette.frameBg)
        headerBar.setBackgroundColor(palette.headerBg)
        headerDivider.setBackgroundColor(palette.headerDivider)
        surfaceContainer.setBackgroundColor(palette.canvasBg)
        loadingOverlay.setBackgroundColor(palette.canvasBg)
        appTitleView.setTextColor(palette.titleColor)
        loadingLabelView.setTextColor(palette.subtitleColor)

        backButton.applyColors(palette.iconColor, palette.buttonPressedBg)
        minimizeButton.applyColors(palette.iconColor, palette.buttonPressedBg)
        expandButton.applyColors(palette.iconColor, palette.buttonPressedBg)
        closeButton.applyColors(palette.closeIconColor, palette.buttonPressedBg)
        resizeHandle.applyColor(palette.resizeGripColor)

        setBorderHighlighted(highlightBorder)
    }

    fun setBorderHighlighted(highlighted: Boolean) {
        val p = currentPalette ?: return
        borderDrawable.setStroke(
            borderWidthPx,
            if (highlighted) p.borderHighlightColor else p.borderColor
        )
        borderOverlay.invalidate()
    }

    fun bindAppInfo(label: String, icon: Drawable?) {
        appTitleView.text = label
        loadingLabelView.text = "Launching $label..."
        if (icon != null) {
            appIconView.setImageDrawable(icon)
            appIconView.visibility = View.VISIBLE
            loadingIconView.setImageDrawable(icon.constantState?.newDrawable()?.mutate() ?: icon)
            loadingIconView.visibility = View.VISIBLE
        } else {
            appIconView.visibility = View.GONE
            loadingIconView.visibility = View.GONE
        }
    }

    companion object {
        @SuppressLint("RtlHardcoded")
        fun build(context: Context): FloatingWindowViewHolder {
            val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
            fun dp(v: Float): Int = FloatingWindowLayoutMath.dpToPx(v, density)

            val cornerRadiusPx = FloatingWindowLayoutMath.WINDOW_CORNER_RADIUS_DP * density
            val borderWidthPx = dp(1.5f).coerceAtLeast(1)
            val headerH = FloatingWindowLayoutMath.headerHeightPx(density)
            val buttonSize = dp(34f).coerceAtLeast(1)

            val rootFrame = FrameLayout(context).apply {
                elevation = 14f * density
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, cornerRadiusPx)
                    }
                }
                clipToOutline = true
            }

            val column = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }

            val headerBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), 0, dp(4f), 0)
            }

            val iconCornerPx = 5f * density
            val appIconView = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, iconCornerPx)
                    }
                }
                clipToOutline = true
            }
            headerBar.addView(appIconView, LinearLayout.LayoutParams(dp(20f), dp(20f)))

            val appTitleView = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
            headerBar.addView(
                appTitleView,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(8f)
                    marginEnd = dp(4f)
                }
            )

            val backButton = HeaderActionIconView(context, HeaderActionKind.BACK)
            val minimizeButton = HeaderActionIconView(context, HeaderActionKind.MINIMIZE)
            val expandButton = HeaderActionIconView(context, HeaderActionKind.EXPAND)
            val closeButton = HeaderActionIconView(context, HeaderActionKind.CLOSE)

            headerBar.addView(backButton, LinearLayout.LayoutParams(buttonSize, buttonSize))
            headerBar.addView(minimizeButton, LinearLayout.LayoutParams(buttonSize, buttonSize))
            headerBar.addView(expandButton, LinearLayout.LayoutParams(buttonSize, buttonSize))
            headerBar.addView(closeButton, LinearLayout.LayoutParams(buttonSize, buttonSize))

            column.addView(headerBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, headerH))

            val headerDivider = View(context)
            column.addView(headerDivider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))

            val surfaceContainer = FrameLayout(context)
            val textureView = TextureView(context).apply {
                isOpaque = true
            }
            surfaceContainer.addView(
                textureView,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )

            val loadingOverlay = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
            }
            val loadingIconView = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                val bigCorner = 12f * density
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, bigCorner)
                    }
                }
                clipToOutline = true
            }
            val loadingLabelView = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            loadingOverlay.addView(loadingIconView, LinearLayout.LayoutParams(dp(44f), dp(44f)))
            loadingOverlay.addView(
                loadingLabelView,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10f)
                }
            )
            surfaceContainer.addView(
                loadingOverlay,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )

            val resizeHandle = ResizeCornerHandleView(context)
            val handleSize = dp(28f).coerceAtLeast(1)
            surfaceContainer.addView(
                resizeHandle,
                FrameLayout.LayoutParams(handleSize, handleSize, Gravity.BOTTOM or Gravity.RIGHT)
            )

            column.addView(
                surfaceContainer,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            )

            rootFrame.addView(
                column,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )

            // Crisp non-interactive border rendered above TextureView so rounded frame edges stay sharp
            val borderOverlay = View(context).apply {
                isClickable = false
                isFocusable = false
            }
            rootFrame.addView(
                borderOverlay,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )

            return FloatingWindowViewHolder(
                rootFrame = rootFrame,
                headerBar = headerBar,
                appIconView = appIconView,
                appTitleView = appTitleView,
                backButton = backButton,
                minimizeButton = minimizeButton,
                expandButton = expandButton,
                closeButton = closeButton,
                headerDivider = headerDivider,
                surfaceContainer = surfaceContainer,
                textureView = textureView,
                loadingOverlay = loadingOverlay,
                loadingIconView = loadingIconView,
                loadingLabelView = loadingLabelView,
                resizeHandle = resizeHandle,
                borderOverlay = borderOverlay,
                cornerRadiusPx = cornerRadiusPx,
                borderWidthPx = borderWidthPx
            )
        }
    }
}

/**
 * Compact draggable `52dp` circular minimized Floating Bubble showing the app icon + M3 primary ring.
 */
internal class FloatingBubbleViewHolder(
    val rootBubble: FrameLayout,
    val iconView: ImageView,
    private val ringStrokePx: Int
) {
    private val circleBg = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
    }

    init {
        rootBubble.background = circleBg
    }

    fun applyPalette(palette: FloatingWindowPalette) {
        circleBg.setColor(palette.bubbleBg)
        circleBg.setStroke(ringStrokePx, palette.bubbleRingColor)
        rootBubble.invalidate()
    }

    fun bindIcon(icon: Drawable?) {
        if (icon != null) {
            iconView.setImageDrawable(icon.constantState?.newDrawable()?.mutate() ?: icon)
            iconView.visibility = View.VISIBLE
        } else {
            iconView.visibility = View.GONE
        }
    }

    companion object {
        fun build(context: Context): FloatingBubbleViewHolder {
            val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
            fun dp(v: Float): Int = FloatingWindowLayoutMath.dpToPx(v, density)

            val bubbleSize = FloatingWindowLayoutMath.bubbleSizePx(density)
            val iconSize = dp(30f).coerceAtLeast(1)
            val ringStrokePx = dp(2f).coerceAtLeast(1)

            val rootBubble = FrameLayout(context).apply {
                elevation = 10f * density
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setOval(0, 0, view.width, view.height)
                    }
                }
                clipToOutline = true
                minimumWidth = bubbleSize
                minimumHeight = bubbleSize
            }

            val iconView = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setOval(0, 0, view.width, view.height)
                    }
                }
                clipToOutline = true
            }
            rootBubble.addView(iconView, FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER))

            return FloatingBubbleViewHolder(
                rootBubble = rootBubble,
                iconView = iconView,
                ringStrokePx = ringStrokePx
            )
        }
    }
}

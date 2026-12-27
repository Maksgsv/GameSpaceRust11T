package com.agate.gamebooster.mapping

import com.agate.gamebooster.nativecore.RustCore

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

@SuppressLint("SetTextI18n")
object MappingEditorUi {

    private const val COL_MINT = 0xFF98F5C8.toInt()
    private const val COL_AMBER = 0xFFFFCA28.toInt()
    private const val COL_DARK_TEXT = 0xFF082115.toInt()
    private const val COL_TEXT_PRIMARY = 0xFFF0F7F3.toInt()
    private const val COL_TEXT_SOFT = 0xFFE4F2EA.toInt()
    private const val COL_TEXT_MUTED = 0xFFC5D6CD.toInt()
    private const val COL_HINT = 0xFF687A70.toInt()
    private const val COL_SURFACE = 0xF5111814.toInt()
    private const val COL_PANEL_BG = 0xFC111814.toInt()
    private const val COL_BTN_DARK = 0xFF1B241F.toInt()
    private const val COL_BTN_ACCENT = 0xFF1E3327.toInt()
    private const val COL_INPUT_BG = 0xFF19231E.toInt()
    private const val COL_DANGER_BG = 0xFF2E1718.toInt()
    private const val COL_DANGER_FG = 0xFFFFB4AB.toInt()
    private const val COL_DANGER_STROKE = 0x66FF8A80
    private const val COL_STROKE_DEFAULT = 0x44A8D8B9
    private const val COL_STROKE_MINT = 0x7798F5C8
    private const val COL_APPEARANCE_BG = 0xFF151E19.toInt()
    private const val COL_APPEARANCE_STROKE = 0x3398F5C8
    private const val COL_SEEK_TRACK_BG = 0xFF2B3A32.toInt()

    internal const val TRIGGER_SIZE_STEP_DP = 4f
    internal const val TRIGGER_OPACITY_STEP_PCT = 5
    internal const val TRIGGER_OPACITY_MIN_PCT = 18
    internal const val TRIGGER_OPACITY_MAX_PCT = 100
    internal const val TRIGGER_SIZE_SEEK_MAX = 152
    internal const val TRIGGER_OPACITY_SEEK_MAX = 82

    internal fun triggerSizeDpToSeekProgress(sizeDp: Float): Int =
        (MappingNodeConfig.clampTriggerSizeDp(sizeDp) - MappingNodeConfig.MIN_TRIGGER_SIZE_DP)
            .roundToInt()
            .coerceIn(0, TRIGGER_SIZE_SEEK_MAX)

    internal fun seekProgressToTriggerSizeDp(progress: Int): Float =
        (MappingNodeConfig.MIN_TRIGGER_SIZE_DP + progress.coerceIn(0, TRIGGER_SIZE_SEEK_MAX))
            .coerceIn(MappingNodeConfig.MIN_TRIGGER_SIZE_DP, MappingNodeConfig.MAX_TRIGGER_SIZE_DP)

    internal fun triggerOpacityToPercent(opacity: Float): Int =
        (MappingNodeConfig.clampTriggerOpacity(opacity) * 100f)
            .roundToInt()
            .coerceIn(TRIGGER_OPACITY_MIN_PCT, TRIGGER_OPACITY_MAX_PCT)

    internal fun triggerOpacityPercentToFloat(pct: Int): Float =
        (pct.coerceIn(TRIGGER_OPACITY_MIN_PCT, TRIGGER_OPACITY_MAX_PCT) / 100f)
            .coerceIn(MappingNodeConfig.MIN_TRIGGER_OPACITY, MappingNodeConfig.MAX_TRIGGER_OPACITY)

    private class MaxHeightScrollView(
        context: Context,
        private val maxHeightPx: Int
    ) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val capped = if (maxHeightPx > 0) {
                MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            } else {
                heightMeasureSpec
            }
            super.onMeasure(widthMeasureSpec, capped)
        }
    }

    private fun safeFinite(v: Float, fallback: Float): Float = if (v.isFinite()) v else fallback

    internal fun sanitizeLoopCount(raw: String?): Int =
        if (RustCore.isLoaded) RustCore.nativeMappingSanitizeLoopCount(raw ?: "") else -1

    internal fun clampCoordPx(value: Int, boundPx: Int): Int =
        if (RustCore.isLoaded) RustCore.nativeMappingClampCoordPx(value, boundPx)
        else value.coerceIn(0, (boundPx - 1).coerceAtLeast(0))

    internal fun offsetCoordPx(base: Int, delta: Int, boundPx: Int): Int =
        if (RustCore.isLoaded) RustCore.nativeMappingOffsetCoordPx(base, delta, boundPx)
        else (base.toLong() + delta.toLong()).coerceIn(0L, (boundPx - 1).coerceAtLeast(0).toLong()).toInt()

    private fun normToCoordPx(norm: Float, boundPx: Int): Int =
        clampCoordPx((safeFinite(norm, 0.5f).coerceIn(0f, 1f) * boundPx).roundToInt(), boundPx)

    private fun parseCoordField(field: EditText, fallback: Int, boundPx: Int): Int =
        clampCoordPx(field.text.toString().toIntOrNull() ?: fallback, boundPx)

    private fun EditText.setTextIfChanged(value: String) {
        if (text?.toString() != value) setText(value)
    }

    private fun TextView.setLabelIfChanged(value: String) {
        if (text?.toString() != value) text = value
    }

    private fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics).toInt()

    private fun roundedBg(fillColor: Int, strokeColor: Int, radiusDp: Float, context: Context): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, radiusDp).toFloat()
            setColor(fillColor)
            setStroke(dp(context, 1f), strokeColor)
        }

    private fun linear(
        context: Context,
        vertical: Boolean = false,
        gravity: Int = Gravity.NO_GRAVITY,
        padHDp: Float = 0f,
        padVDp: Float = 0f,
        bg: GradientDrawable? = null
    ): LinearLayout = LinearLayout(context).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (gravity != Gravity.NO_GRAVITY) this.gravity = gravity
        if (padHDp > 0f || padVDp > 0f) {
            val ph = dp(context, padHDp)
            val pv = dp(context, padVDp)
            setPadding(ph, pv, ph, pv)
        }
        if (bg != null) background = bg
    }

    private fun lp(
        context: Context,
        w: Int = LinearLayout.LayoutParams.WRAP_CONTENT,
        h: Int = LinearLayout.LayoutParams.WRAP_CONTENT,
        weight: Float = 0f,
        leftDp: Float = 0f,
        topDp: Float = 0f,
        rightDp: Float = 0f,
        bottomDp: Float = 0f,
        gravity: Int = -1
    ): LinearLayout.LayoutParams = LinearLayout.LayoutParams(w, h, weight).apply {
        setMargins(dp(context, leftDp), dp(context, topDp), dp(context, rightDp), dp(context, bottomDp))
        if (gravity != -1) this.gravity = gravity
    }

    private fun makeText(
        context: Context,
        text: String,
        color: Int,
        sp: Float,
        bold: Boolean = false,
        mono: Boolean = false
    ): TextView = TextView(context).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = when {
            mono && bold -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            mono -> Typeface.MONOSPACE
            bold -> Typeface.DEFAULT_BOLD
            else -> typeface
        }
    }

    private fun makePillButton(
        context: Context,
        text: String,
        fillColor: Int,
        textColor: Int,
        strokeColor: Int = COL_STROKE_DEFAULT,
        horizontalPadDp: Float = 10f,
        verticalPadDp: Float = 6f,
        onClick: () -> Unit
    ): TextView {
        val padH = dp(context, horizontalPadDp)
        val padV = dp(context, verticalPadDp)
        return makeText(context, text, textColor, 11f, bold = true).apply {
            setPadding(padH, padV, padH, padV)
            gravity = Gravity.CENTER
            background = roundedBg(fillColor, strokeColor, 12f, context)
            setOnClickListener { onClick() }
        }
    }

    private fun makeNumericInput(
        context: Context,
        initialValue: Int,
        hintText: String,
        widthDp: Float = 46f,
        allowSigned: Boolean = false
    ): EditText = EditText(context).apply {
        setText(initialValue.toString())
        hint = hintText
        setHintTextColor(COL_HINT)
        setTextColor(COL_TEXT_PRIMARY)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        typeface = Typeface.MONOSPACE
        inputType = if (allowSigned) {
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
        } else {
            InputType.TYPE_CLASS_NUMBER
        }
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        gravity = Gravity.CENTER
        isSingleLine = true
        val p = dp(context, 4f)
        setPadding(p, p, p, p)
        background = roundedBg(COL_INPUT_BG, 0x55A8D8B9, 8f, context)
        layoutParams = LinearLayout.LayoutParams(dp(context, widthDp), dp(context, 28f))
    }

    fun buildTopEditToolbar(
        context: Context,
        targetPreviewInPlay: Boolean,
        onToggleTargetPreview: () -> Unit,
        onAddMode: (ActionMode) -> Unit,
        onClearAll: () -> Unit,
        onDoneEdit: () -> Unit
    ): LinearLayout {
        val wrapper = linear(context, vertical = true, gravity = Gravity.CENTER_HORIZONTAL).apply {
            elevation = dp(context, 24f).toFloat()
        }
        val bar = linear(
            context,
            gravity = Gravity.CENTER_VERTICAL,
            padHDp = 10f,
            padVDp = 6f,
            bg = roundedBg(COL_SURFACE, COL_STROKE_MINT, 20f, context)
        ).apply { elevation = dp(context, 24f).toFloat() }

        val addPalette = linear(
            context,
            gravity = Gravity.CENTER_VERTICAL,
            padHDp = 8f,
            padVDp = 6f,
            bg = roundedBg(COL_SURFACE, 0x6698F5C8, 16f, context)
        ).apply {
            visibility = View.GONE
            elevation = dp(context, 24f).toFloat()
        }

        ActionMode.entries.forEachIndexed { i, mode ->
            val chip = makePillButton(context, "+ ${mode.shortLabel}", 0xFF1C2721.toInt(), COL_TEXT_SOFT) {
                addPalette.visibility = View.GONE
                onAddMode(mode)
            }
            addPalette.addView(chip, lp(context, leftDp = if (i > 0) 6f else 0f))
        }

        val previewBtn = makePillButton(
            context,
            if (targetPreviewInPlay) "Targets: On" else "Targets: Off",
            if (targetPreviewInPlay) 0xFF20382C.toInt() else 0xFF19221D.toInt(),
            if (targetPreviewInPlay) COL_MINT else 0xFFB9C9C0.toInt()
        ) { onToggleTargetPreview() }
        bar.addView(previewBtn)

        val addToggleBtn = makePillButton(context, "+ Add", COL_BTN_ACCENT, COL_MINT, COL_STROKE_MINT) {
            addPalette.visibility = if (addPalette.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        bar.addView(addToggleBtn, lp(context, leftDp = 6f, rightDp = 6f))

        var clearConfirmPending = false
        lateinit var clearBtn: TextView
        val resetClearRunnable = Runnable {
            clearConfirmPending = false
            clearBtn.text = "Clear"
        }
        clearBtn = makePillButton(context, "Clear", COL_DANGER_BG, COL_DANGER_FG, COL_DANGER_STROKE) {
            if (!clearConfirmPending) {
                clearConfirmPending = true
                clearBtn.text = "Confirm?"
                clearBtn.removeCallbacks(resetClearRunnable)
                clearBtn.postDelayed(resetClearRunnable, 3000L)
            } else {
                clearConfirmPending = false
                clearBtn.removeCallbacks(resetClearRunnable)
                clearBtn.text = "Clear"
                onClearAll()
            }
        }
        clearBtn.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                clearConfirmPending = false
                v.removeCallbacks(resetClearRunnable)
                clearBtn.text = "Clear"
            }
        })
        bar.addView(clearBtn, lp(context, rightDp = 6f))
        bar.addView(makePillButton(context, "Done", COL_MINT, COL_DARK_TEXT, COL_MINT) { onDoneEdit() })

        wrapper.addView(bar, lp(context, gravity = Gravity.CENTER_HORIZONTAL))
        wrapper.addView(addPalette, lp(context, topDp = 6f, gravity = Gravity.CENTER_HORIZONTAL))
        return wrapper
    }

    @SuppressLint("ClickableViewAccessibility")
    fun buildMovableNodePanel(
        context: Context,
        node: MappingNodeConfig,
        screenW: Int,
        screenH: Int,
        profileW: Int = screenW,
        profileH: Int = screenH,
        pickCoordPx: Pair<Int, Int>,
        liveMacroTextOverride: String?,
        onMacroScriptEdited: (nodeId: String, nextScript: String, parsed: MacroPreview) -> Unit,
        onUpdateNode: (nodeId: String, transform: (MappingNodeConfig) -> MappingNodeConfig) -> Unit,
        onDeleteNode: (String) -> Unit,
        onDonePanel: () -> Unit,
        onPanelDragged: (leftMarginPx: Int, topMarginPx: Int) -> Unit,
        onPickCoordUpdaterReady: (((Int, Int) -> Unit) -> Unit)? = null,
        onNodeCoordsUpdaterReady: (((MappingNodeConfig) -> Unit) -> Unit)? = null
    ): View {
        val isMacro = node.mode == ActionMode.MULTI_TOUCH_MACRO
        val safeProfileW = profileW.coerceAtLeast(1)
        val safeProfileH = profileH.coerceAtLeast(1)
        val panelWidthPx = dp(context, if (isMacro) 338f else 284f)
            .coerceAtMost((screenW - dp(context, 16f)).coerceAtLeast(dp(context, 220f)))
        val maxBodyHeightPx = (screenH - dp(context, 130f)).coerceAtLeast(dp(context, 210f))

        val container = linear(context, vertical = true, bg = roundedBg(COL_PANEL_BG, 0xAA98F5C8.toInt(), 18f, context)).apply {
            val pad = dp(context, 12f)
            setPadding(pad, dp(context, 10f), pad, pad)
            elevation = dp(context, 10f).toFloat()
        }

        val headerRow = linear(context, gravity = Gravity.CENTER_VERTICAL).apply {
            setPadding(0, 0, 0, dp(context, 8f))
        }
        val clampedPickX = clampCoordPx(pickCoordPx.first, safeProfileW)
        val clampedPickY = clampCoordPx(pickCoordPx.second, safeProfileH)
        val titleText = if (isMacro) {
            String.format(Locale.US, "%s · X:%d Y:%d", node.label, clampedPickX, clampedPickY)
        } else {
            "${node.label} · ${node.mode.displayName}"
        }
        val headerLabel = makeText(context, titleText, COL_TEXT_PRIMARY, 12.5f, bold = true)
        headerRow.addView(headerLabel, lp(context, 0, weight = 1f))

        val doneColor = if (isMacro) COL_AMBER else COL_MINT
        headerRow.addView(
            makePillButton(context, "Done", doneColor, 0xFF101814.toInt(), doneColor, 14f, 5f) { onDonePanel() }
        )
        container.addView(headerRow)
        container.addView(
            View(context).apply { setBackgroundColor(0x2A98F5C8) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 1f))
        )

        val bodyLayout = linear(context, vertical = true).apply { setPadding(0, dp(context, 8f), 0, 0) }
        val nodeId = node.id

        fun formatTargetCoord(t: TargetPoint?): String = String.format(
            Locale.US,
            "Target Coordinate: X:%d Y:%d",
            normToCoordPx(t?.x ?: 0.5f, screenW),
            normToCoordPx(t?.y ?: 0.5f, screenH)
        )

        fun addLiveTargetLine() {
            val line = makeInfoLine(context, formatTargetCoord(node.targets.firstOrNull()))
            bodyLayout.addView(line)
            onNodeCoordsUpdaterReady?.invoke { live -> line.setLabelIfChanged(formatTargetCoord(live.targets.firstOrNull())) }
        }

        when (node.mode) {
            ActionMode.TOUCH_REMAP -> addLiveTargetLine()

            ActionMode.MULTIPLY -> {
                addLiveTargetLine()
                bodyLayout.addView(
                    buildTimingStepperRow(
                        context = context,
                        label = String.format(Locale.US, "Repeat Interval: %d ms", node.rapidFireIntervalMs),
                        currentValue = node.rapidFireIntervalMs,
                        presets = listOf(40L, 80L, 140L, 250L),
                        onDelta = { delta ->
                            onUpdateNode(nodeId) { cur ->
                                cur.copy(
                                    rapidFireIntervalMs = (cur.rapidFireIntervalMs + delta).coerceIn(
                                        MappingNodeConfig.MIN_RAPID_FIRE_INTERVAL_MS,
                                        MappingNodeConfig.MAX_RAPID_FIRE_INTERVAL_MS
                                    )
                                )
                            }
                        },
                        stepDelta = 20L,
                        onPreset = { ms -> onUpdateNode(nodeId) { it.copy(rapidFireIntervalMs = ms) } }
                    )
                )
            }

            ActionMode.SWIPE -> {
                fun formatSwipePath(n: MappingNodeConfig): String? {
                    val s = n.targets.getOrNull(0) ?: return null
                    val e = n.targets.getOrNull(1) ?: return null
                    return String.format(
                        Locale.US,
                        "Path: (%d, %d) -> (%d, %d)",
                        normToCoordPx(s.x, screenW), normToCoordPx(s.y, screenH),
                        normToCoordPx(e.x, screenW), normToCoordPx(e.y, screenH)
                    )
                }
                formatSwipePath(node)?.let { initialPath ->
                    val pathLine = makeInfoLine(context, initialPath)
                    bodyLayout.addView(pathLine)
                    onNodeCoordsUpdaterReady?.invoke { live -> formatSwipePath(live)?.let { pathLine.setLabelIfChanged(it) } }
                }
                bodyLayout.addView(
                    buildTimingStepperRow(
                        context = context,
                        label = String.format(Locale.US, "Swipe Duration: %d ms", node.swipeDurationMs),
                        currentValue = node.swipeDurationMs,
                        presets = listOf(100L, 180L, 300L, 500L),
                        onDelta = { delta ->
                            onUpdateNode(nodeId) { cur ->
                                cur.copy(
                                    swipeDurationMs = (cur.swipeDurationMs + delta).coerceIn(
                                        MappingNodeConfig.MIN_SWIPE_DURATION_MS,
                                        MappingNodeConfig.MAX_SWIPE_DURATION_MS
                                    )
                                )
                            }
                        },
                        stepDelta = 30L,
                        onPreset = { ms -> onUpdateNode(nodeId) { it.copy(swipeDurationMs = ms) } }
                    )
                )
            }

            ActionMode.ORDER -> {
                val (orderCol, updateOrderCoords) = buildOrderTargetManager(context, node, screenW, screenH, onUpdateNode)
                bodyLayout.addView(orderCol)
                onNodeCoordsUpdaterReady?.invoke(updateOrderCoords)
            }

            ActionMode.MULTI_TOUCH_MACRO -> {
                val (macroSection, updateMacroPickFields) = buildMacroTextEditorSection(
                    context = context,
                    initialScript = liveMacroTextOverride ?: node.macroScript,
                    profileW = safeProfileW,
                    profileH = safeProfileH,
                    pickCoordPx = clampedPickX to clampedPickY,
                    onScriptChanged = { next, parsed -> onMacroScriptEdited(nodeId, next, parsed) }
                )
                bodyLayout.addView(macroSection)
                onPickCoordUpdaterReady?.invoke { nextX, nextY ->
                    val cx = clampCoordPx(nextX, safeProfileW)
                    val cy = clampCoordPx(nextY, safeProfileH)
                    headerLabel.setLabelIfChanged(String.format(Locale.US, "%s · X:%d Y:%d", node.label, cx, cy))
                    updateMacroPickFields(cx, cy)
                }
            }
        }

        bodyLayout.addView(
            buildTriggerSizingBlock(context, node, onUpdateNode),
            lp(
                context,
                w = LinearLayout.LayoutParams.MATCH_PARENT,
                topDp = if (node.mode != ActionMode.TOUCH_REMAP) 8f else 2f
            )
        )

        val footerRow = linear(context, gravity = Gravity.END).apply { setPadding(0, dp(context, 10f), 0, 0) }
        footerRow.addView(
            makePillButton(context, "Delete Node", COL_DANGER_BG, COL_DANGER_FG, COL_DANGER_STROKE, 10f, 4f) {
                onDeleteNode(nodeId)
            }
        )
        bodyLayout.addView(footerRow)

        val scrollMaxHeightPx = if (isMacro) maxBodyHeightPx.coerceAtMost(dp(context, 286f)) else maxBodyHeightPx
        val scroll = MaxHeightScrollView(context, scrollMaxHeightPx).apply {
            isVerticalScrollBarEnabled = true
            addView(bodyLayout)
        }
        container.addView(scroll, lp(context, LinearLayout.LayoutParams.MATCH_PARENT))

        var downRawX = 0f
        var downRawY = 0f
        var startLeft = 0
        var startTop = 0
        val minTopPx = dp(context, 38f)

        headerRow.setOnTouchListener { _, ev ->
            val lp = container.layoutParams as? FrameLayout.LayoutParams ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startLeft = lp.leftMargin
                    startTop = lp.topMargin
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!ev.rawX.isFinite() || !ev.rawY.isFinite()) return@setOnTouchListener true
                    val curW = container.width.takeIf { it > 0 } ?: panelWidthPx
                    val curH = container.height.takeIf { it > 0 } ?: dp(context, 220f)
                    val nextLeft = (startLeft + (ev.rawX - downRawX).roundToInt()).coerceIn(0, (screenW - curW).coerceAtLeast(0))
                    val nextTop = (startTop + (ev.rawY - downRawY).roundToInt()).coerceIn(minTopPx, (screenH - curH).coerceAtLeast(minTopPx))
                    lp.leftMargin = nextLeft
                    lp.topMargin = nextTop
                    container.layoutParams = lp
                    onPanelDragged(nextLeft, nextTop)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }

        container.layoutParams = FrameLayout.LayoutParams(panelWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT)
        return container
    }

    private fun makeInfoLine(context: Context, text: String): TextView =
        makeText(context, text, COL_TEXT_MUTED, 11f, mono = true).apply { setPadding(0, 0, 0, dp(context, 6f)) }

    private fun makeAppearanceSeekBar(
        context: Context,
        maxProgress: Int,
        initialProgress: Int,
        onUserProgressChanged: (Int) -> Unit
    ): SeekBar = SeekBar(context).apply {
        max = maxProgress
        progress = initialProgress.coerceIn(0, maxProgress)
        splitTrack = false
        progressTintList = ColorStateList.valueOf(COL_MINT)
        thumbTintList = ColorStateList.valueOf(COL_MINT)
        progressBackgroundTintList = ColorStateList.valueOf(COL_SEEK_TRACK_BG)
        val padH = dp(context, 8f)
        setPadding(padH, dp(context, 4f), padH, dp(context, 2f))
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) onUserProgressChanged(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                seekBar?.parent?.requestDisallowInterceptTouchEvent(true)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                seekBar?.parent?.requestDisallowInterceptTouchEvent(false)
            }
        })
    }

    private fun buildTriggerSizingBlock(
        context: Context,
        node: MappingNodeConfig,
        onUpdateNode: (nodeId: String, transform: (MappingNodeConfig) -> MappingNodeConfig) -> Unit
    ): LinearLayout {
        val nodeId = node.id
        var currentSizeDp = MappingNodeConfig.clampTriggerSizeDp(node.triggerSizeDp)
        var currentOpacityPct = triggerOpacityToPercent(node.triggerOpacity)

        val card = linear(
            context,
            vertical = true,
            padHDp = 10f,
            padVDp = 8f,
            bg = roundedBg(COL_APPEARANCE_BG, COL_APPEARANCE_STROKE, 12f, context)
        )

        card.addView(
            makeText(context, "Button Appearance", COL_TEXT_MUTED, 10.5f, bold = true),
            lp(context, bottomDp = 6f)
        )

        // Section 1: Button Size (28dp..180dp)
        val sizeValueLabel = makeText(
            context,
            String.format(Locale.US, "%ddp", currentSizeDp.roundToInt()),
            COL_MINT,
            11f,
            bold = true,
            mono = true
        ).apply {
            minWidth = dp(context, 44f)
            gravity = Gravity.END
        }

        lateinit var sizeSeekBar: SeekBar
        fun applySizeDp(nextSizeDp: Float, syncSeekBar: Boolean) {
            val clamped = MappingNodeConfig.clampTriggerSizeDp(nextSizeDp)
            currentSizeDp = clamped
            sizeValueLabel.setLabelIfChanged(String.format(Locale.US, "%ddp", clamped.roundToInt()))
            if (syncSeekBar) {
                val targetProgress = triggerSizeDpToSeekProgress(clamped)
                if (sizeSeekBar.progress != targetProgress) sizeSeekBar.progress = targetProgress
            }
            onUpdateNode(nodeId) { cur -> cur.copy(triggerSizeDp = clamped) }
        }

        sizeSeekBar = makeAppearanceSeekBar(
            context = context,
            maxProgress = TRIGGER_SIZE_SEEK_MAX,
            initialProgress = triggerSizeDpToSeekProgress(currentSizeDp)
        ) { progress ->
            applySizeDp(seekProgressToTriggerSizeDp(progress), syncSeekBar = false)
        }

        val sizeHeader = linear(context, gravity = Gravity.CENTER_VERTICAL)
        sizeHeader.addView(makeText(context, "Button Size", COL_TEXT_SOFT, 11f, bold = true), lp(context, 0, weight = 1f))
        sizeHeader.addView(sizeValueLabel, lp(context, rightDp = 6f))
        sizeHeader.addView(
            makePillButton(context, "−", COL_BTN_DARK, Color.WHITE, horizontalPadDp = 9f, verticalPadDp = 3f) {
                applySizeDp(currentSizeDp - TRIGGER_SIZE_STEP_DP, syncSeekBar = true)
            },
            lp(context, rightDp = 4f)
        )
        sizeHeader.addView(
            makePillButton(context, "+", COL_BTN_DARK, Color.WHITE, horizontalPadDp = 9f, verticalPadDp = 3f) {
                applySizeDp(currentSizeDp + TRIGGER_SIZE_STEP_DP, syncSeekBar = true)
            }
        )
        card.addView(sizeHeader, lp(context, LinearLayout.LayoutParams.MATCH_PARENT))
        card.addView(sizeSeekBar, lp(context, LinearLayout.LayoutParams.MATCH_PARENT, topDp = 2f))

        card.addView(
            View(context).apply { setBackgroundColor(0x2298F5C8) },
            lp(context, LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 1f).coerceAtLeast(1), topDp = 4f, bottomDp = 6f)
        )

        // Section 2: Opacity (18%..100%)
        val opacityValueLabel = makeText(
            context,
            String.format(Locale.US, "%d%%", currentOpacityPct),
            COL_MINT,
            11f,
            bold = true,
            mono = true
        ).apply {
            minWidth = dp(context, 44f)
            gravity = Gravity.END
        }

        lateinit var opacitySeekBar: SeekBar
        fun applyOpacityPct(nextPct: Int, syncSeekBar: Boolean) {
            val clampedPct = nextPct.coerceIn(TRIGGER_OPACITY_MIN_PCT, TRIGGER_OPACITY_MAX_PCT)
            currentOpacityPct = clampedPct
            opacityValueLabel.setLabelIfChanged(String.format(Locale.US, "%d%%", clampedPct))
            if (syncSeekBar) {
                val targetProgress = (clampedPct - TRIGGER_OPACITY_MIN_PCT).coerceIn(0, TRIGGER_OPACITY_SEEK_MAX)
                if (opacitySeekBar.progress != targetProgress) opacitySeekBar.progress = targetProgress
            }
            val nextOpacity = triggerOpacityPercentToFloat(clampedPct)
            onUpdateNode(nodeId) { cur -> cur.copy(triggerOpacity = nextOpacity) }
        }

        opacitySeekBar = makeAppearanceSeekBar(
            context = context,
            maxProgress = TRIGGER_OPACITY_SEEK_MAX,
            initialProgress = (currentOpacityPct - TRIGGER_OPACITY_MIN_PCT).coerceIn(0, TRIGGER_OPACITY_SEEK_MAX)
        ) { progress ->
            applyOpacityPct(TRIGGER_OPACITY_MIN_PCT + progress, syncSeekBar = false)
        }

        val opacityHeader = linear(context, gravity = Gravity.CENTER_VERTICAL)
        opacityHeader.addView(makeText(context, "Opacity", COL_TEXT_SOFT, 11f, bold = true), lp(context, 0, weight = 1f))
        opacityHeader.addView(opacityValueLabel, lp(context, rightDp = 6f))
        opacityHeader.addView(
            makePillButton(context, "−", COL_BTN_DARK, Color.WHITE, horizontalPadDp = 9f, verticalPadDp = 3f) {
                applyOpacityPct(currentOpacityPct - TRIGGER_OPACITY_STEP_PCT, syncSeekBar = true)
            },
            lp(context, rightDp = 4f)
        )
        opacityHeader.addView(
            makePillButton(context, "+", COL_BTN_DARK, Color.WHITE, horizontalPadDp = 9f, verticalPadDp = 3f) {
                applyOpacityPct(currentOpacityPct + TRIGGER_OPACITY_STEP_PCT, syncSeekBar = true)
            }
        )
        card.addView(opacityHeader, lp(context, LinearLayout.LayoutParams.MATCH_PARENT))
        card.addView(opacitySeekBar, lp(context, LinearLayout.LayoutParams.MATCH_PARENT, topDp = 2f))

        return card
    }

    private fun buildTimingStepperRow(
        context: Context,
        label: String,
        currentValue: Long,
        presets: List<Long>,
        stepDelta: Long,
        onDelta: (Long) -> Unit,
        onPreset: (Long) -> Unit
    ): LinearLayout {
        val wrap = linear(context, vertical = true)
        val top = linear(context, gravity = Gravity.CENTER_VERTICAL)
        top.addView(makeText(context, label, COL_TEXT_SOFT, 11.5f, bold = true), lp(context, 0, weight = 1f))
        top.addView(makePillButton(context, "-", COL_BTN_DARK, Color.WHITE) { onDelta(-stepDelta) })
        top.addView(makePillButton(context, "+", COL_BTN_DARK, Color.WHITE) { onDelta(stepDelta) }, lp(context, leftDp = 6f))
        wrap.addView(top)

        val presetRow = linear(context).apply { setPadding(0, dp(context, 8f), 0, 0) }
        presets.forEachIndexed { i, ms ->
            val active = currentValue == ms
            val chip = makePillButton(
                context,
                String.format(Locale.US, "%dms", ms),
                if (active) COL_MINT else 0xFF18221D.toInt(),
                if (active) COL_DARK_TEXT else COL_TEXT_MUTED,
                horizontalPadDp = 6f
            ) { onPreset(ms) }
            presetRow.addView(chip, lp(context, 0, weight = 1f, leftDp = if (i > 0) 4f else 0f))
        }
        wrap.addView(presetRow)
        return wrap
    }

    private fun buildOrderTargetManager(
        context: Context,
        node: MappingNodeConfig,
        screenW: Int,
        screenH: Int,
        onUpdateNode: (nodeId: String, transform: (MappingNodeConfig) -> MappingNodeConfig) -> Unit
    ): Pair<LinearLayout, (MappingNodeConfig) -> Unit> {
        val nodeId = node.id
        val col = linear(context, vertical = true)
        val row = linear(context, gravity = Gravity.CENTER_VERTICAL)
        row.addView(
            makeText(context, String.format(Locale.US, "Order Steps: %d", node.targets.size), COL_TEXT_SOFT, 11.5f, bold = true),
            lp(context, 0, weight = 1f)
        )
        row.addView(
            makePillButton(context, "- Point", 0xFF291D1E.toInt(), COL_DANGER_FG) {
                onUpdateNode(nodeId) { cur -> if (cur.targets.size > 1) cur.copy(targets = cur.targets.dropLast(1)) else cur }
            },
            lp(context, rightDp = 6f)
        )
        row.addView(
            makePillButton(context, "+ Point", 0xFF1E3529.toInt(), COL_MINT) {
                onUpdateNode(nodeId) { cur ->
                    if (cur.targets.size < 8) {
                        val last = cur.targets.lastOrNull()
                        val nx = (safeFinite(last?.x ?: cur.triggerX, 0.5f) + 0.08f).coerceIn(0.08f, 0.92f)
                        val ny = (safeFinite(last?.y ?: cur.triggerY, 0.5f) + 0.06f).coerceIn(0.10f, 0.90f)
                        cur.copy(targets = cur.targets + TargetPoint(x = nx, y = ny))
                    } else cur
                }
            }
        )
        col.addView(row)

        fun formatStepLine(idx: Int, t: TargetPoint): String = String.format(
            Locale.US,
            "  #%d -> (%d, %d)",
            idx + 1,
            normToCoordPx(t.x, screenW),
            normToCoordPx(t.y, screenH)
        )

        val stepLines = node.targets.mapIndexed { idx, t ->
            makeInfoLine(context, formatStepLine(idx, t)).also { col.addView(it) }
        }
        return col to { live ->
            for (idx in 0 until minOf(stepLines.size, live.targets.size)) {
                stepLines[idx].setLabelIfChanged(formatStepLine(idx, live.targets[idx]))
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildMacroTextEditorSection(
        context: Context,
        initialScript: String,
        profileW: Int,
        profileH: Int,
        pickCoordPx: Pair<Int, Int>,
        onScriptChanged: (String, MacroPreview) -> Unit
    ): Pair<LinearLayout, (Int, Int) -> Unit> {
        val col = linear(context, vertical = true)

        val scriptBox = EditText(context).apply {
            setText(initialScript)
            hint = "# Comments\nOne command per line"
            setHintTextColor(COL_HINT)
            setTextColor(0xFFEAF5EE.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.TOP or Gravity.START
            minLines = 4
            maxLines = 6
            isSingleLine = false
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setPadding(dp(context, 10f), dp(context, 8f), dp(context, 10f), dp(context, 8f))
            background = roundedBg(0xFF0B110E.toInt(), 0x6698F5C8, 12f, context)
            setOnTouchListener { v, event ->
                if (v.canScrollVertically(-1) || v.canScrollVertically(1)) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                false
            }
        }

        val statusBadge = makeText(context, "", 0xFF80CFA9.toInt(), 9.5f).apply {
            setPadding(0, dp(context, 3f), 0, dp(context, 5f))
        }
        fun refreshValidationLabel(text: String): MacroPreview = MacroScriptParser.preview(text, profileW, profileH).also { parsed ->
            if (parsed.errors.isEmpty()) {
                statusBadge.text = String.format(Locale.US, "%d commands ready", parsed.commandCount)
                statusBadge.setTextColor(0xFF80CFA9.toInt())
            } else {
                statusBadge.text = parsed.errors.first()
                statusBadge.setTextColor(COL_DANGER_FG)
            }
        }
        refreshValidationLabel(initialScript)

        scriptBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val cur = s?.toString() ?: ""
                onScriptChanged(cur, refreshValidationLabel(cur))
            }
        })

        fun appendCommandLine(line: String) {
            val cur = scriptBox.text?.toString() ?: ""
            val cleanedBase = if (cur.trim() == "# Comments\n# One command per line") "" else cur.trimEnd()
            scriptBox.setText(if (cleanedBase.isEmpty()) line else "$cleanedBase\n$line")
            scriptBox.setSelection(scriptBox.text?.length ?: 0)
        }

        col.addView(scriptBox, lp(context, LinearLayout.LayoutParams.MATCH_PARENT))
        col.addView(statusBadge)

        val helpBox = makeText(
            context,
            "click x y | multiclick x1 y1 x2 y2 | slide x1 y1 x2 y2 ms | delay ms | loop N/-1/-2 ... endloop | release",
            0xFFA8D8F0.toInt(),
            9.5f,
            mono = true
        ).apply {
            visibility = View.GONE
            setPadding(dp(context, 8f), dp(context, 6f), dp(context, 8f), dp(context, 6f))
            background = roundedBg(0xFF142129.toInt(), 0x554FC3F7, 8f, context)
        }

        val cmdHeader = linear(context, gravity = Gravity.CENTER_VERTICAL).apply {
            setPadding(0, dp(context, 2f), 0, dp(context, 6f))
        }
        cmdHeader.addView(makeText(context, "Command list", COL_TEXT_PRIMARY, 12f, bold = true))
        cmdHeader.addView(
            makePillButton(context, "i", 0xFF1976D2.toInt(), Color.WHITE, 0xFF4FC3F7.toInt(), 7f, 1f) {
                helpBox.visibility = if (helpBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            },
            lp(context, leftDp = 8f)
        )
        col.addView(cmdHeader)
        col.addView(helpBox, lp(context, LinearLayout.LayoutParams.MATCH_PARENT, bottomDp = 6f))

        var defX = clampCoordPx(pickCoordPx.first, profileW)
        var defY = clampCoordPx(pickCoordPx.second, profileH)

        val clickX = makeNumericInput(context, defX, "X")
        val clickY = makeNumericInput(context, defY, "Y")
        val mX1 = makeNumericInput(context, defX, "X1", 40f)
        val mY1 = makeNumericInput(context, defY, "Y1", 40f)
        val mX2 = makeNumericInput(context, offsetCoordPx(defX, 160, profileW), "X2", 40f)
        val mY2 = makeNumericInput(context, defY, "Y2", 40f)
        val sX1 = makeNumericInput(context, defX, "X1", 44f)
        val sY1 = makeNumericInput(context, defY, "Y1", 44f)
        val sX2 = makeNumericInput(context, offsetCoordPx(defX, 200, profileW), "X2", 44f)
        val sY2 = makeNumericInput(context, offsetCoordPx(defY, -120, profileH), "Y2", 44f)
        val sMs = makeNumericInput(context, 400, "ms", 48f)
        val delayMs = makeNumericInput(context, 100, "ms", 62f)
        val loopCount = makeNumericInput(context, -1, "N", 46f, allowSigned = true)

        col.addView(buildCommandRow(context, "click", listOf(listOf(clickX, clickY))) {
            appendCommandLine(String.format(Locale.US, "click %d %d", parseCoordField(clickX, defX, profileW), parseCoordField(clickY, defY, profileH)))
        })
        col.addView(buildCommandRow(context, "multiclick", listOf(listOf(mX1, mY1, mX2, mY2))) {
            val x1 = parseCoordField(mX1, defX, profileW)
            val y1 = parseCoordField(mY1, defY, profileH)
            val x2 = parseCoordField(mX2, offsetCoordPx(defX, 160, profileW), profileW)
            val y2 = parseCoordField(mY2, defY, profileH)
            appendCommandLine(String.format(Locale.US, "multiclick %d %d %d %d", x1, y1, x2, y2))
        })
        col.addView(buildCommandRow(context, "slide", listOf(listOf(sX1, sY1), listOf(sX2, sY2, sMs))) {
            val x1 = parseCoordField(sX1, defX, profileW)
            val y1 = parseCoordField(sY1, defY, profileH)
            val x2 = parseCoordField(sX2, offsetCoordPx(defX, 200, profileW), profileW)
            val y2 = parseCoordField(sY2, offsetCoordPx(defY, -120, profileH), profileH)
            val ms = sMs.text.toString().toLongOrNull()?.coerceIn(20L, 5000L) ?: 400L
            appendCommandLine(String.format(Locale.US, "slide %d %d %d %d %d", x1, y1, x2, y2, ms))
        })
        col.addView(buildCommandRow(context, "delay", listOf(listOf(delayMs))) {
            val ms = delayMs.text.toString().toLongOrNull()?.coerceIn(10L, 15000L) ?: 100L
            appendCommandLine(String.format(Locale.US, "delay %d", ms))
        })
        col.addView(buildCommandRow(context, "loop", listOf(listOf(loopCount))) {
            val n = sanitizeLoopCount(loopCount.text?.toString())
            loopCount.setTextIfChanged(n.toString())
            appendCommandLine(String.format(Locale.US, "loop %d\nclick %d %d\ndelay 80\nendloop", n, defX, defY))
        })
        col.addView(buildCommandRow(context, "release", emptyList()) { appendCommandLine("release") })

        val updatePickFields: (Int, Int) -> Unit = { nextX, nextY ->
            defX = clampCoordPx(nextX, profileW)
            defY = clampCoordPx(nextY, profileH)
            val cxStr = defX.toString()
            val cyStr = defY.toString()
            clickX.setTextIfChanged(cxStr)
            clickY.setTextIfChanged(cyStr)
            mX1.setTextIfChanged(cxStr)
            mY1.setTextIfChanged(cyStr)
            mX2.setTextIfChanged(offsetCoordPx(defX, 160, profileW).toString())
            mY2.setTextIfChanged(cyStr)
            sX1.setTextIfChanged(cxStr)
            sY1.setTextIfChanged(cyStr)
            sX2.setTextIfChanged(offsetCoordPx(defX, 200, profileW).toString())
            sY2.setTextIfChanged(offsetCoordPx(defY, -120, profileH).toString())
        }
        return col to updatePickFields
    }

    private fun buildCommandRow(
        context: Context,
        cmdName: String,
        inputRows: List<List<EditText>>,
        onAppend: () -> Unit
    ): LinearLayout {
        val row = linear(context, gravity = Gravity.CENTER_VERTICAL).apply {
            setPadding(0, dp(context, 4f), 0, dp(context, 4f))
        }
        val nameLbl = makeText(context, cmdName, 0xFFD8E6DF.toInt(), 11f, mono = true).apply {
            layoutParams = LinearLayout.LayoutParams(dp(context, 74f), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        row.addView(nameLbl)

        fun buildFieldRow(fields: List<EditText>, topPadDp: Float = 0f): LinearLayout =
            linear(context, gravity = Gravity.CENTER_VERTICAL).apply {
                if (topPadDp > 0f) setPadding(0, dp(context, topPadDp), 0, 0)
                fields.forEachIndexed { i, field ->
                    val fieldLp = field.layoutParams as LinearLayout.LayoutParams
                    if (i > 0) fieldLp.leftMargin = dp(context, 4f)
                    addView(field, fieldLp)
                }
            }

        val contentWrap = if (inputRows.size <= 1) {
            buildFieldRow(inputRows.firstOrNull().orEmpty())
        } else {
            linear(context, vertical = true).apply {
                inputRows.forEachIndexed { rIdx, fields ->
                    addView(buildFieldRow(fields, if (rIdx > 0) 3f else 0f))
                }
            }
        }
        row.addView(contentWrap, lp(context, 0, weight = 1f))
        row.addView(makePillButton(context, "+", COL_BTN_ACCENT, COL_MINT, horizontalPadDp = 9f, verticalPadDp = 4f, onClick = onAppend))
        return row
    }
}

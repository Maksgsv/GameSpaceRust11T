package com.agate.gamebooster.mapping

import android.annotation.SuppressLint
import android.content.Context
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
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

@SuppressLint("SetTextI18n")
object MappingEditorUi {

    private class MaxHeightScrollView(
        context: Context,
        private val maxHeightPx: Int
    ) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cappedHeightSpec = if (maxHeightPx > 0) {
                MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            } else {
                heightMeasureSpec
            }
            super.onMeasure(widthMeasureSpec, cappedHeightSpec)
        }
    }

    private fun safeFinite(v: Float, fallback: Float): Float = if (v.isFinite()) v else fallback

    internal fun sanitizeLoopCount(raw: String?): Int {
        val parsed = raw?.trim()?.toIntOrNull() ?: return -1
        return when {
            parsed < -2 -> -2
            parsed == 0 -> 1
            parsed > MacroScriptParser.MAX_LOOP_COUNT -> MacroScriptParser.MAX_LOOP_COUNT
            else -> parsed
        }
    }

    internal fun clampCoordPx(value: Int, boundPx: Int): Int =
        value.coerceIn(0, (boundPx - 1).coerceAtLeast(0))

    internal fun offsetCoordPx(base: Int, delta: Int, boundPx: Int): Int =
        (base.toLong() + delta.toLong())
            .coerceIn(0L, (boundPx - 1).coerceAtLeast(0).toLong())
            .toInt()

    private fun EditText.setTextIfChanged(value: String) {
        if (text?.toString() != value) {
            setText(value)
        }
    }

    private fun TextView.setLabelIfChanged(value: String) {
        if (text?.toString() != value) {
            text = value
        }
    }

    private fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics).toInt()

    private fun roundedBg(fillColor: Int, strokeColor: Int, radiusDp: Float, context: Context): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, radiusDp).toFloat()
            setColor(fillColor)
            setStroke(dp(context, 1f), strokeColor)
        }
    }

    private fun makePillButton(
        context: Context,
        text: String,
        fillColor: Int,
        textColor: Int,
        strokeColor: Int = Color.parseColor("#44A8D8B9"),
        horizontalPadDp: Float = 10f,
        verticalPadDp: Float = 6f,
        onClick: () -> Unit
    ): TextView {
        val padH = dp(context, horizontalPadDp)
        val padV = dp(context, verticalPadDp)
        return TextView(context).apply {
            this.text = text
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(Typeface.DEFAULT_BOLD)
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
    ): EditText {
        return EditText(context).apply {
            setText(initialValue.toString())
            hint = hintText
            setHintTextColor(Color.parseColor("#FF687A70"))
            setTextColor(Color.parseColor("#FFF0F7F3"))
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
            setPadding(dp(context, 4f), dp(context, 4f), dp(context, 4f), dp(context, 4f))
            background = roundedBg(Color.parseColor("#FF19231E"), Color.parseColor("#55A8D8B9"), 8f, context)
            layoutParams = LinearLayout.LayoutParams(dp(context, widthDp), dp(context, 28f))
        }
    }

    fun buildTopEditToolbar(
        context: Context,
        targetPreviewInPlay: Boolean,
        onToggleTargetPreview: () -> Unit,
        onAddMode: (ActionMode) -> Unit,
        onClearAll: () -> Unit,
        onDoneEdit: () -> Unit
    ): LinearLayout {
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            elevation = dp(context, 24f).toFloat()
        }

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 10f), dp(context, 6f), dp(context, 10f), dp(context, 6f))
            background = roundedBg(
                fillColor = Color.parseColor("#F5111814"),
                strokeColor = Color.parseColor("#7798F5C8"),
                radiusDp = 20f,
                context = context
            )
            elevation = dp(context, 24f).toFloat()
        }

        val addPalette = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(context, 8f), dp(context, 6f), dp(context, 8f), dp(context, 6f))
            background = roundedBg(
                fillColor = Color.parseColor("#F5111814"),
                strokeColor = Color.parseColor("#6698F5C8"),
                radiusDp = 16f,
                context = context
            )
            elevation = dp(context, 24f).toFloat()
        }

        val gap = dp(context, 6f)
        for ((i, mode) in ActionMode.entries.withIndex()) {
            val modeChip = makePillButton(
                context = context,
                text = "+ ${mode.shortLabel}",
                fillColor = Color.parseColor("#FF1C2721"),
                textColor = Color.parseColor("#FFE4F2EA")
            ) {
                addPalette.visibility = View.GONE
                onAddMode(mode)
            }
            addPalette.addView(
                modeChip,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { if (i > 0) setMargins(gap, 0, 0, 0) }
            )
        }

        val previewBtn = makePillButton(
            context = context,
            text = if (targetPreviewInPlay) "Targets: On" else "Targets: Off",
            fillColor = if (targetPreviewInPlay) Color.parseColor("#FF20382C") else Color.parseColor("#FF19221D"),
            textColor = if (targetPreviewInPlay) Color.parseColor("#FF98F5C8") else Color.parseColor("#FFB9C9C0")
        ) { onToggleTargetPreview() }
        bar.addView(previewBtn)

        val addToggleBtn = makePillButton(
            context = context,
            text = "+ Add",
            fillColor = Color.parseColor("#FF1E3327"),
            textColor = Color.parseColor("#FF98F5C8"),
            strokeColor = Color.parseColor("#7798F5C8")
        ) {
            addPalette.visibility = if (addPalette.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        bar.addView(
            addToggleBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(gap, 0, gap, 0) }
        )

        var clearConfirmPending = false
        lateinit var clearBtn: TextView
        val resetClearRunnable = Runnable {
            clearConfirmPending = false
            clearBtn.text = "Clear"
        }
        clearBtn = makePillButton(
            context = context,
            text = "Clear",
            fillColor = Color.parseColor("#FF2E1718"),
            textColor = Color.parseColor("#FFFFB4AB"),
            strokeColor = Color.parseColor("#66FF8A80")
        ) {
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
        bar.addView(
            clearBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, gap, 0) }
        )

        val doneBtn = makePillButton(
            context = context,
            text = "Done",
            fillColor = Color.parseColor("#FF98F5C8"),
            textColor = Color.parseColor("#FF082115"),
            strokeColor = Color.parseColor("#FF98F5C8")
        ) { onDoneEdit() }
        bar.addView(doneBtn)

        wrapper.addView(
            bar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        )
        wrapper.addView(
            addPalette,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(context, 6f)
            }
        )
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
        onMacroScriptEdited: (nodeId: String, nextScript: String, parsed: ParsedMacroProgram) -> Unit,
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
        val panelWidthDp = if (isMacro) 338f else 284f
        val panelWidthPx = dp(context, panelWidthDp).coerceAtMost((screenW - dp(context, 16f)).coerceAtLeast(dp(context, 220f)))
        val maxBodyHeightPx = (screenH - dp(context, 130f)).coerceAtLeast(dp(context, 210f))

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(context, 12f)
            setPadding(pad, dp(context, 10f), pad, pad)
            background = roundedBg(
                fillColor = Color.parseColor("#FC111814"),
                strokeColor = Color.parseColor("#AA98F5C8"),
                radiusDp = 18f,
                context = context
            )
            elevation = dp(context, 10f).toFloat()
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(context, 8f))
        }
        val clampedPickX = clampCoordPx(pickCoordPx.first, safeProfileW)
        val clampedPickY = clampCoordPx(pickCoordPx.second, safeProfileH)
        val titleText = if (isMacro) {
            String.format(Locale.US, "%s · X:%d Y:%d", node.label, clampedPickX, clampedPickY)
        } else {
            "${node.label} · ${node.mode.displayName}"
        }
        val headerLabel = TextView(context).apply {
            text = titleText
            setTextColor(Color.parseColor("#FFF0F7F3"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(Typeface.DEFAULT_BOLD)
        }
        headerRow.addView(
            headerLabel,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val doneColor = if (isMacro) Color.parseColor("#FFFFCA28") else Color.parseColor("#FF98F5C8")
        val doneBtn = makePillButton(
            context = context,
            text = "Done",
            fillColor = doneColor,
            textColor = Color.parseColor("#FF101814"),
            strokeColor = doneColor,
            horizontalPadDp = 14f,
            verticalPadDp = 5f
        ) { onDonePanel() }
        headerRow.addView(doneBtn)
        container.addView(headerRow)

        val divider = View(context).apply {
            setBackgroundColor(Color.parseColor("#2A98F5C8"))
        }
        container.addView(divider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 1f)))

        val bodyLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(context, 8f), 0, 0)
        }

        val nodeId = node.id
        fun formatTargetCoord(t: TargetPoint?): String {
            val txPx = clampCoordPx((safeFinite(t?.x ?: 0.5f, 0.5f).coerceIn(0f, 1f) * screenW).roundToInt(), screenW)
            val tyPx = clampCoordPx((safeFinite(t?.y ?: 0.5f, 0.5f).coerceIn(0f, 1f) * screenH).roundToInt(), screenH)
            return String.format(Locale.US, "Target Coordinate: X:%d Y:%d", txPx, tyPx)
        }

        when (node.mode) {
            ActionMode.TOUCH_REMAP -> {
                val targetLine = makeInfoLine(context, formatTargetCoord(node.targets.firstOrNull()))
                bodyLayout.addView(targetLine)
                onNodeCoordsUpdaterReady?.invoke { live ->
                    targetLine.setLabelIfChanged(formatTargetCoord(live.targets.firstOrNull()))
                }
            }

            ActionMode.MULTIPLY -> {
                val targetLine = makeInfoLine(context, formatTargetCoord(node.targets.firstOrNull()))
                bodyLayout.addView(targetLine)
                onNodeCoordsUpdaterReady?.invoke { live ->
                    targetLine.setLabelIfChanged(formatTargetCoord(live.targets.firstOrNull()))
                }
                bodyLayout.addView(
                    buildTimingStepperRow(
                        context = context,
                        label = String.format(Locale.US, "Repeat Interval: %d ms", node.rapidFireIntervalMs),
                        stepMinus = {
                            onUpdateNode(nodeId) { cur ->
                                cur.copy(
                                    rapidFireIntervalMs = (cur.rapidFireIntervalMs - 20L).coerceIn(
                                        MappingNodeConfig.MIN_RAPID_FIRE_INTERVAL_MS,
                                        MappingNodeConfig.MAX_RAPID_FIRE_INTERVAL_MS
                                    )
                                )
                            }
                        },
                        stepPlus = {
                            onUpdateNode(nodeId) { cur ->
                                cur.copy(
                                    rapidFireIntervalMs = (cur.rapidFireIntervalMs + 20L).coerceIn(
                                        MappingNodeConfig.MIN_RAPID_FIRE_INTERVAL_MS,
                                        MappingNodeConfig.MAX_RAPID_FIRE_INTERVAL_MS
                                    )
                                )
                            }
                        },
                        presets = listOf(40L, 80L, 140L, 250L),
                        currentValue = node.rapidFireIntervalMs,
                        onPreset = { ms ->
                            onUpdateNode(nodeId) { cur -> cur.copy(rapidFireIntervalMs = ms) }
                        }
                    )
                )
            }

            ActionMode.SWIPE -> {
                fun formatSwipePath(n: MappingNodeConfig): String? {
                    val start = n.targets.getOrNull(0) ?: return null
                    val end = n.targets.getOrNull(1) ?: return null
                    return String.format(
                        Locale.US,
                        "Path: (%d, %d) -> (%d, %d)",
                        clampCoordPx((safeFinite(start.x, 0.5f).coerceIn(0f, 1f) * screenW).roundToInt(), screenW),
                        clampCoordPx((safeFinite(start.y, 0.5f).coerceIn(0f, 1f) * screenH).roundToInt(), screenH),
                        clampCoordPx((safeFinite(end.x, 0.5f).coerceIn(0f, 1f) * screenW).roundToInt(), screenW),
                        clampCoordPx((safeFinite(end.y, 0.5f).coerceIn(0f, 1f) * screenH).roundToInt(), screenH)
                    )
                }
                val initialPath = formatSwipePath(node)
                val pathLine = initialPath?.let { makeInfoLine(context, it) }
                if (pathLine != null) {
                    bodyLayout.addView(pathLine)
                    onNodeCoordsUpdaterReady?.invoke { live ->
                        formatSwipePath(live)?.let { pathLine.setLabelIfChanged(it) }
                    }
                }
                bodyLayout.addView(
                    buildTimingStepperRow(
                        context = context,
                        label = String.format(Locale.US, "Swipe Duration: %d ms", node.swipeDurationMs),
                        stepMinus = {
                            onUpdateNode(nodeId) { cur ->
                                cur.copy(
                                    swipeDurationMs = (cur.swipeDurationMs - 30L).coerceIn(
                                        MappingNodeConfig.MIN_SWIPE_DURATION_MS,
                                        MappingNodeConfig.MAX_SWIPE_DURATION_MS
                                    )
                                )
                            }
                        },
                        stepPlus = {
                            onUpdateNode(nodeId) { cur ->
                                cur.copy(
                                    swipeDurationMs = (cur.swipeDurationMs + 30L).coerceIn(
                                        MappingNodeConfig.MIN_SWIPE_DURATION_MS,
                                        MappingNodeConfig.MAX_SWIPE_DURATION_MS
                                    )
                                )
                            }
                        },
                        presets = listOf(100L, 180L, 300L, 500L),
                        currentValue = node.swipeDurationMs,
                        onPreset = { ms ->
                            onUpdateNode(nodeId) { cur -> cur.copy(swipeDurationMs = ms) }
                        }
                    )
                )
            }

            ActionMode.ORDER -> {
                val (orderCol, updateOrderCoords) = buildOrderTargetManager(context, node, screenW, screenH, onUpdateNode)
                bodyLayout.addView(orderCol)
                onNodeCoordsUpdaterReady?.invoke(updateOrderCoords)
            }

            ActionMode.MULTI_TOUCH_MACRO -> {
                val scriptText = liveMacroTextOverride ?: node.macroScript
                val (macroSection, updateMacroPickFields) = buildMacroTextEditorSection(
                    context = context,
                    initialScript = scriptText,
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

        val sizingBlock = buildTriggerSizingBlock(context, node, onUpdateNode)
        bodyLayout.addView(
            sizingBlock,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (node.mode != ActionMode.TOUCH_REMAP) {
                    topMargin = dp(context, 8f)
                }
            }
        )

        val footerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(context, 10f), 0, 0)
        }
        footerRow.addView(
            makePillButton(
                context = context,
                text = "Delete Node",
                fillColor = Color.parseColor("#FF2E1718"),
                textColor = Color.parseColor("#FFFFB4AB"),
                strokeColor = Color.parseColor("#66FF8A80"),
                horizontalPadDp = 10f,
                verticalPadDp = 4f
            ) { onDeleteNode(nodeId) }
        )
        bodyLayout.addView(footerRow)

        val scrollMaxHeightPx = if (isMacro) {
            maxBodyHeightPx.coerceAtMost(dp(context, 286f))
        } else {
            maxBodyHeightPx
        }
        val scroll = MaxHeightScrollView(context, scrollMaxHeightPx).apply {
            isVerticalScrollBarEnabled = true
            addView(bodyLayout)
        }
        container.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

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
                    val maxLeft = (screenW - curW).coerceAtLeast(0)
                    val maxTop = (screenH - curH).coerceAtLeast(minTopPx)
                    val nextLeft = (startLeft + (ev.rawX - downRawX).roundToInt()).coerceIn(0, maxLeft)
                    val nextTop = (startTop + (ev.rawY - downRawY).roundToInt()).coerceIn(minTopPx, maxTop)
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

    private fun makeInfoLine(context: Context, text: String): TextView {
        return TextView(context).apply {
            this.text = text
            setTextColor(Color.parseColor("#FFC5D6CD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setPadding(0, 0, 0, dp(context, 6f))
        }
    }

    private fun buildTriggerSizingBlock(
        context: Context,
        node: MappingNodeConfig,
        onUpdateNode: (nodeId: String, transform: (MappingNodeConfig) -> MappingNodeConfig) -> Unit
    ): LinearLayout {
        val nodeId = node.id
        val safeSizeDp = safeFinite(node.triggerSizeDp, MappingNodeConfig.DEFAULT_TRIGGER_SIZE_DP)
            .coerceIn(MappingNodeConfig.MIN_TRIGGER_SIZE_DP, MappingNodeConfig.MAX_TRIGGER_SIZE_DP)
        val safeOpacity = safeFinite(node.triggerOpacity, MappingNodeConfig.DEFAULT_TRIGGER_OPACITY)
            .coerceIn(MappingNodeConfig.MIN_TRIGGER_OPACITY, MappingNodeConfig.MAX_TRIGGER_OPACITY)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 4f), 0, 0)
        }
        val info = TextView(context).apply {
            text = String.format(
                Locale.US,
                "Size %ddp · Alpha %d%%",
                safeSizeDp.toInt(),
                (safeOpacity * 100f).roundToInt()
            )
            setTextColor(Color.parseColor("#FFE4F2EA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }
        row.addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(makePillButton(context, "S-", Color.parseColor("#FF1B241F"), Color.WHITE, horizontalPadDp = 7f) {
            onUpdateNode(nodeId) { cur ->
                val curSize = safeFinite(cur.triggerSizeDp, MappingNodeConfig.DEFAULT_TRIGGER_SIZE_DP)
                cur.copy(
                    triggerSizeDp = (curSize - 6f)
                        .coerceIn(MappingNodeConfig.MIN_TRIGGER_SIZE_DP, MappingNodeConfig.MAX_TRIGGER_SIZE_DP)
                )
            }
        })
        row.addView(
            makePillButton(context, "S+", Color.parseColor("#FF1B241F"), Color.WHITE, horizontalPadDp = 7f) {
                onUpdateNode(nodeId) { cur ->
                    val curSize = safeFinite(cur.triggerSizeDp, MappingNodeConfig.DEFAULT_TRIGGER_SIZE_DP)
                    cur.copy(
                        triggerSizeDp = (curSize + 6f)
                            .coerceIn(MappingNodeConfig.MIN_TRIGGER_SIZE_DP, MappingNodeConfig.MAX_TRIGGER_SIZE_DP)
                    )
                }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(context, 4f), 0, dp(context, 6f), 0) }
        )
        row.addView(makePillButton(context, "A-", Color.parseColor("#FF1B241F"), Color.WHITE, horizontalPadDp = 7f) {
            onUpdateNode(nodeId) { cur ->
                val curAlpha = safeFinite(cur.triggerOpacity, MappingNodeConfig.DEFAULT_TRIGGER_OPACITY)
                cur.copy(
                    triggerOpacity = (curAlpha - 0.15f)
                        .coerceIn(MappingNodeConfig.MIN_TRIGGER_OPACITY, MappingNodeConfig.MAX_TRIGGER_OPACITY)
                )
            }
        })
        row.addView(
            makePillButton(context, "A+", Color.parseColor("#FF1B241F"), Color.WHITE, horizontalPadDp = 7f) {
                onUpdateNode(nodeId) { cur ->
                    val curAlpha = safeFinite(cur.triggerOpacity, MappingNodeConfig.DEFAULT_TRIGGER_OPACITY)
                    cur.copy(
                        triggerOpacity = (curAlpha + 0.15f)
                            .coerceIn(MappingNodeConfig.MIN_TRIGGER_OPACITY, MappingNodeConfig.MAX_TRIGGER_OPACITY)
                    )
                }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(context, 4f), 0, 0, 0) }
        )
        return row
    }

    private fun buildTimingStepperRow(
        context: Context,
        label: String,
        stepMinus: () -> Unit,
        stepPlus: () -> Unit,
        presets: List<Long>,
        currentValue: Long,
        onPreset: (Long) -> Unit
    ): LinearLayout {
        val wrap = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val lbl = TextView(context).apply {
            text = label
            setTextColor(Color.parseColor("#FFE4F2EA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(Typeface.DEFAULT_BOLD)
        }
        top.addView(lbl, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(makePillButton(context, "-", Color.parseColor("#FF1B241F"), Color.WHITE, onClick = stepMinus))
        top.addView(
            makePillButton(context, "+", Color.parseColor("#FF1B241F"), Color.WHITE, onClick = stepPlus),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(context, 6f), 0, 0, 0) }
        )
        wrap.addView(top)

        val presetRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(context, 8f), 0, 0)
        }
        for ((i, ms) in presets.withIndex()) {
            val active = currentValue == ms
            val chip = makePillButton(
                context = context,
                text = String.format(Locale.US, "%dms", ms),
                fillColor = if (active) Color.parseColor("#FF98F5C8") else Color.parseColor("#FF18221D"),
                textColor = if (active) Color.parseColor("#FF082115") else Color.parseColor("#FFC5D6CD"),
                horizontalPadDp = 6f
            ) { onPreset(ms) }
            presetRow.addView(
                chip,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i > 0) setMargins(dp(context, 4f), 0, 0, 0)
                }
            )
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
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val info = TextView(context).apply {
            text = String.format(Locale.US, "Order Steps: %d", node.targets.size)
            setTextColor(Color.parseColor("#FFE4F2EA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(Typeface.DEFAULT_BOLD)
        }
        row.addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(
            makePillButton(context, "- Point", Color.parseColor("#FF291D1E"), Color.parseColor("#FFFFB4AB")) {
                onUpdateNode(nodeId) { cur ->
                    if (cur.targets.size > 1) cur.copy(targets = cur.targets.dropLast(1)) else cur
                }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, dp(context, 6f), 0) }
        )
        row.addView(
            makePillButton(context, "+ Point", Color.parseColor("#FF1E3529"), Color.parseColor("#FF98F5C8")) {
                onUpdateNode(nodeId) { cur ->
                    if (cur.targets.size < 8) {
                        val last = cur.targets.lastOrNull()
                        val nx = (safeFinite(last?.x ?: cur.triggerX, 0.5f) + 0.08f).coerceIn(0.08f, 0.92f)
                        val ny = (safeFinite(last?.y ?: cur.triggerY, 0.5f) + 0.06f).coerceIn(0.10f, 0.90f)
                        cur.copy(targets = cur.targets + TargetPoint(x = nx, y = ny))
                    } else {
                        cur
                    }
                }
            }
        )
        col.addView(row)

        fun formatStepLine(idx: Int, t: TargetPoint): String = String.format(
            Locale.US,
            "  #%d -> (%d, %d)",
            idx + 1,
            clampCoordPx((safeFinite(t.x, 0.5f).coerceIn(0f, 1f) * screenW).roundToInt(), screenW),
            clampCoordPx((safeFinite(t.y, 0.5f).coerceIn(0f, 1f) * screenH).roundToInt(), screenH)
        )

        val stepLines = mutableListOf<TextView>()
        for ((idx, t) in node.targets.withIndex()) {
            val tv = makeInfoLine(context, formatStepLine(idx, t))
            stepLines.add(tv)
            col.addView(tv)
        }

        val updater: (MappingNodeConfig) -> Unit = { live ->
            val count = minOf(stepLines.size, live.targets.size)
            for (idx in 0 until count) {
                stepLines[idx].setLabelIfChanged(formatStepLine(idx, live.targets[idx]))
            }
        }
        return col to updater
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildMacroTextEditorSection(
        context: Context,
        initialScript: String,
        profileW: Int,
        profileH: Int,
        pickCoordPx: Pair<Int, Int>,
        onScriptChanged: (String, ParsedMacroProgram) -> Unit
    ): Pair<LinearLayout, (Int, Int) -> Unit> {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        val scriptBox = EditText(context).apply {
            setText(initialScript)
            hint = "# Comments\nOne command per line"
            setHintTextColor(Color.parseColor("#FF687A70"))
            setTextColor(Color.parseColor("#FFEAF5EE"))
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
            background = roundedBg(
                fillColor = Color.parseColor("#FF0B110E"),
                strokeColor = Color.parseColor("#6698F5C8"),
                radiusDp = 12f,
                context = context
            )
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

        val statusBadge = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            setPadding(0, dp(context, 3f), 0, dp(context, 5f))
        }
        fun refreshValidationLabel(text: String): ParsedMacroProgram {
            val parsed = MacroScriptParser.parse(text)
            if (parsed.errors.isEmpty()) {
                val opCount = parsed.pressOps.size + parsed.releaseOps.size
                statusBadge.text = String.format(Locale.US, "%d commands ready", opCount)
                statusBadge.setTextColor(Color.parseColor("#FF80CFA9"))
            } else {
                statusBadge.text = parsed.errors.first()
                statusBadge.setTextColor(Color.parseColor("#FFFFB4AB"))
            }
            return parsed
        }
        refreshValidationLabel(initialScript)

        scriptBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val cur = s?.toString() ?: ""
                val parsed = refreshValidationLabel(cur)
                onScriptChanged(cur, parsed)
            }
        })

        fun appendCommandLine(line: String) {
            val cur = scriptBox.text?.toString() ?: ""
            val cleanedBase = if (cur.trim() == "# Comments\n# One command per line") "" else cur.trimEnd()
            val updated = if (cleanedBase.isEmpty()) line else "$cleanedBase\n$line"
            scriptBox.setText(updated)
            scriptBox.setSelection(scriptBox.text?.length ?: 0)
        }

        col.addView(
            scriptBox,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        col.addView(statusBadge)

        val helpBox = TextView(context).apply {
            text = "click x y | multiclick x1 y1 x2 y2 | slide x1 y1 x2 y2 ms | delay ms | loop N/-1/-2 ... endloop | release"
            setTextColor(Color.parseColor("#FFA8D8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.MONOSPACE
            visibility = View.GONE
            setPadding(dp(context, 8f), dp(context, 6f), dp(context, 8f), dp(context, 6f))
            background = roundedBg(Color.parseColor("#FF142129"), Color.parseColor("#554FC3F7"), 8f, context)
        }

        val cmdHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 2f), 0, dp(context, 6f))
        }
        val cmdTitle = TextView(context).apply {
            text = "Command list"
            setTextColor(Color.parseColor("#FFF0F7F3"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(Typeface.DEFAULT_BOLD)
        }
        val infoBtn = makePillButton(
            context = context,
            text = "i",
            fillColor = Color.parseColor("#FF1976D2"),
            textColor = Color.WHITE,
            strokeColor = Color.parseColor("#FF4FC3F7"),
            horizontalPadDp = 7f,
            verticalPadDp = 1f
        ) {
            helpBox.visibility = if (helpBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        cmdHeader.addView(cmdTitle)
        cmdHeader.addView(
            infoBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(context, 8f), 0, 0, 0) }
        )
        col.addView(cmdHeader)
        col.addView(
            helpBox,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 6f) }
        )

        var defX = clampCoordPx(pickCoordPx.first, profileW)
        var defY = clampCoordPx(pickCoordPx.second, profileH)

        val clickX = makeNumericInput(context, defX, "X")
        val clickY = makeNumericInput(context, defY, "Y")
        col.addView(
            buildCommandRow(context, "click", listOf(clickX, clickY)) {
                val x = clampCoordPx(clickX.text.toString().toIntOrNull() ?: defX, profileW)
                val y = clampCoordPx(clickY.text.toString().toIntOrNull() ?: defY, profileH)
                appendCommandLine(String.format(Locale.US, "click %d %d", x, y))
            }
        )

        val mX1 = makeNumericInput(context, defX, "X1", 40f)
        val mY1 = makeNumericInput(context, defY, "Y1", 40f)
        val mX2 = makeNumericInput(context, offsetCoordPx(defX, 160, profileW), "X2", 40f)
        val mY2 = makeNumericInput(context, defY, "Y2", 40f)
        col.addView(
            buildCommandRow(context, "multiclick", listOf(mX1, mY1, mX2, mY2)) {
                val x1 = clampCoordPx(mX1.text.toString().toIntOrNull() ?: defX, profileW)
                val y1 = clampCoordPx(mY1.text.toString().toIntOrNull() ?: defY, profileH)
                val x2 = clampCoordPx(mX2.text.toString().toIntOrNull() ?: offsetCoordPx(defX, 160, profileW), profileW)
                val y2 = clampCoordPx(mY2.text.toString().toIntOrNull() ?: defY, profileH)
                appendCommandLine(String.format(Locale.US, "multiclick %d %d %d %d", x1, y1, x2, y2))
            }
        )

        val sX1 = makeNumericInput(context, defX, "X1", 44f)
        val sY1 = makeNumericInput(context, defY, "Y1", 44f)
        val sX2 = makeNumericInput(context, offsetCoordPx(defX, 200, profileW), "X2", 44f)
        val sY2 = makeNumericInput(context, offsetCoordPx(defY, -120, profileH), "Y2", 44f)
        val sMs = makeNumericInput(context, 400, "ms", 48f)
        col.addView(
            buildSlideCommandRow(context, sX1, sY1, sX2, sY2, sMs) {
                val x1 = clampCoordPx(sX1.text.toString().toIntOrNull() ?: defX, profileW)
                val y1 = clampCoordPx(sY1.text.toString().toIntOrNull() ?: defY, profileH)
                val x2 = clampCoordPx(sX2.text.toString().toIntOrNull() ?: offsetCoordPx(defX, 200, profileW), profileW)
                val y2 = clampCoordPx(sY2.text.toString().toIntOrNull() ?: offsetCoordPx(defY, -120, profileH), profileH)
                val ms = sMs.text.toString().toLongOrNull()?.coerceIn(20L, 5000L) ?: 400L
                appendCommandLine(String.format(Locale.US, "slide %d %d %d %d %d", x1, y1, x2, y2, ms))
            }
        )

        val delayMs = makeNumericInput(context, 100, "ms", 62f)
        col.addView(
            buildCommandRow(context, "delay", listOf(delayMs)) {
                val ms = delayMs.text.toString().toLongOrNull()?.coerceIn(10L, 15000L) ?: 100L
                appendCommandLine(String.format(Locale.US, "delay %d", ms))
            }
        )

        val loopCount = makeNumericInput(context, -1, "N", 46f, allowSigned = true)
        val loopRow = buildCommandRow(context, "loop", listOf(loopCount)) {
            val n = sanitizeLoopCount(loopCount.text?.toString())
            loopCount.setTextIfChanged(n.toString())
            appendCommandLine(String.format(Locale.US, "loop %d\nclick %d %d\ndelay 80\nendloop", n, defX, defY))
        }
        col.addView(loopRow)

        col.addView(
            buildCommandRow(context, "release", emptyList()) {
                appendCommandLine("release")
            }
        )

        val updatePickFields: (Int, Int) -> Unit = { nextX, nextY ->
            val cx = clampCoordPx(nextX, profileW)
            val cy = clampCoordPx(nextY, profileH)
            defX = cx
            defY = cy
            val cxStr = cx.toString()
            val cyStr = cy.toString()
            val mX2Str = offsetCoordPx(cx, 160, profileW).toString()
            val sX2Str = offsetCoordPx(cx, 200, profileW).toString()
            val sY2Str = offsetCoordPx(cy, -120, profileH).toString()
            clickX.setTextIfChanged(cxStr)
            clickY.setTextIfChanged(cyStr)
            mX1.setTextIfChanged(cxStr)
            mY1.setTextIfChanged(cyStr)
            mX2.setTextIfChanged(mX2Str)
            mY2.setTextIfChanged(cyStr)
            sX1.setTextIfChanged(cxStr)
            sY1.setTextIfChanged(cyStr)
            sX2.setTextIfChanged(sX2Str)
            sY2.setTextIfChanged(sY2Str)
        }

        return col to updatePickFields
    }

    private fun buildCommandRow(
        context: Context,
        cmdName: String,
        inputs: List<EditText>,
        onAppend: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 4f), 0, dp(context, 4f))
        }
        val nameLbl = TextView(context).apply {
            text = cmdName
            setTextColor(Color.parseColor("#FFD8E6DF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(dp(context, 74f), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        row.addView(nameLbl)

        val fieldWrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for ((i, field) in inputs.withIndex()) {
            val lp = field.layoutParams as LinearLayout.LayoutParams
            if (i > 0) lp.leftMargin = dp(context, 4f)
            fieldWrap.addView(field, lp)
        }
        row.addView(fieldWrap, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        row.addView(
            makePillButton(
                context = context,
                text = "+",
                fillColor = Color.parseColor("#FF1E3327"),
                textColor = Color.parseColor("#FF98F5C8"),
                horizontalPadDp = 9f,
                verticalPadDp = 4f,
                onClick = onAppend
            )
        )
        return row
    }

    private fun buildSlideCommandRow(
        context: Context,
        x1: EditText,
        y1: EditText,
        x2: EditText,
        y2: EditText,
        ms: EditText,
        onAppend: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 4f), 0, dp(context, 4f))
        }
        val nameLbl = TextView(context).apply {
            text = "slide"
            setTextColor(Color.parseColor("#FFD8E6DF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(dp(context, 74f), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        row.addView(nameLbl)

        val stacked = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val r1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        r1.addView(x1)
        r1.addView(y1, (y1.layoutParams as LinearLayout.LayoutParams).apply { leftMargin = dp(context, 4f) })

        val r2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 3f), 0, 0)
        }
        r2.addView(x2)
        r2.addView(y2, (y2.layoutParams as LinearLayout.LayoutParams).apply { leftMargin = dp(context, 4f) })
        r2.addView(ms, (ms.layoutParams as LinearLayout.LayoutParams).apply { leftMargin = dp(context, 4f) })

        stacked.addView(r1)
        stacked.addView(r2)
        row.addView(stacked, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        row.addView(
            makePillButton(
                context = context,
                text = "+",
                fillColor = Color.parseColor("#FF1E3327"),
                textColor = Color.parseColor("#FF98F5C8"),
                horizontalPadDp = 9f,
                verticalPadDp = 4f,
                onClick = onAppend
            )
        )
        return row
    }
}

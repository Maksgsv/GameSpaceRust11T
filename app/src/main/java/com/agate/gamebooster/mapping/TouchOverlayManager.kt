package com.agate.gamebooster.mapping

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class TouchOverlayManager(
    context: Context,
    private val touchEngine: TouchEngine
) {

    companion object {
        private const val TAG = "TouchOverlayManager"

        fun resolveOverlayWindowType(): Int {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
        }

        internal fun safeNormToPx(norm: Float, bound: Int, fallbackNorm: Float = 0.5f): Int {
            val safeBound = bound.coerceAtLeast(0)
            val safeNorm = if (norm.isFinite()) norm.coerceIn(0f, 1f) else fallbackNorm.coerceIn(0f, 1f)
            return (safeNorm * safeBound).roundToInt().coerceIn(0, safeBound)
        }
    }

    interface Listener {
        fun onMappingStateChanged(
            nodeCount: Int,
            isEditing: Boolean,
            isVisible: Boolean,
            targetPreviewEnabled: Boolean
        )
    }

    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val nodes = mutableListOf<MappingNodeConfig>()
    private var nextNodeCounter = 1
    private var openPanelNodeId: String? = null
    private var profileBaseWidthPx: Int = 0
    private var profileBaseHeightPx: Int = 0

    private var panelPosLeftPx: Int = -1
    private var panelPosTopPx: Int = -1

    private var macroPickNormX: Float = 0.52f
    private var macroPickNormY: Float = 0.45f
    private val liveMacroDrafts = HashMap<String, String>()

    private var isEditingMode = false
    private var overlayVisible = false
    private var sidebarPausedPlayTriggers = false
    private var targetPreviewEnabled = false
    private var listener: Listener? = null

    private var editorRoot: FrameLayout? = null
    private var editWindowParams: WindowManager.LayoutParams? = null
    private var connectionCanvas: MappingConnectionCanvas? = null
    private var editToolbar: View? = null
    private var inspectorView: View? = null
    private var inspectorPickUpdater: ((Int, Int) -> Unit)? = null

    private var previewRoot: FrameLayout? = null
    private val playTriggerWindows = mutableListOf<View>()

    fun setListener(listener: Listener?) {
        this.listener = listener
        notifyStateChanged()
    }

    fun isInEditMode(): Boolean = isEditingMode
    fun isOverlayVisible(): Boolean = overlayVisible
    fun isTargetPreviewEnabled(): Boolean = targetPreviewEnabled
    fun getNodesSnapshot(): List<MappingNodeConfig> {
        commitLiveMacroDrafts()
        return nodes.toList()
    }

    fun getScreenBounds(): Pair<Int, Int> {
        val (w, h, _) = UinputTouchInjector.resolveDisplayMetrics(windowManager, appContext)
        return w to h
    }

    fun getProfileBounds(): Pair<Int, Int> {
        return if (profileBaseWidthPx > 0 && profileBaseHeightPx > 0) {
            profileBaseWidthPx to profileBaseHeightPx
        } else {
            getScreenBounds()
        }
    }

    fun loadNodes(loadedNodes: List<MappingNodeConfig>, baseWidthPx: Int = 0, baseHeightPx: Int = 0) {
        touchEngine.cancelAll()
        liveMacroDrafts.clear()
        nodes.clear()
        nodes.addAll(loadedNodes)
        profileBaseWidthPx = baseWidthPx
        profileBaseHeightPx = baseHeightPx
        nextNodeCounter = (nodes.size + 1).coerceAtLeast(1)
        openPanelNodeId = null
        rebuildAttachedWindows()
        notifyStateChanged()
    }

    fun setSidebarExpanded(expanded: Boolean) {
        if (sidebarPausedPlayTriggers == expanded) return
        sidebarPausedPlayTriggers = expanded
        if (!isEditingMode && overlayVisible) {
            rebuildAttachedWindows()
        }
    }

    fun toggleEditMode(isEditing: Boolean) {
        if (isEditingMode == isEditing && ((isEditing && editorRoot != null) || !isEditing)) {
            return
        }
        commitLiveMacroDrafts()
        isEditingMode = isEditing
        if (isEditing) {
            touchEngine.pauseInjection()
            if (!overlayVisible) {
                overlayVisible = true
            }
        } else {
            openPanelNodeId = null
        }
        rebuildAttachedWindows()
        notifyStateChanged()
    }

    fun addNode(mode: ActionMode): MappingNodeConfig {
        val idx = nextNodeCounter++
        val stagger = ((nodes.size % 5) * 0.055f)
        val triggerX = (0.18f + stagger).coerceIn(0.10f, 0.85f)
        val triggerY = (0.34f + (nodes.size % 3) * 0.08f).coerceIn(0.15f, 0.85f)

        val defaultTargets = when (mode) {
            ActionMode.TOUCH_REMAP, ActionMode.MULTIPLY -> listOf(
                TargetPoint(x = (triggerX + 0.24f).coerceIn(0.12f, 0.90f), y = triggerY)
            )
            ActionMode.SWIPE -> listOf(
                TargetPoint(x = 0.56f, y = 0.68f),
                TargetPoint(x = 0.56f, y = 0.32f)
            )
            ActionMode.ORDER -> listOf(
                TargetPoint(x = 0.58f, y = 0.42f),
                TargetPoint(x = 0.72f, y = 0.56f)
            )
            ActionMode.MULTI_TOUCH_MACRO -> emptyList()
        }

        val (screenW, screenH) = getScreenBounds()
        if (nodes.isEmpty() || profileBaseWidthPx <= 0 || profileBaseHeightPx <= 0) {
            profileBaseWidthPx = screenW
            profileBaseHeightPx = screenH
        }
        val defaultMacro = if (mode == ActionMode.MULTI_TOUCH_MACRO) {
            val sx = (screenW * 0.60f).roundToInt()
            val sy = (screenH * 0.45f).roundToInt()
            "# Comments\nclick $sx $sy\ndelay 100\n"
        } else {
            MappingNodeConfig.DEFAULT_MACRO_SCRIPT
        }

        val node = MappingNodeConfig(
            label = "K$idx",
            mode = mode,
            triggerX = triggerX,
            triggerY = triggerY,
            targets = defaultTargets,
            macroScript = defaultMacro
        )
        nodes.add(node)
        if (mode == ActionMode.MULTI_TOUCH_MACRO) {
            openPanelNodeId = node.id
            macroPickNormX = 0.60f
            macroPickNormY = 0.45f
        }
        if (overlayVisible) {
            if (isEditingMode && editorRoot != null) {
                refreshEditCanvasInPlace(preserveToolbar = true)
            } else {
                rebuildAttachedWindows()
            }
        }
        notifyStateChanged()
        return node
    }

    fun clearAllNodes() {
        touchEngine.pauseInjection()
        liveMacroDrafts.clear()
        nodes.clear()
        openPanelNodeId = null
        nextNodeCounter = 1
        if (isEditingMode && editorRoot != null && overlayVisible) {
            refreshEditCanvasInPlace(preserveToolbar = true)
        } else {
            rebuildAttachedWindows()
        }
        notifyStateChanged()
    }

    fun setOverlayVisibility(visible: Boolean) {
        if (overlayVisible == visible) return
        commitLiveMacroDrafts()
        overlayVisible = visible
        if (!visible) {
            isEditingMode = false
            openPanelNodeId = null
            touchEngine.pauseInjection()
        }
        rebuildAttachedWindows()
        notifyStateChanged()
    }

    fun setTargetPreviewEnabled(enabled: Boolean) {
        if (targetPreviewEnabled == enabled) return
        targetPreviewEnabled = enabled
        if (overlayVisible) {
            if (isEditingMode && editorRoot != null) {
                refreshEditCanvasInPlace(preserveToolbar = false)
            } else {
                rebuildAttachedWindows()
            }
        }
        notifyStateChanged()
    }

    fun onConfigurationChanged() {
        panelPosLeftPx = -1
        panelPosTopPx = -1
        mainHandler.post {
            if (overlayVisible) {
                rebuildAttachedWindows()
            }
        }
    }

    fun destroy() {
        mainHandler.removeCallbacksAndMessages(null)
        commitLiveMacroDrafts()
        liveMacroDrafts.clear()
        openPanelNodeId = null
        isEditingMode = false
        overlayVisible = false
        sidebarPausedPlayTriggers = false
        listener = null
        touchEngine.pauseInjection()
        detachAllWindows()
    }

    private fun commitLiveMacroDrafts() {
        for ((nodeId, draft) in liveMacroDrafts) {
            val idx = nodes.indexOfFirst { it.id == nodeId }
            if (idx >= 0) {
                nodes[idx] = nodes[idx].copy(macroScript = draft)
            }
        }
        liveMacroDrafts.clear()
    }

    private fun notifyStateChanged() {
        listener?.onMappingStateChanged(
            nodeCount = nodes.size,
            isEditing = isEditingMode,
            isVisible = overlayVisible,
            targetPreviewEnabled = targetPreviewEnabled
        )
    }

    private fun rebuildAttachedWindows() {
        detachAllWindows()
        if (!overlayVisible) {
            touchEngine.pauseInjection()
            return
        }
        if (isEditingMode) {
            touchEngine.pauseInjection()
            attachEditCanvasWindow()
        } else {
            if (nodes.isEmpty()) {
                touchEngine.pauseInjection()
                return
            }
            touchEngine.prepareAsync()
            if (!sidebarPausedPlayTriggers) {
                if (targetPreviewEnabled) {
                    attachPlayTargetPreviewWindow()
                }
                attachPlayTriggerWindows()
            }
        }
    }

    private fun detachAllWindows() {
        editorRoot?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {}
        }
        editorRoot = null
        editWindowParams = null
        connectionCanvas = null
        editToolbar = null
        inspectorView = null
        inspectorPickUpdater = null

        previewRoot?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {}
        }
        previewRoot = null

        touchEngine.cancelAll()
        for (win in playTriggerWindows) {
            try {
                windowManager.removeView(win)
            } catch (_: Exception) {}
        }
        playTriggerWindows.clear()
    }

    private fun createWindowParams(
        width: Int,
        height: Int,
        touchable: Boolean,
        allowTextFocus: Boolean = false,
        xPos: Int = 0,
        yPos: Int = 0
    ): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_SPLIT_TOUCH
        if (!allowTextFocus) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (!touchable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return WindowManager.LayoutParams(
            width,
            height,
            resolveOverlayWindowType(),
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = xPos
            y = yPos
            if (allowTextFocus) {
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachPlayTriggerWindows() {
        val (screenW, screenH) = getScreenBounds()
        for (node in nodes) {
            val safeTriggerSizeDp = if (node.triggerSizeDp.isFinite()) node.triggerSizeDp else 52f
            val sizePx = dp(safeTriggerSizeDp).coerceIn(
                dp(MappingNodeConfig.MIN_TRIGGER_SIZE_DP),
                dp(MappingNodeConfig.MAX_TRIGGER_SIZE_DP)
            )
            val cx = safeNormToPx(node.triggerX, screenW, fallbackNorm = 0.22f)
            val cy = safeNormToPx(node.triggerY, screenH, fallbackNorm = 0.35f)
            val xPos = (cx - sizePx / 2).coerceIn(0, (screenW - sizePx).coerceAtLeast(0))
            val yPos = (cy - sizePx / 2).coerceIn(0, (screenH - sizePx).coerceAtLeast(0))

            val triggerView = TriggerBubbleView(
                context = appContext,
                label = node.label,
                badge = node.mode.badgeCode,
                accentColor = modeColor(node.mode),
                opacity = node.triggerOpacity,
                isEditVisual = false
            )

            triggerView.setOnTouchListener { v, event ->
                val action = event.actionMasked
                when (action) {
                    MotionEvent.ACTION_DOWN -> {
                        (v as? TriggerBubbleView)?.setPressedVisual(true)
                        touchEngine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        (v as? TriggerBubbleView)?.setPressedVisual(false)
                        touchEngine.onTriggerTouch(node, action)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> true
                    else -> false
                }
            }

            val params = createWindowParams(
                width = sizePx,
                height = sizePx,
                touchable = true,
                allowTextFocus = false,
                xPos = xPos,
                yPos = yPos
            )
            try {
                windowManager.addView(triggerView, params)
                playTriggerWindows.add(triggerView)
            } catch (e: Exception) {
                Log.e(TAG, "Failed adding Play Trigger window '${node.label}': ${e.message}")
            }
        }
    }

    private fun attachPlayTargetPreviewWindow() {
        val (screenW, screenH) = getScreenBounds()
        val container = FrameLayout(appContext)
        val canvas = MappingConnectionCanvas(
            context = appContext,
            nodesProvider = { nodes },
            profileBoundsProvider = { getProfileBounds() },
            isEditCanvas = false
        )
        container.addView(canvas, FrameLayout.LayoutParams(screenW, screenH))
        val params = createWindowParams(
            width = WindowManager.LayoutParams.MATCH_PARENT,
            height = WindowManager.LayoutParams.MATCH_PARENT,
            touchable = false
        )
        try {
            windowManager.addView(container, params)
            previewRoot = container
        } catch (e: Exception) {
            Log.e(TAG, "Failed attaching Play preview overlay: ${e.message}")
        }
    }

    private fun attachEditCanvasWindow() {
        val (screenW, screenH) = getScreenBounds()
        val root = FrameLayout(appContext)

        val canvas = MappingConnectionCanvas(
            context = appContext,
            nodesProvider = { nodes },
            profileBoundsProvider = { getProfileBounds() },
            isEditCanvas = true
        )
        root.addView(
            canvas,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        connectionCanvas = canvas

        populateEditableMarkers(root, screenW, screenH)

        val selected = openPanelNodeId?.let { id -> nodes.firstOrNull { it.id == id } }
        if (selected != null) {
            attachMovableNodeInspector(root, selected, screenW, screenH)
        }

        val toolbar = buildEditToolbarView()
        val toolbarLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = dp(44f) }
        root.addView(toolbar, toolbarLp)
        editToolbar = toolbar

        val needsKeyboard = selected?.mode == ActionMode.MULTI_TOUCH_MACRO
        val params = createWindowParams(
            width = WindowManager.LayoutParams.MATCH_PARENT,
            height = WindowManager.LayoutParams.MATCH_PARENT,
            touchable = true,
            allowTextFocus = needsKeyboard
        )
        try {
            windowManager.addView(root, params)
            editorRoot = root
            editWindowParams = params
        } catch (e: Exception) {
            connectionCanvas = null
            editToolbar = null
            inspectorView = null
            inspectorPickUpdater = null
            editorRoot = null
            editWindowParams = null
            isEditingMode = false
            Log.e(TAG, "Failed attaching Edit canvas overlay: ${e.message}")
        }
    }

    private fun buildEditToolbarView(): View {
        return MappingEditorUi.buildTopEditToolbar(
            context = appContext,
            targetPreviewInPlay = targetPreviewEnabled,
            onToggleTargetPreview = { setTargetPreviewEnabled(!targetPreviewEnabled) },
            onAddMode = { mode -> addNode(mode) },
            onClearAll = { clearAllNodes() },
            onDoneEdit = { toggleEditMode(false) }
        )
    }

    private fun refreshEditCanvasInPlace(preserveToolbar: Boolean) {
        val root = editorRoot ?: return rebuildAttachedWindows()
        val (screenW, screenH) = getScreenBounds()
        val existingToolbar = editToolbar

        for (i in root.childCount - 1 downTo 0) {
            val child = root.getChildAt(i)
            if (child === connectionCanvas) continue
            if (preserveToolbar && child === existingToolbar) continue
            root.removeViewAt(i)
        }
        inspectorView = null
        inspectorPickUpdater = null
        if (!preserveToolbar) {
            editToolbar = null
        }

        populateEditableMarkers(root, screenW, screenH)

        val selected = openPanelNodeId?.let { id -> nodes.firstOrNull { it.id == id } }
        if (selected != null) {
            attachMovableNodeInspector(root, selected, screenW, screenH)
        }

        if (preserveToolbar && existingToolbar != null && existingToolbar.parent === root) {
            existingToolbar.bringToFront()
        } else {
            val toolbar = buildEditToolbarView()
            val toolbarLp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = dp(44f) }
            root.addView(toolbar, toolbarLp)
            editToolbar = toolbar
        }

        connectionCanvas?.invalidate()

        val needsKeyboard = selected?.mode == ActionMode.MULTI_TOUCH_MACRO
        val lp = editWindowParams
        if (lp != null) {
            val wasNotFocusable = (lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0
            val shouldBeNotFocusable = !needsKeyboard
            if (wasNotFocusable != shouldBeNotFocusable) {
                lp.flags = if (shouldBeNotFocusable) {
                    lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                } else {
                    lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                }
                lp.softInputMode = if (needsKeyboard) {
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                } else {
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
                }
                try {
                    windowManager.updateViewLayout(root, lp)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed updating edit overlay flags: ${e.message}")
                }
            }
        }
    }

    private fun attachMovableNodeInspector(
        root: FrameLayout,
        selected: MappingNodeConfig,
        screenW: Int,
        screenH: Int
    ) {
        val safePickX = if (macroPickNormX.isFinite()) macroPickNormX.coerceIn(0f, 1f) else 0.52f
        val safePickY = if (macroPickNormY.isFinite()) macroPickNormY.coerceIn(0f, 1f) else 0.45f
        val pickPxX = (safePickX * screenW).roundToInt().coerceIn(0, (screenW - 1).coerceAtLeast(0))
        val pickPxY = (safePickY * screenH).roundToInt().coerceIn(0, (screenH - 1).coerceAtLeast(0))
        inspectorPickUpdater = null

        val panel = MappingEditorUi.buildMovableNodePanel(
            context = appContext,
            node = selected,
            screenW = screenW,
            screenH = screenH,
            pickCoordPx = pickPxX to pickPxY,
            liveMacroTextOverride = liveMacroDrafts[selected.id],
            onMacroScriptEdited = { id, nextText ->
                liveMacroDrafts[id] = nextText
                val idx = nodes.indexOfFirst { it.id == id }
                if (idx >= 0) {
                    nodes[idx] = nodes[idx].copy(macroScript = nextText)
                    connectionCanvas?.invalidate()
                }
            },
            onUpdateNode = { updated -> replaceNode(updated) },
            onDeleteNode = { id ->
                liveMacroDrafts.remove(id)
                nodes.removeAll { it.id == id }
                openPanelNodeId = null
                refreshEditCanvasInPlace(preserveToolbar = true)
                notifyStateChanged()
            },
            onDonePanel = {
                commitLiveMacroDrafts()
                openPanelNodeId = null
                refreshEditCanvasInPlace(preserveToolbar = true)
                notifyStateChanged()
            },
            onPanelDragged = { leftPx, topPx ->
                panelPosLeftPx = leftPx
                panelPosTopPx = topPx
            },
            onPickCoordUpdaterReady = { updater ->
                inspectorPickUpdater = updater
            }
        )

        val panelLp = (panel.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = Gravity.TOP or Gravity.START
            val estWidth = width.takeIf { it > 0 } ?: dp(300f)
            val maxLeft = (screenW - estWidth).coerceAtLeast(0)
            val minTop = dp(40f)
            val maxTop = (screenH - dp(240f)).coerceAtLeast(minTop)
            leftMargin = if (panelPosLeftPx >= 0) {
                panelPosLeftPx.coerceIn(0, maxLeft)
            } else {
                val placeLeft = selected.triggerX > 0.48f
                if (placeLeft) dp(18f) else (screenW - estWidth - dp(56f)).coerceAtLeast(0)
            }
            topMargin = if (panelPosTopPx >= 0) {
                panelPosTopPx.coerceIn(minTop, maxTop)
            } else {
                dp(96f).coerceIn(minTop, maxTop)
            }
        }
        root.addView(panel, panelLp)
        inspectorView = panel
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun populateEditableMarkers(root: FrameLayout, screenW: Int, screenH: Int) {
        val targetSizePx = dp(44f)
        val touchSlopPx = dp(10f).toFloat()

        for (node in nodes) {
            val accent = modeColor(node.mode)
            val isOpen = (node.id == openPanelNodeId)

            val safeTriggerSizeDp = if (node.triggerSizeDp.isFinite()) node.triggerSizeDp else 52f
            val triggerSizePx = dp(safeTriggerSizeDp).coerceIn(
                dp(MappingNodeConfig.MIN_TRIGGER_SIZE_DP),
                dp(MappingNodeConfig.MAX_TRIGGER_SIZE_DP)
            )
            val triggerView = TriggerBubbleView(
                context = appContext,
                label = node.label,
                badge = node.mode.badgeCode,
                accentColor = accent,
                opacity = 0.92f,
                isEditVisual = true,
                isSelected = isOpen
            )
            val tLp = FrameLayout.LayoutParams(triggerSizePx, triggerSizePx).apply {
                leftMargin = (safeNormToPx(node.triggerX, screenW, fallbackNorm = 0.22f) - triggerSizePx / 2)
                    .coerceIn(0, (screenW - triggerSizePx).coerceAtLeast(0))
                topMargin = (safeNormToPx(node.triggerY, screenH, fallbackNorm = 0.35f) - triggerSizePx / 2)
                    .coerceIn(0, (screenH - triggerSizePx).coerceAtLeast(0))
            }
            attachDragHandler(
                view = triggerView,
                viewSizePx = triggerSizePx,
                screenW = screenW,
                screenH = screenH,
                slopPx = touchSlopPx,
                onTap = {
                    commitLiveMacroDrafts()
                    openPanelNodeId = if (openPanelNodeId == node.id) null else node.id
                    refreshEditCanvasInPlace(preserveToolbar = true)
                },
                onMoved = { normX, normY ->
                    updateNodeInPlace(node.id) { it.copy(triggerX = normX, triggerY = normY) }
                }
            )
            root.addView(triggerView, tLp)

            if (node.mode != ActionMode.MULTI_TOUCH_MACRO) {
                for ((tIdx, target) in node.targets.withIndex()) {
                    val tLabel = when (node.mode) {
                        ActionMode.SWIPE -> if (tIdx == 0) "S" else "E"
                        ActionMode.ORDER -> "${tIdx + 1}"
                        else -> "T"
                    }
                    val targetView = TargetReticleView(
                        context = appContext,
                        caption = "${node.label}:$tLabel",
                        accentColor = accent
                    )
                    val mLp = FrameLayout.LayoutParams(targetSizePx, targetSizePx).apply {
                        leftMargin = (safeNormToPx(target.x, screenW) - targetSizePx / 2)
                            .coerceIn(0, (screenW - targetSizePx).coerceAtLeast(0))
                        topMargin = (safeNormToPx(target.y, screenH) - targetSizePx / 2)
                            .coerceIn(0, (screenH - targetSizePx).coerceAtLeast(0))
                    }
                    attachDragHandler(
                        view = targetView,
                        viewSizePx = targetSizePx,
                        screenW = screenW,
                        screenH = screenH,
                        slopPx = touchSlopPx,
                        onTap = {
                            commitLiveMacroDrafts()
                            openPanelNodeId = node.id
                            refreshEditCanvasInPlace(preserveToolbar = true)
                        },
                        onMoved = { normX, normY ->
                            updateNodeInPlace(node.id) { cur ->
                                cur.copy(
                                    targets = cur.targets.map {
                                        if (it.id == target.id) it.copy(x = normX, y = normY) else it
                                    }
                                )
                            }
                        }
                    )
                    root.addView(targetView, mLp)
                }
            } else if (isOpen) {

                val pickView = TargetReticleView(
                    context = appContext,
                    caption = "${node.label}:Pick",
                    accentColor = Color.parseColor("#FF4FC3F7")
                )
                val pLp = FrameLayout.LayoutParams(targetSizePx, targetSizePx).apply {
                    leftMargin = (safeNormToPx(macroPickNormX, screenW, fallbackNorm = 0.52f) - targetSizePx / 2)
                        .coerceIn(0, (screenW - targetSizePx).coerceAtLeast(0))
                    topMargin = (safeNormToPx(macroPickNormY, screenH, fallbackNorm = 0.45f) - targetSizePx / 2)
                        .coerceIn(0, (screenH - targetSizePx).coerceAtLeast(0))
                }
                attachDragHandler(
                    view = pickView,
                    viewSizePx = targetSizePx,
                    screenW = screenW,
                    screenH = screenH,
                    slopPx = touchSlopPx,
                    onTap = {},
                    onMoved = { normX, normY ->
                        macroPickNormX = normX
                        macroPickNormY = normY
                        val px = (normX * screenW).roundToInt().coerceIn(0, (screenW - 1).coerceAtLeast(0))
                        val py = (normY * screenH).roundToInt().coerceIn(0, (screenH - 1).coerceAtLeast(0))
                        inspectorPickUpdater?.invoke(px, py)
                    }
                )
                root.addView(pickView, pLp)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragHandler(
        view: View,
        viewSizePx: Int,
        screenW: Int,
        screenH: Int,
        slopPx: Float,
        onTap: () -> Unit,
        onMoved: (normX: Float, normY: Float) -> Unit
    ) {
        var downRawX = 0f
        var downRawY = 0f
        var startLeft = 0
        var startTop = 0
        var dragged = false

        view.setOnTouchListener { v, ev ->
            val lp = v.layoutParams as? FrameLayout.LayoutParams ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startLeft = lp.leftMargin
                    startTop = lp.topMargin
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!ev.rawX.isFinite() || !ev.rawY.isFinite()) return@setOnTouchListener true
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!dragged && (abs(dx) > slopPx || abs(dy) > slopPx)) {
                        dragged = true
                    }
                    if (dragged) {
                        val maxLeft = (screenW - viewSizePx).coerceAtLeast(0)
                        val maxTop = (screenH - viewSizePx).coerceAtLeast(0)
                        val nextLeft = (startLeft + dx.roundToInt()).coerceIn(0, maxLeft)
                        val nextTop = (startTop + dy.roundToInt()).coerceIn(0, maxTop)
                        lp.leftMargin = nextLeft
                        lp.topMargin = nextTop
                        v.layoutParams = lp
                        val centerX = nextLeft + viewSizePx / 2f
                        val centerY = nextTop + viewSizePx / 2f
                        onMoved(
                            (centerX / screenW.coerceAtLeast(1).toFloat()).coerceIn(0.02f, 0.98f),
                            (centerY / screenH.coerceAtLeast(1).toFloat()).coerceIn(0.03f, 0.97f)
                        )
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        onTap()
                    }
                    dragged = false
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    dragged = false
                    true
                }
                else -> false
            }
        }
    }

    private fun updateNodeInPlace(nodeId: String, transform: (MappingNodeConfig) -> MappingNodeConfig) {
        val idx = nodes.indexOfFirst { it.id == nodeId }
        if (idx >= 0) {
            nodes[idx] = transform(nodes[idx])
            connectionCanvas?.invalidate()
        }
    }

    private fun replaceNode(updated: MappingNodeConfig) {
        val idx = nodes.indexOfFirst { it.id == updated.id }
        if (idx >= 0) {
            nodes[idx] = updated
            if (isEditingMode && editorRoot != null && overlayVisible) {
                refreshEditCanvasInPlace(preserveToolbar = true)
            } else {
                rebuildAttachedWindows()
            }
            notifyStateChanged()
        }
    }

    private fun dp(value: Float): Int {
        if (!value.isFinite()) return 0
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, appContext.resources.displayMetrics).toInt()
    }

    private fun modeColor(mode: ActionMode): Int = when (mode) {
        ActionMode.TOUCH_REMAP -> Color.parseColor("#FF98F5C8")
        ActionMode.MULTIPLY -> Color.parseColor("#FFFFB74D")
        ActionMode.SWIPE -> Color.parseColor("#FF4FC3F7")
        ActionMode.ORDER -> Color.parseColor("#FFCE93D8")
        ActionMode.MULTI_TOUCH_MACRO -> Color.parseColor("#FFFF8A65")
    }

    private data class MacroCacheEntry(
        val script: String,
        val screenW: Int,
        val screenH: Int,
        val visual: MacroVisualOverlay
    )

    private inner class MappingConnectionCanvas(
        context: Context,
        private val nodesProvider: () -> List<MappingNodeConfig>,
        private val profileBoundsProvider: () -> Pair<Int, Int>,
        private val isEditCanvas: Boolean
    ) : View(context) {

        private val arrowPath = Path()
        private val macroVisualCache = HashMap<String, MacroCacheEntry>()

        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2f).toFloat()
            pathEffect = DashPathEffect(floatArrayOf(dp(6f).toFloat(), dp(4f).toFloat()), 0f)
        }
        private val solidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2.2f).toFloat()
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val previewRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1.5f).toFloat()
        }
        private val previewTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = dp(9f).toFloat()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            if (isEditCanvas) {
                canvas.drawColor(Color.argb(46, 6, 12, 9))
            }

            val currentNodes = nodesProvider()
            var macroNodeCount = 0
            for (node in currentNodes) {
                if (!node.triggerX.isFinite() || !node.triggerY.isFinite()) continue
                val baseColor = modeColor(node.mode)
                val alpha = if (isEditCanvas) 205 else 95
                linePaint.color = withAlpha(baseColor, alpha)
                solidPaint.color = withAlpha(baseColor, alpha)
                arrowPaint.color = withAlpha(baseColor, alpha)

                val tx = node.triggerX * w
                val ty = node.triggerY * h
                if (!tx.isFinite() || !ty.isFinite()) continue

                if (node.mode != ActionMode.MULTI_TOUCH_MACRO) {
                    if (node.mode == ActionMode.SWIPE && node.targets.size >= 2) {
                        val s = node.targets[0]
                        val e = node.targets[1]
                        if (s.x.isFinite() && s.y.isFinite() && e.x.isFinite() && e.y.isFinite()) {
                            val x1 = s.x * w
                            val y1 = s.y * h
                            val x2 = e.x * w
                            val y2 = e.y * h
                            canvas.drawLine(tx, ty, x1, y1, linePaint)
                            drawArrowLine(canvas, x1, y1, x2, y2, solidPaint, arrowPaint)
                        }
                    } else {
                        for ((idx, target) in node.targets.withIndex()) {
                            if (!target.x.isFinite() || !target.y.isFinite()) continue
                            val px = target.x * w
                            val py = target.y * h
                            canvas.drawLine(tx, ty, px, py, linePaint)
                            if (node.mode == ActionMode.ORDER && idx > 0) {
                                val prev = node.targets[idx - 1]
                                if (prev.x.isFinite() && prev.y.isFinite()) {
                                    drawArrowLine(canvas, prev.x * w, prev.y * h, px, py, solidPaint, arrowPaint)
                                }
                            }
                        }
                    }
                    if (!isEditCanvas) {
                        for ((idx, target) in node.targets.withIndex()) {
                            if (!target.x.isFinite() || !target.y.isFinite()) continue
                            drawPreviewReticle(canvas, target.x * w, target.y * h, "${node.label}:${idx + 1}", baseColor)
                        }
                    }
                } else {
                    macroNodeCount++
                    val script = liveMacroDrafts[node.id] ?: node.macroScript
                    val (baseW, baseH) = profileBoundsProvider()
                    val cached = macroVisualCache[node.id]
                    val visual = if (cached != null &&
                        cached.script == script &&
                        cached.screenW == baseW &&
                        cached.screenH == baseH
                    ) {
                        cached.visual
                    } else {
                        MacroScriptParser.extractVisualOverlay(script, baseW, baseH).also { parsed ->
                            macroVisualCache[node.id] = MacroCacheEntry(script, baseW, baseH, parsed)
                        }
                    }
                    var prevX = tx
                    var prevY = ty
                    for (pt in visual.points) {
                        if (!pt.normX.isFinite() || !pt.normY.isFinite()) continue
                        val px = pt.normX * w
                        val py = pt.normY * h
                        canvas.drawLine(prevX, prevY, px, py, linePaint)
                        drawPreviewReticle(canvas, px, py, pt.label, baseColor)
                        if (!pt.isMulti) {
                            prevX = px
                            prevY = py
                        }
                    }
                    for (sw in visual.swipes) {
                        if (!sw.normX1.isFinite() || !sw.normY1.isFinite() ||
                            !sw.normX2.isFinite() || !sw.normY2.isFinite()
                        ) {
                            continue
                        }
                        val sx = sw.normX1 * w
                        val sy = sw.normY1 * h
                        val ex = sw.normX2 * w
                        val ey = sw.normY2 * h
                        canvas.drawLine(prevX, prevY, sx, sy, linePaint)
                        drawArrowLine(canvas, sx, sy, ex, ey, solidPaint, arrowPaint)
                        drawPreviewReticle(canvas, sx, sy, "${sw.label}a", baseColor)
                        drawPreviewReticle(canvas, ex, ey, "${sw.label}b", baseColor)
                        prevX = ex
                        prevY = ey
                    }
                }
            }
            if (macroNodeCount == 0 && macroVisualCache.isNotEmpty()) {
                macroVisualCache.clear()
            } else if (macroVisualCache.size > macroNodeCount) {
                macroVisualCache.keys.retainAll { cachedId ->
                    currentNodes.any { it.mode == ActionMode.MULTI_TOUCH_MACRO && it.id == cachedId }
                }
            }
        }

        private fun drawPreviewReticle(canvas: Canvas, x: Float, y: Float, tag: String, color: Int) {
            previewRingPaint.color = withAlpha(color, if (isEditCanvas) 210 else 130)
            previewTextPaint.color = withAlpha(color, if (isEditCanvas) 235 else 150)
            canvas.drawCircle(x, y, dp(10f).toFloat(), previewRingPaint)
            canvas.drawText(tag, x, y - dp(12f), previewTextPaint)
        }

        private fun drawArrowLine(
            canvas: Canvas,
            x1: Float,
            y1: Float,
            x2: Float,
            y2: Float,
            stroke: Paint,
            fill: Paint
        ) {
            if (!x1.isFinite() || !y1.isFinite() || !x2.isFinite() || !y2.isFinite()) return
            canvas.drawLine(x1, y1, x2, y2, stroke)
            val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
            val headLen = dp(9f).toFloat()
            arrowPath.reset()
            arrowPath.moveTo(x2, y2)
            arrowPath.lineTo(
                (x2 - headLen * cos(angle - Math.PI / 6.0)).toFloat(),
                (y2 - headLen * sin(angle - Math.PI / 6.0)).toFloat()
            )
            arrowPath.lineTo(
                (x2 - headLen * cos(angle + Math.PI / 6.0)).toFloat(),
                (y2 - headLen * sin(angle + Math.PI / 6.0)).toFloat()
            )
            arrowPath.close()
            canvas.drawPath(arrowPath, fill)
        }

        private fun withAlpha(color: Int, alpha: Int): Int =
            Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    private inner class TriggerBubbleView(
        context: Context,
        private val label: String,
        private val badge: String,
        private val accentColor: Int,
        private val opacity: Float,
        private val isEditVisual: Boolean,
        private val isSelected: Boolean = false
    ) : View(context) {

        private var pressed = false
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
        }

        fun setPressedVisual(down: Boolean) {
            if (pressed != down) {
                pressed = down
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = (minOf(width, height) / 2f - dp(2.5f)).coerceAtLeast(8f)
            val safeOpacity = if (opacity.isFinite()) opacity else 0.72f
            val effectiveAlpha = if (pressed) 1.0f else safeOpacity.coerceIn(0.18f, 1.0f)

            bgPaint.color = if (pressed) {
                Color.argb((220 * effectiveAlpha).toInt(), Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            } else {
                Color.argb((185 * effectiveAlpha).toInt(), 16, 24, 20)
            }
            ringPaint.strokeWidth = dp(if (isSelected || pressed) 2.2f else 1.4f).toFloat()
            ringPaint.color = Color.argb(
                (235 * effectiveAlpha).toInt(),
                if (isSelected) 255 else Color.red(accentColor),
                if (isSelected) 255 else Color.green(accentColor),
                if (isSelected) 255 else Color.blue(accentColor)
            )

            canvas.drawCircle(cx, cy, r, bgPaint)
            canvas.drawCircle(cx, cy, r, ringPaint)

            textPaint.color = if (pressed) Color.parseColor("#FF082115") else Color.argb((245 * effectiveAlpha).toInt(), 240, 248, 244)
            textPaint.textSize = (r * 0.56f).coerceIn(dp(10f).toFloat(), dp(16f).toFloat())
            canvas.drawText(label, cx, cy + textPaint.textSize * 0.14f, textPaint)

            if (isEditVisual || pressed) {
                subPaint.color = if (pressed) Color.parseColor("#FF082115") else accentColor
                subPaint.textSize = (r * 0.34f).coerceIn(dp(7f).toFloat(), dp(10f).toFloat())
                canvas.drawText(badge, cx, cy + textPaint.textSize * 0.72f, subPaint)
            }
        }
    }

    private inner class TargetReticleView(
        context: Context,
        private val caption: String,
        private val accentColor: Int
    ) : View(context) {

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
            textSize = dp(9f).toFloat()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = (minOf(width, height) / 2f - dp(4f)).coerceAtLeast(8f)

            fillPaint.color = Color.argb(190, 12, 18, 15)
            ringPaint.color = accentColor
            ringPaint.strokeWidth = dp(1.8f).toFloat()

            canvas.drawCircle(cx, cy, r, fillPaint)
            canvas.drawCircle(cx, cy, r, ringPaint)
            canvas.drawCircle(cx, cy, dp(2.2f).toFloat(), ringPaint)
            textPaint.color = accentColor
            canvas.drawText(caption, cx, cy - r * 0.25f, textPaint)
        }
    }
}

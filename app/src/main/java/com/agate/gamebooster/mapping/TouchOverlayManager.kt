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
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.util.concurrent.TimeUnit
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
        private val ERROR_TOAST_COOLDOWN_NS = TimeUnit.SECONDS.toNanos(4L)
        private val LABEL_COUNTER_REGEX = Regex("^K(\\d+)$")

        fun resolveOverlayWindowType(): Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        internal fun safeNormToPx(norm: Float, bound: Int, fallbackNorm: Float = 0.5f): Int {
            val safeBound = bound.coerceAtLeast(0)
            val safeNorm = if (norm.isFinite()) norm.coerceIn(0f, 1f) else fallbackNorm.coerceIn(0f, 1f)
            return (safeNorm * safeBound).roundToInt().coerceIn(0, safeBound)
        }

        internal fun safeNormToCoordPx(norm: Float, bound: Int, fallbackNorm: Float = 0.5f): Int {
            val safeBound = bound.coerceAtLeast(0)
            val maxCoord = (safeBound - 1).coerceAtLeast(0)
            val safeNorm = if (norm.isFinite()) norm.coerceIn(0f, 1f) else fallbackNorm.coerceIn(0f, 1f)
            return (safeNorm * safeBound).roundToInt().coerceIn(0, maxCoord)
        }

        internal fun screenNormToProfileCoordPx(
            normX: Float,
            normY: Float,
            profileBounds: Pair<Int, Int>
        ): Pair<Int, Int> {
            return safeNormToCoordPx(normX, profileBounds.first) to
                safeNormToCoordPx(normY, profileBounds.second)
        }

        internal fun computeNextNodeCounter(existingNodes: List<MappingNodeConfig>): Int {
            var maxLabelNum = 0
            for (node in existingNodes) {
                val match = LABEL_COUNTER_REGEX.matchEntire(node.label.trim())
                val num = match?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (num != null && num > maxLabelNum) {
                    maxLabelNum = num
                }
            }
            return (maxOf(existingNodes.size, maxLabelNum) + 1).coerceAtLeast(1)
        }

        internal fun previewTargetSuffix(mode: ActionMode, targetIndex: Int): String = when (mode) {
            ActionMode.SWIPE -> if (targetIndex == 0) "S" else "E"
            ActionMode.ORDER -> "${targetIndex + 1}"
            else -> "T"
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
    private val resolvedWindowPair = UinputTouchInjector.resolveWindowManager(context)
    private val uiContext = resolvedWindowPair.first
    private val windowManager = resolvedWindowPair.second
    private val mainHandler = Handler(Looper.getMainLooper())

    private val nodes = mutableListOf<MappingNodeConfig>()
    private var nextNodeCounter = 1
    private var openPanelNodeId: String? = null

    @Volatile
    private var profileBounds: Pair<Int, Int>? = null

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

    private var hasShownErrorToast = false
    private var lastErrorToastNs = 0L
    private var lastImeBottomPx = 0

    private var editorRoot: FrameLayout? = null
    private var editWindowParams: WindowManager.LayoutParams? = null
    private var connectionCanvas: MappingConnectionCanvas? = null
    private var editToolbar: View? = null
    private var inspectorView: View? = null
    private var inspectorPickUpdater: ((Int, Int) -> Unit)? = null
    private var inspectorNodeCoordsUpdater: ((MappingNodeConfig) -> Unit)? = null

    private var previewRoot: FrameLayout? = null
    private val playTriggerWindows = mutableListOf<TriggerBubbleView>()

    init {
        touchEngine.setErrorListener { msg ->
            postErrorFeedback(msg)
        }
    }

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
        val (w, h, _) = UinputTouchInjector.resolveDisplayMetrics(windowManager, uiContext)
        return w to h
    }

    fun getProfileBounds(): Pair<Int, Int> {
        val current = profileBounds
        return if (current != null && current.first > 0 && current.second > 0) {
            current
        } else {
            getScreenBounds()
        }
    }

    fun loadNodes(loadedNodes: List<MappingNodeConfig>, baseWidthPx: Int = 0, baseHeightPx: Int = 0) {
        liveMacroDrafts.clear()
        nodes.clear()
        nodes.addAll(loadedNodes)
        profileBounds = if (baseWidthPx > 0 && baseHeightPx > 0) {
            baseWidthPx to baseHeightPx
        } else {
            null
        }
        nextNodeCounter = computeNextNodeCounter(nodes)
        openPanelNodeId = null
        rebuildAttachedWindows(forceCancelEngine = true)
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

        val currentProfileBounds = profileBounds
        val activeBounds = if (
            nodes.isEmpty() ||
            currentProfileBounds == null ||
            currentProfileBounds.first <= 0 ||
            currentProfileBounds.second <= 0
        ) {
            getScreenBounds().also { profileBounds = it }
        } else {
            currentProfileBounds
        }
        val defaultMacro = if (mode == ActionMode.MULTI_TOUCH_MACRO) {
            val (sx, sy) = screenNormToProfileCoordPx(0.60f, 0.45f, activeBounds)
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
        liveMacroDrafts.clear()
        nodes.clear()
        openPanelNodeId = null
        nextNodeCounter = 1
        if (isEditingMode && editorRoot != null && overlayVisible) {
            touchEngine.pauseInjection()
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
        touchEngine.setErrorListener(null)
        mainHandler.removeCallbacksAndMessages(null)
        commitLiveMacroDrafts()
        liveMacroDrafts.clear()
        openPanelNodeId = null
        isEditingMode = false
        overlayVisible = false
        sidebarPausedPlayTriggers = false
        listener = null
        detachAllWindows(cancelEngine = false)
        touchEngine.pauseInjection()
    }

    fun onInjectorErrorChanged(error: String?) {
        mainHandler.post {
            val hasError = !error.isNullOrBlank()
            for (bubble in playTriggerWindows) {
                bubble.setErrorVisual(hasError)
            }
            if (hasError) {
                postErrorFeedback(error!!)
            } else {
                hasShownErrorToast = false
            }
        }
    }

    private fun postErrorFeedback(message: String) {
        if (message.isBlank()) return
        mainHandler.post {
            val hasDaemonErr = touchEngine.getLastInjectorError() != null
            for (bubble in playTriggerWindows) {
                bubble.setErrorVisual(hasDaemonErr)
            }
            val nowNs = System.nanoTime()
            val shouldToast = !hasShownErrorToast || (nowNs - lastErrorToastNs >= ERROR_TOAST_COOLDOWN_NS)
            if (shouldToast) {
                hasShownErrorToast = true
                lastErrorToastNs = nowNs
                try {
                    Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed showing overlay status toast: ${e.message}")
                }
            }
        }
    }

    private fun handleEditBackPressed() {
        if (!isEditingMode) return
        if (openPanelNodeId != null) {
            commitLiveMacroDrafts()
            openPanelNodeId = null
            refreshEditCanvasInPlace(preserveToolbar = true)
            notifyStateChanged()
        } else {
            toggleEditMode(false)
        }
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

    private fun rebuildAttachedWindows(forceCancelEngine: Boolean = false) {
        val willPauseEngine = !overlayVisible || isEditingMode || nodes.isEmpty()
        detachAllWindows(cancelEngine = !willPauseEngine && (forceCancelEngine || playTriggerWindows.isNotEmpty()))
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

    private fun detachAllWindows(cancelEngine: Boolean = true) {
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
        inspectorNodeCoordsUpdater = null
        lastImeBottomPx = 0

        previewRoot?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {}
        }
        previewRoot = null

        if (cancelEngine) {
            touchEngine.cancelAll()
        }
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
        focusable: Boolean = false,
        allowTextFocus: Boolean = false,
        xPos: Int = 0,
        yPos: Int = 0
    ): WindowManager.LayoutParams {
        val effectiveFocusable = focusable || allowTextFocus
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_SPLIT_TOUCH
        if (!allowTextFocus) {
            flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        }
        if (!effectiveFocusable) {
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
            softInputMode = when {
                allowTextFocus -> WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                effectiveFocusable -> WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                else -> WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
            }
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = if (allowTextFocus) WindowInsets.Type.ime() else 0
            }
        }
    }

    private fun applyImeShiftForInspector(imeBottomPx: Int) {
        lastImeBottomPx = imeBottomPx.coerceAtLeast(0)
        val panel = inspectorView ?: return
        val root = editorRoot ?: return
        if (imeBottomPx <= 0) {
            if (panel.translationY != 0f) {
                panel.translationY = 0f
            }
            return
        }
        val rootHeight = root.height
        if (rootHeight <= 0) return
        val visibleBottom = rootHeight - imeBottomPx - dp(8f)
        val panelLp = panel.layoutParams as? FrameLayout.LayoutParams ?: return
        val panelHeight = panel.height.takeIf { it > 0 } ?: dp(280f)
        val panelBottom = panelLp.topMargin + panelHeight
        val overlap = panelBottom - visibleBottom
        panel.translationY = if (overlap > 0) {
            val maxShift = (panelLp.topMargin - dp(12f)).coerceAtLeast(0)
            -overlap.coerceAtMost(maxShift).toFloat()
        } else {
            0f
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachPlayTriggerWindows() {
        val (screenW, screenH) = getScreenBounds()
        val hasInitialError = touchEngine.getLastInjectorError() != null
        for (node in nodes) {
            val safeTriggerSizeDp = if (node.triggerSizeDp.isFinite()) {
                node.triggerSizeDp
            } else {
                MappingNodeConfig.DEFAULT_TRIGGER_SIZE_DP
            }
            val sizePx = dp(safeTriggerSizeDp).coerceIn(
                dp(MappingNodeConfig.MIN_TRIGGER_SIZE_DP),
                dp(MappingNodeConfig.MAX_TRIGGER_SIZE_DP)
            )
            val cx = safeNormToPx(node.triggerX, screenW, fallbackNorm = 0.22f)
            val cy = safeNormToPx(node.triggerY, screenH, fallbackNorm = 0.35f)
            val xPos = (cx - sizePx / 2).coerceIn(0, (screenW - sizePx).coerceAtLeast(0))
            val yPos = (cy - sizePx / 2).coerceIn(0, (screenH - sizePx).coerceAtLeast(0))

            val triggerView = TriggerBubbleView(
                context = uiContext,
                label = node.label,
                badge = node.mode.badgeCode,
                accentColor = modeColor(node.mode),
                opacity = node.triggerOpacity,
                isEditVisual = false
            ).apply {
                setErrorVisual(hasInitialError)
            }

            triggerView.setOnTouchListener { v, event ->
                val bubble = v as? TriggerBubbleView
                val action = event.actionMasked
                when (action) {
                    MotionEvent.ACTION_DOWN -> {
                        bubble?.setPressedVisual(true)
                        touchEngine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        bubble?.setPressedVisual(false)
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
                focusable = false,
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

        if (nodes.isNotEmpty() && playTriggerWindows.isEmpty()) {
            previewRoot?.let {
                try {
                    windowManager.removeView(it)
                } catch (_: Exception) {}
            }
            previewRoot = null
            overlayVisible = false
            touchEngine.pauseInjection()
            postErrorFeedback("Unable to display touch mapping overlay")
            notifyStateChanged()
        }
    }

    private fun attachPlayTargetPreviewWindow() {
        val container = FrameLayout(uiContext)
        val canvas = MappingConnectionCanvas(
            context = uiContext,
            nodesProvider = { nodes },
            isEditCanvas = false
        )
        val (baseW, baseH) = getProfileBounds()
        canvas.syncMacroVisuals(nodes, baseW, baseH)
        container.addView(
            canvas,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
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
        val (baseW, baseH) = getProfileBounds()
        val root = EditOverlayRoot(uiContext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            root.setOnApplyWindowInsetsListener { _, insets ->
                val imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
                applyImeShiftForInspector(imeBottom)
                insets
            }
        }

        val canvas = MappingConnectionCanvas(
            context = uiContext,
            nodesProvider = { nodes },
            isEditCanvas = true
        )
        canvas.syncMacroVisuals(nodes, baseW, baseH)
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
            focusable = true,
            allowTextFocus = needsKeyboard
        )
        try {
            windowManager.addView(root, params)
            editorRoot = root
            editWindowParams = params
            if (!needsKeyboard) {
                root.requestFocus()
            }
        } catch (e: Exception) {
            connectionCanvas = null
            editToolbar = null
            inspectorView = null
            inspectorPickUpdater = null
            inspectorNodeCoordsUpdater = null
            editorRoot = null
            editWindowParams = null
            isEditingMode = false
            overlayVisible = false
            touchEngine.pauseInjection()
            Log.e(TAG, "Failed attaching Edit canvas overlay: ${e.message}")
            postErrorFeedback("Unable to open touch mapping editor")
            notifyStateChanged()
        }
    }

    private fun buildEditToolbarView(): View {
        return MappingEditorUi.buildTopEditToolbar(
            context = uiContext,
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
        val (baseW, baseH) = getProfileBounds()
        val existingToolbar = editToolbar

        for (i in root.childCount - 1 downTo 0) {
            val child = root.getChildAt(i)
            if (child === connectionCanvas) continue
            if (preserveToolbar && child === existingToolbar) continue
            root.removeViewAt(i)
        }
        inspectorView = null
        inspectorPickUpdater = null
        inspectorNodeCoordsUpdater = null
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

        connectionCanvas?.syncMacroVisuals(nodes, baseW, baseH)
        connectionCanvas?.invalidate()

        val needsKeyboard = selected?.mode == ActionMode.MULTI_TOUCH_MACRO
        val lp = editWindowParams
        if (lp != null) {
            val hadNoLimits = (lp.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0
            val shouldHaveNoLimits = !needsKeyboard
            val desiredSoftInput = if (needsKeyboard) {
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            } else {
                WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
            }
            val needsFitInsetsChange = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                lp.fitInsetsTypes != (if (needsKeyboard) WindowInsets.Type.ime() else 0)
            if (hadNoLimits != shouldHaveNoLimits || lp.softInputMode != desiredSoftInput || needsFitInsetsChange) {
                lp.flags = if (shouldHaveNoLimits) {
                    lp.flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                } else {
                    lp.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS.inv()
                }
                lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                lp.softInputMode = desiredSoftInput
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    lp.fitInsetsTypes = if (needsKeyboard) WindowInsets.Type.ime() else 0
                }
                try {
                    windowManager.updateViewLayout(root, lp)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed updating edit overlay flags: ${e.message}")
                }
            }
        }
        if (!needsKeyboard) {
            lastImeBottomPx = 0
            inspectorView?.translationY = 0f
            root.requestFocus()
        } else {
            if (lastImeBottomPx > 0) {
                applyImeShiftForInspector(lastImeBottomPx)
            }
            root.requestApplyInsets()
        }
    }

    private fun attachMovableNodeInspector(
        root: FrameLayout,
        selected: MappingNodeConfig,
        screenW: Int,
        screenH: Int
    ) {
        val currentProfileBounds = getProfileBounds()
        val (profileW, profileH) = currentProfileBounds
        val safePickX = if (macroPickNormX.isFinite()) macroPickNormX.coerceIn(0f, 1f) else 0.52f
        val safePickY = if (macroPickNormY.isFinite()) macroPickNormY.coerceIn(0f, 1f) else 0.45f
        val pickCoordPx = screenNormToProfileCoordPx(safePickX, safePickY, currentProfileBounds)
        inspectorPickUpdater = null
        inspectorNodeCoordsUpdater = null

        val panel = MappingEditorUi.buildMovableNodePanel(
            context = uiContext,
            node = selected,
            screenW = screenW,
            screenH = screenH,
            profileW = profileW,
            profileH = profileH,
            pickCoordPx = pickCoordPx,
            liveMacroTextOverride = liveMacroDrafts[selected.id],
            onMacroScriptEdited = { id, nextText, parsed ->
                liveMacroDrafts[id] = nextText
                val idx = nodes.indexOfFirst { it.id == id }
                if (idx >= 0) {
                    nodes[idx] = nodes[idx].copy(macroScript = nextText)
                    val (bw, bh) = getProfileBounds()
                    connectionCanvas?.putMacroVisual(id, nextText, bw, bh, parsed)
                    connectionCanvas?.invalidate()
                }
            },
            onUpdateNode = { nodeId, transform ->
                updateNodeAndRefresh(nodeId, transform)
            },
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
            },
            onNodeCoordsUpdaterReady = { updater ->
                inspectorNodeCoordsUpdater = updater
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
        val halfTargetPx = targetSizePx / 2
        val touchSlopPx = dp(10f).toFloat()

        for (node in nodes) {
            val accent = modeColor(node.mode)
            val isOpen = (node.id == openPanelNodeId)

            val safeTriggerSizeDp = if (node.triggerSizeDp.isFinite()) {
                node.triggerSizeDp
            } else {
                MappingNodeConfig.DEFAULT_TRIGGER_SIZE_DP
            }
            val triggerSizePx = dp(safeTriggerSizeDp).coerceIn(
                dp(MappingNodeConfig.MIN_TRIGGER_SIZE_DP),
                dp(MappingNodeConfig.MAX_TRIGGER_SIZE_DP)
            )
            val triggerView = TriggerBubbleView(
                context = uiContext,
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
                allowEdgeOverflow = false,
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
                    val tLabel = previewTargetSuffix(node.mode, tIdx)
                    val targetView = TargetReticleView(
                        context = uiContext,
                        caption = "${node.label}:$tLabel",
                        accentColor = accent
                    )
                    val mLp = FrameLayout.LayoutParams(targetSizePx, targetSizePx).apply {
                        leftMargin = (safeNormToPx(target.x, screenW) - halfTargetPx)
                            .coerceIn(-halfTargetPx, (screenW - halfTargetPx).coerceAtLeast(-halfTargetPx))
                        topMargin = (safeNormToPx(target.y, screenH) - halfTargetPx)
                            .coerceIn(-halfTargetPx, (screenH - halfTargetPx).coerceAtLeast(-halfTargetPx))
                    }
                    attachDragHandler(
                        view = targetView,
                        viewSizePx = targetSizePx,
                        screenW = screenW,
                        screenH = screenH,
                        slopPx = touchSlopPx,
                        allowEdgeOverflow = true,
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
                    context = uiContext,
                    caption = "${node.label}:Pick",
                    accentColor = Color.parseColor("#FF4FC3F7")
                )
                val pLp = FrameLayout.LayoutParams(targetSizePx, targetSizePx).apply {
                    leftMargin = (safeNormToPx(macroPickNormX, screenW, fallbackNorm = 0.52f) - halfTargetPx)
                        .coerceIn(-halfTargetPx, (screenW - halfTargetPx).coerceAtLeast(-halfTargetPx))
                    topMargin = (safeNormToPx(macroPickNormY, screenH, fallbackNorm = 0.45f) - halfTargetPx)
                        .coerceIn(-halfTargetPx, (screenH - halfTargetPx).coerceAtLeast(-halfTargetPx))
                }
                attachDragHandler(
                    view = pickView,
                    viewSizePx = targetSizePx,
                    screenW = screenW,
                    screenH = screenH,
                    slopPx = touchSlopPx,
                    allowEdgeOverflow = true,
                    onTap = {},
                    onMoved = { normX, normY ->
                        macroPickNormX = normX
                        macroPickNormY = normY
                        val (px, py) = screenNormToProfileCoordPx(normX, normY, getProfileBounds())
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
        allowEdgeOverflow: Boolean,
        onTap: () -> Unit,
        onMoved: (normX: Float, normY: Float) -> Unit
    ) {
        var downRawX = 0f
        var downRawY = 0f
        var startLeft = 0
        var startTop = 0
        var dragged = false
        val halfSize = viewSizePx / 2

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
                        val minLeft = if (allowEdgeOverflow) -halfSize else 0
                        val minTop = if (allowEdgeOverflow) -halfSize else 0
                        val maxLeft = if (allowEdgeOverflow) {
                            (screenW - halfSize).coerceAtLeast(minLeft)
                        } else {
                            (screenW - viewSizePx).coerceAtLeast(0)
                        }
                        val maxTop = if (allowEdgeOverflow) {
                            (screenH - halfSize).coerceAtLeast(minTop)
                        } else {
                            (screenH - viewSizePx).coerceAtLeast(0)
                        }
                        val nextLeft = (startLeft + dx.roundToInt()).coerceIn(minLeft, maxLeft)
                        val nextTop = (startTop + dy.roundToInt()).coerceIn(minTop, maxTop)
                        lp.leftMargin = nextLeft
                        lp.topMargin = nextTop
                        v.layoutParams = lp
                        val centerX = nextLeft + viewSizePx / 2f
                        val centerY = nextTop + viewSizePx / 2f
                        onMoved(
                            (centerX / screenW.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                            (centerY / screenH.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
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
            val updated = transform(nodes[idx])
            nodes[idx] = updated
            if (nodeId == openPanelNodeId) {
                inspectorNodeCoordsUpdater?.invoke(updated)
            }
            connectionCanvas?.invalidate()
        }
    }

    private fun updateNodeAndRefresh(nodeId: String, transform: (MappingNodeConfig) -> MappingNodeConfig) {
        val idx = nodes.indexOfFirst { it.id == nodeId }
        if (idx >= 0) {
            val current = nodes[idx]
            val updated = transform(current)
            if (updated == current) return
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
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, uiContext.resources.displayMetrics).toInt()
    }

    private fun modeColor(mode: ActionMode): Int = when (mode) {
        ActionMode.TOUCH_REMAP -> Color.parseColor("#FF98F5C8")
        ActionMode.MULTIPLY -> Color.parseColor("#FFFFB74D")
        ActionMode.SWIPE -> Color.parseColor("#FF4FC3F7")
        ActionMode.ORDER -> Color.parseColor("#FFCE93D8")
        ActionMode.MULTI_TOUCH_MACRO -> Color.parseColor("#FFFF8A65")
    }

    private inner class EditOverlayRoot(context: Context) : FrameLayout(context) {
        private var backInvokedCallback: Any? = null

        init {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                try {
                    val cb = OnBackInvokedCallback { handleEditBackPressed() }
                    findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                        cb
                    )
                    backInvokedCallback = cb
                } catch (_: Exception) {}
            }
        }

        override fun onDetachedFromWindow() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                (backInvokedCallback as? OnBackInvokedCallback)?.let { cb ->
                    try {
                        findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(cb)
                    } catch (_: Exception) {}
                }
                backInvokedCallback = null
            }
            super.onDetachedFromWindow()
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    return true
                }
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                    handleEditBackPressed()
                    return true
                }
            }
            return super.dispatchKeyEvent(event)
        }
    }

    private data class MacroCacheEntry(
        val script: String,
        val baseW: Int,
        val baseH: Int,
        val visual: MacroVisualOverlay
    )

    private inner class MappingConnectionCanvas(
        context: Context,
        private val nodesProvider: () -> List<MappingNodeConfig>,
        private val isEditCanvas: Boolean
    ) : View(context) {

        private val arrowPath = Path()
        private val macroVisualCache = HashMap<String, MacroCacheEntry>()
        private val reticleRadiusPx = dp(10f).toFloat()
        private val reticleTextOffsetPx = dp(12f).toFloat()
        private val arrowHeadLenPx = dp(9f).toFloat()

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

        fun syncMacroVisuals(currentNodes: List<MappingNodeConfig>, baseW: Int, baseH: Int) {
            val activeIds = HashSet<String>()
            for (node in currentNodes) {
                if (node.mode != ActionMode.MULTI_TOUCH_MACRO) continue
                activeIds.add(node.id)
                val script = liveMacroDrafts[node.id] ?: node.macroScript
                val cached = macroVisualCache[node.id]
                if (cached == null || cached.script != script || cached.baseW != baseW || cached.baseH != baseH) {
                    val visual = MacroScriptParser.extractVisualOverlay(script, baseW, baseH)
                    macroVisualCache[node.id] = MacroCacheEntry(script, baseW, baseH, visual)
                }
            }
            if (activeIds.isEmpty()) {
                macroVisualCache.clear()
            } else {
                val it = macroVisualCache.keys.iterator()
                while (it.hasNext()) {
                    if (!activeIds.contains(it.next())) {
                        it.remove()
                    }
                }
            }
        }

        fun putMacroVisual(
            nodeId: String,
            script: String,
            baseW: Int,
            baseH: Int,
            parsed: ParsedMacroProgram
        ) {
            val visual = MacroScriptParser.extractVisualOverlay(parsed, baseW, baseH)
            macroVisualCache[nodeId] = MacroCacheEntry(script, baseW, baseH, visual)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            if (isEditCanvas) {
                canvas.drawColor(Color.argb(46, 6, 12, 9))
            }

            val currentNodes = nodesProvider()
            for (i in currentNodes.indices) {
                val node = currentNodes[i]
                if (!node.triggerX.isFinite() || !node.triggerY.isFinite()) continue
                val baseColor = modeColor(node.mode)
                val alpha = if (isEditCanvas) 205 else 95
                linePaint.color = withAlpha(baseColor, alpha)
                solidPaint.color = withAlpha(baseColor, alpha)
                arrowPaint.color = withAlpha(baseColor, alpha)

                val tx = node.triggerX.coerceIn(0f, 1f) * w
                val ty = node.triggerY.coerceIn(0f, 1f) * h
                if (!tx.isFinite() || !ty.isFinite()) continue

                if (node.mode != ActionMode.MULTI_TOUCH_MACRO) {
                    val targets = node.targets
                    if (node.mode == ActionMode.SWIPE && targets.size >= 2) {
                        val s = targets[0]
                        val e = targets[1]
                        if (s.x.isFinite() && s.y.isFinite() && e.x.isFinite() && e.y.isFinite()) {
                            val x1 = s.x.coerceIn(0f, 1f) * w
                            val y1 = s.y.coerceIn(0f, 1f) * h
                            val x2 = e.x.coerceIn(0f, 1f) * w
                            val y2 = e.y.coerceIn(0f, 1f) * h
                            canvas.drawLine(tx, ty, x1, y1, linePaint)
                            drawArrowLine(canvas, x1, y1, x2, y2, solidPaint, arrowPaint)
                        }
                    } else {
                        for (idx in targets.indices) {
                            val target = targets[idx]
                            if (!target.x.isFinite() || !target.y.isFinite()) continue
                            val px = target.x.coerceIn(0f, 1f) * w
                            val py = target.y.coerceIn(0f, 1f) * h
                            canvas.drawLine(tx, ty, px, py, linePaint)
                            if (node.mode == ActionMode.ORDER && idx > 0) {
                                val prev = targets[idx - 1]
                                if (prev.x.isFinite() && prev.y.isFinite()) {
                                    drawArrowLine(
                                        canvas,
                                        prev.x.coerceIn(0f, 1f) * w,
                                        prev.y.coerceIn(0f, 1f) * h,
                                        px,
                                        py,
                                        solidPaint,
                                        arrowPaint
                                    )
                                }
                            }
                        }
                    }
                    if (!isEditCanvas) {
                        for (idx in targets.indices) {
                            val target = targets[idx]
                            if (!target.x.isFinite() || !target.y.isFinite()) continue
                            val suffix = previewTargetSuffix(node.mode, idx)
                            drawPreviewReticle(
                                canvas,
                                target.x.coerceIn(0f, 1f) * w,
                                target.y.coerceIn(0f, 1f) * h,
                                "${node.label}:$suffix",
                                baseColor
                            )
                        }
                    }
                } else {
                    val visual = macroVisualCache[node.id]?.visual ?: continue
                    var prevX = tx
                    var prevY = ty
                    val steps = visual.steps
                    if (steps.isNotEmpty()) {
                        for (sIdx in steps.indices) {
                            when (val step = steps[sIdx]) {
                                is MacroVisualStep.Point -> {
                                    val pt = step.point
                                    if (!pt.normX.isFinite() || !pt.normY.isFinite()) continue
                                    val px = pt.normX.coerceIn(0f, 1f) * w
                                    val py = pt.normY.coerceIn(0f, 1f) * h
                                    canvas.drawLine(prevX, prevY, px, py, linePaint)
                                    drawPreviewReticle(canvas, px, py, pt.label, baseColor)
                                    if (!pt.isMulti) {
                                        prevX = px
                                        prevY = py
                                    }
                                }
                                is MacroVisualStep.Swipe -> {
                                    val sw = step.swipe
                                    if (!sw.normX1.isFinite() || !sw.normY1.isFinite() ||
                                        !sw.normX2.isFinite() || !sw.normY2.isFinite()
                                    ) {
                                        continue
                                    }
                                    val sx = sw.normX1.coerceIn(0f, 1f) * w
                                    val sy = sw.normY1.coerceIn(0f, 1f) * h
                                    val ex = sw.normX2.coerceIn(0f, 1f) * w
                                    val ey = sw.normY2.coerceIn(0f, 1f) * h
                                    canvas.drawLine(prevX, prevY, sx, sy, linePaint)
                                    drawArrowLine(canvas, sx, sy, ex, ey, solidPaint, arrowPaint)
                                    drawPreviewReticle(canvas, sx, sy, "${sw.label}a", baseColor)
                                    drawPreviewReticle(canvas, ex, ey, "${sw.label}b", baseColor)
                                    prevX = ex
                                    prevY = ey
                                }
                            }
                        }
                    } else {
                        for (pIdx in visual.points.indices) {
                            val pt = visual.points[pIdx]
                            if (!pt.normX.isFinite() || !pt.normY.isFinite()) continue
                            val px = pt.normX.coerceIn(0f, 1f) * w
                            val py = pt.normY.coerceIn(0f, 1f) * h
                            canvas.drawLine(prevX, prevY, px, py, linePaint)
                            drawPreviewReticle(canvas, px, py, pt.label, baseColor)
                            if (!pt.isMulti) {
                                prevX = px
                                prevY = py
                            }
                        }
                        for (swIdx in visual.swipes.indices) {
                            val sw = visual.swipes[swIdx]
                            if (!sw.normX1.isFinite() || !sw.normY1.isFinite() ||
                                !sw.normX2.isFinite() || !sw.normY2.isFinite()
                            ) {
                                continue
                            }
                            val sx = sw.normX1.coerceIn(0f, 1f) * w
                            val sy = sw.normY1.coerceIn(0f, 1f) * h
                            val ex = sw.normX2.coerceIn(0f, 1f) * w
                            val ey = sw.normY2.coerceIn(0f, 1f) * h
                            canvas.drawLine(prevX, prevY, sx, sy, linePaint)
                            drawArrowLine(canvas, sx, sy, ex, ey, solidPaint, arrowPaint)
                            drawPreviewReticle(canvas, sx, sy, "${sw.label}a", baseColor)
                            drawPreviewReticle(canvas, ex, ey, "${sw.label}b", baseColor)
                            prevX = ex
                            prevY = ey
                        }
                    }
                }
            }
        }

        private fun drawPreviewReticle(canvas: Canvas, x: Float, y: Float, tag: String, color: Int) {
            previewRingPaint.color = withAlpha(color, if (isEditCanvas) 210 else 130)
            previewTextPaint.color = withAlpha(color, if (isEditCanvas) 235 else 150)
            canvas.drawCircle(x, y, reticleRadiusPx, previewRingPaint)
            canvas.drawText(tag, x, y - reticleTextOffsetPx, previewTextPaint)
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
            arrowPath.reset()
            arrowPath.moveTo(x2, y2)
            arrowPath.lineTo(
                (x2 - arrowHeadLenPx * cos(angle - Math.PI / 6.0)).toFloat(),
                (y2 - arrowHeadLenPx * sin(angle - Math.PI / 6.0)).toFloat()
            )
            arrowPath.lineTo(
                (x2 - arrowHeadLenPx * cos(angle + Math.PI / 6.0)).toFloat(),
                (y2 - arrowHeadLenPx * sin(angle + Math.PI / 6.0)).toFloat()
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
        private var hasError = false
        private val insetPx = dp(2.5f).toFloat()
        private val selectedStrokePx = dp(2.2f).toFloat()
        private val normalStrokePx = dp(1.4f).toFloat()
        private val minLabelTextPx = dp(10f).toFloat()
        private val maxLabelTextPx = dp(16f).toFloat()
        private val minSubTextPx = dp(7f).toFloat()
        private val maxSubTextPx = dp(10f).toFloat()
        private val pressedTextColor = Color.parseColor("#FF082115")
        private val errorRingColor = Color.parseColor("#FFFF6B6B")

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

        fun setErrorVisual(error: Boolean) {
            if (hasError != error) {
                hasError = error
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = (minOf(width, height) / 2f - insetPx).coerceAtLeast(8f)
            val safeOpacity = if (opacity.isFinite()) opacity else MappingNodeConfig.DEFAULT_TRIGGER_OPACITY
            val effectiveAlpha = if (pressed) {
                1.0f
            } else {
                safeOpacity.coerceIn(
                    MappingNodeConfig.MIN_TRIGGER_OPACITY,
                    MappingNodeConfig.MAX_TRIGGER_OPACITY
                )
            }
            val displayAccent = if (!isEditVisual && hasError) errorRingColor else accentColor

            bgPaint.color = if (pressed) {
                Color.argb(
                    (220 * effectiveAlpha).toInt(),
                    Color.red(displayAccent),
                    Color.green(displayAccent),
                    Color.blue(displayAccent)
                )
            } else {
                Color.argb((185 * effectiveAlpha).toInt(), 16, 24, 20)
            }
            ringPaint.strokeWidth = if (isSelected || pressed || hasError) selectedStrokePx else normalStrokePx
            ringPaint.color = Color.argb(
                (235 * effectiveAlpha).toInt(),
                if (isSelected) 255 else Color.red(displayAccent),
                if (isSelected) 255 else Color.green(displayAccent),
                if (isSelected) 255 else Color.blue(displayAccent)
            )

            canvas.drawCircle(cx, cy, r, bgPaint)
            canvas.drawCircle(cx, cy, r, ringPaint)

            textPaint.color = if (pressed) {
                pressedTextColor
            } else {
                Color.argb((245 * effectiveAlpha).toInt(), 240, 248, 244)
            }
            textPaint.textSize = (r * 0.56f).coerceIn(minLabelTextPx, maxLabelTextPx)
            canvas.drawText(label, cx, cy + textPaint.textSize * 0.14f, textPaint)

            if (isEditVisual || pressed) {
                subPaint.color = if (pressed) pressedTextColor else displayAccent
                subPaint.textSize = (r * 0.34f).coerceIn(minSubTextPx, maxSubTextPx)
                canvas.drawText(badge, cx, cy + textPaint.textSize * 0.72f, subPaint)
            }
        }
    }

    private inner class TargetReticleView(
        context: Context,
        private val caption: String,
        private val accentColor: Int
    ) : View(context) {

        private val insetPx = dp(4f).toFloat()
        private val strokePx = dp(1.8f).toFloat()
        private val dotRadiusPx = dp(2.2f).toFloat()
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
            val r = (minOf(width, height) / 2f - insetPx).coerceAtLeast(8f)

            fillPaint.color = Color.argb(190, 12, 18, 15)
            ringPaint.color = accentColor
            ringPaint.strokeWidth = strokePx

            canvas.drawCircle(cx, cy, r, fillPaint)
            canvas.drawCircle(cx, cy, r, ringPaint)
            canvas.drawCircle(cx, cy, dotRadiusPx, ringPaint)
            textPaint.color = accentColor
            canvas.drawText(caption, cx, cy - r * 0.25f, textPaint)
        }
    }
}

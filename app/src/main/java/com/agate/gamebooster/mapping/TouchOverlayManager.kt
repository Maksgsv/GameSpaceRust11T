package com.agate.gamebooster.mapping

import com.agate.gamebooster.nativecore.RustCore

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
import android.view.ViewGroup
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
        internal const val MAX_NODES_PER_PROFILE = 48
        private val ERROR_TOAST_COOLDOWN_NS = TimeUnit.SECONDS.toNanos(4L)
        private val LABEL_COUNTER_REGEX = Regex("^K(\\d+)$")

        fun resolveOverlayWindowType(): Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        internal fun safeNormToPx(norm: Float, bound: Int, fallbackNorm: Float = 0.5f): Int =
            if (RustCore.isLoaded) RustCore.nativeMappingSafeNormToPx(norm, bound, fallbackNorm)
            else (if (norm.isFinite()) norm.coerceIn(0f, 1f) else fallbackNorm.coerceIn(0f, 1f))
                .let { (it * bound.coerceAtLeast(0)).roundToInt().coerceIn(0, bound.coerceAtLeast(0)) }

        internal fun safeNormToCoordPx(norm: Float, bound: Int, fallbackNorm: Float = 0.5f): Int =
            if (RustCore.isLoaded) RustCore.nativeMappingSafeNormToCoordPx(norm, bound, fallbackNorm)
            else safeNormToPx(norm, bound, fallbackNorm).coerceIn(0, (bound - 1).coerceAtLeast(0))

        internal fun screenNormToProfileCoordPx(
            normX: Float,
            normY: Float,
            profileBounds: Pair<Int, Int>
        ): Pair<Int, Int> = safeNormToCoordPx(normX, profileBounds.first) to
            safeNormToCoordPx(normY, profileBounds.second)

        internal fun computeNextNodeCounter(existingNodes: List<MappingNodeConfig>): Int {
            if (RustCore.isLoaded) {
                return RustCore.nativeMappingComputeNextNodeCounter(
                    RustCore.stringListToJsonArray(existingNodes.map { it.label })
                )
            }
            var maxLabelNum = 0
            for (node in existingNodes) {
                val num = LABEL_COUNTER_REGEX.matchEntire(node.label.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (num != null && num > maxLabelNum) maxLabelNum = num
            }
            return (maxOf(existingNodes.size, maxLabelNum) + 1).coerceAtLeast(1)
        }

        internal fun previewTargetSuffix(mode: ActionMode, targetIndex: Int): String = when (mode) {
            ActionMode.SWIPE -> if (targetIndex == 0) "S" else "E"
            ActionMode.ORDER -> "${targetIndex + 1}"
            else -> "T"
        }

        internal fun computeTriggerLabelTextSp(sizeDp: Float): Float {
            val s = MappingNodeConfig.clampTriggerSizeDp(sizeDp)
            return when {
                s <= 52f -> 9.0f + ((s - 28f) / 24f) * 4.0f
                s <= 120f -> 13.0f + ((s - 52f) / 68f) * 12.0f
                else -> 25.0f + ((s - 120f) / 60f) * 7.0f
            }
        }

        internal fun computeTriggerBadgeTextSp(sizeDp: Float): Float {
            val s = MappingNodeConfig.clampTriggerSizeDp(sizeDp)
            return when {
                s <= 52f -> 7.0f + ((s - 28f) / 24f) * 1.5f
                s <= 120f -> 8.5f + ((s - 52f) / 68f) * 4.0f
                else -> 12.5f + ((s - 120f) / 60f) * 1.5f
            }
        }

        internal fun computeTriggerStrokeWidthDp(sizeDp: Float, emphasized: Boolean): Float {
            val s = MappingNodeConfig.clampTriggerSizeDp(sizeDp)
            val span = MappingNodeConfig.MAX_TRIGGER_SIZE_DP - MappingNodeConfig.MIN_TRIGGER_SIZE_DP
            val t = ((s - MappingNodeConfig.MIN_TRIGGER_SIZE_DP) / span).coerceIn(0f, 1f)
            return if (emphasized) 1.8f + t * 2.6f else 1.2f + t * 2.0f
        }

        internal fun clampTriggerTopLeftPx(
            normPos: Float,
            screenBoundPx: Int,
            sizePx: Int,
            fallbackNorm: Float
        ): Int {
            val safeBound = screenBoundPx.coerceAtLeast(0)
            val safeSize = sizePx.coerceAtLeast(0)
            val maxEdge = (safeBound - safeSize).coerceAtLeast(0)
            return (safeNormToPx(normPos, safeBound, fallbackNorm) - safeSize / 2).coerceIn(0, maxEdge)
        }

        internal fun isAppearanceOnlyChange(before: MappingNodeConfig, after: MappingNodeConfig): Boolean =
            before.copy(triggerSizeDp = after.triggerSizeDp, triggerOpacity = after.triggerOpacity) == after

        private fun withAlpha(color: Int, alpha: Int): Int =
            (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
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
    private var isDestroyed = false

    @Volatile
    private var profileBounds: Pair<Int, Int>? = null

    private var panelPosLeftPx = -1
    private var panelPosTopPx = -1
    private var macroPickNormX = 0.52f
    private var macroPickNormY = 0.45f
    private val liveMacroDrafts = HashMap<String, String>()

    private var isEditingMode = false
    private var overlayVisible = false
    private var sidebarPausedPlayTriggers = false
    private var targetPreviewEnabled = false
    private var listener: Listener? = null

    private var hasShownErrorToast = false
    private var lastErrorToastNs = 0L
    private var lastImeBottomPx = 0

    private var editorRoot: EditOverlayRoot? = null
    private var editWindowParams: WindowManager.LayoutParams? = null
    private var connectionCanvas: MappingConnectionCanvas? = null
    private var editToolbar: View? = null
    private var inspectorView: View? = null
    private var inspectorPickUpdater: ((Int, Int) -> Unit)? = null
    private var inspectorNodeCoordsUpdater: ((MappingNodeConfig) -> Unit)? = null
    private val editTriggerViews = HashMap<String, TriggerBubbleView>()

    private var previewRoot: FrameLayout? = null
    private val playTriggerWindows = mutableListOf<TriggerBubbleView>()

    private val configChangedRunnable = Runnable {
        if (!isDestroyed && overlayVisible) {
            rebuildAttachedWindows()
        }
    }

    init {
        touchEngine.setErrorListener { msg -> postErrorFeedback(msg) }
    }

    fun setListener(listener: Listener?) {
        this.listener = if (isDestroyed) null else listener
        if (this.listener != null) notifyStateChanged()
    }

    fun isInEditMode(): Boolean = isEditingMode
    fun isOverlayVisible(): Boolean = overlayVisible
    fun isTargetPreviewEnabled(): Boolean = targetPreviewEnabled

    fun getNodesSnapshot(): List<MappingNodeConfig> {
        commitLiveMacroDrafts()
        return nodes.toList()
    }

    fun getDisplayMetrics(): Triple<Int, Int, Int> =
        UinputTouchInjector.resolveDisplayMetrics(windowManager, uiContext)

    fun getScreenBounds(): Pair<Int, Int> {
        val (w, h, _) = getDisplayMetrics()
        return w to h
    }

    fun getProfileBounds(): Pair<Int, Int> {
        val current = profileBounds
        return if (current != null && current.first > 0 && current.second > 0) current else getScreenBounds()
    }

    fun loadNodes(loadedNodes: List<MappingNodeConfig>, baseWidthPx: Int = 0, baseHeightPx: Int = 0) {
        if (isDestroyed) return
        liveMacroDrafts.clear()
        nodes.clear()
        nodes.addAll(loadedNodes)
        profileBounds = if (baseWidthPx > 0 && baseHeightPx > 0) baseWidthPx to baseHeightPx else null
        nextNodeCounter = computeNextNodeCounter(nodes)
        openPanelNodeId = null
        rebuildAttachedWindows(forceCancelEngine = true)
        notifyStateChanged()
    }

    fun setSidebarExpanded(expanded: Boolean) {
        if (isDestroyed || sidebarPausedPlayTriggers == expanded) return
        sidebarPausedPlayTriggers = expanded
        if (!isEditingMode && overlayVisible) {
            rebuildAttachedWindows()
        }
    }

    fun toggleEditMode(isEditing: Boolean) {
        if (isDestroyed) return
        if (isEditingMode == isEditing && ((isEditing && editorRoot != null) || !isEditing)) return
        commitLiveMacroDrafts()
        isEditingMode = isEditing
        if (isEditing) {
            overlayVisible = true
        } else {
            openPanelNodeId = null
        }
        rebuildAttachedWindows()
        notifyStateChanged()
    }

    fun addNode(mode: ActionMode) {
        if (isDestroyed) return
        if (nodes.size >= MAX_NODES_PER_PROFILE) {
            showErrorToastIfNeeded("Each mapping profile supports up to $MAX_NODES_PER_PROFILE nodes")
            return
        }
        val idx = nextNodeCounter++
        val triggerX = (0.18f + (nodes.size % 5) * 0.055f).coerceIn(0.10f, 0.85f)
        val triggerY = (0.34f + (nodes.size % 3) * 0.08f).coerceIn(0.15f, 0.85f)

        val defaultTargets = when (mode) {
            ActionMode.TOUCH_REMAP, ActionMode.MULTIPLY ->
                listOf(TargetPoint(x = (triggerX + 0.24f).coerceIn(0.12f, 0.90f), y = triggerY))
            ActionMode.SWIPE ->
                listOf(TargetPoint(x = 0.56f, y = 0.68f), TargetPoint(x = 0.56f, y = 0.32f))
            ActionMode.ORDER ->
                listOf(TargetPoint(x = 0.58f, y = 0.42f), TargetPoint(x = 0.72f, y = 0.56f))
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
    }

    fun clearAllNodes() {
        if (isDestroyed) return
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
        if (isDestroyed || overlayVisible == visible) return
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
        if (isDestroyed || targetPreviewEnabled == enabled) return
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
        if (isDestroyed) return
        panelPosLeftPx = -1
        panelPosTopPx = -1
        mainHandler.removeCallbacks(configChangedRunnable)
        mainHandler.post(configChangedRunnable)
    }

    fun destroy() {
        if (isDestroyed) return
        isDestroyed = true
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
        postOnMainIfAlive {
            val hasError = !error.isNullOrBlank()
            playTriggerWindows.forEach { it.setErrorVisual(hasError) }
            if (hasError) {
                showErrorToastIfNeeded(error!!)
            } else {
                hasShownErrorToast = false
            }
        }
    }

    private inline fun postOnMainIfAlive(crossinline block: () -> Unit) {
        if (isDestroyed) return
        mainHandler.post { if (!isDestroyed) block() }
    }

    private fun postErrorFeedback(message: String) {
        if (message.isBlank() || isDestroyed) return
        postOnMainIfAlive {
            val hasDaemonErr = touchEngine.getLastInjectorError() != null
            playTriggerWindows.forEach { it.setErrorVisual(hasDaemonErr) }
            showErrorToastIfNeeded(message)
        }
    }

    private fun showErrorToastIfNeeded(message: String) {
        val nowNs = System.nanoTime()
        if (!hasShownErrorToast || nowNs - lastErrorToastNs >= ERROR_TOAST_COOLDOWN_NS) {
            hasShownErrorToast = true
            lastErrorToastNs = nowNs
            try {
                Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Log.w(TAG, "Failed showing overlay status toast: ${e.message}")
            }
        }
    }

    private fun handleEditBackPressed() {
        if (!isEditingMode || isDestroyed) return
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
            if (idx >= 0) nodes[idx] = nodes[idx].copy(macroScript = draft)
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
        if (isDestroyed || !overlayVisible) {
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
                if (targetPreviewEnabled) attachPlayTargetPreviewWindow()
                attachPlayTriggerWindows()
            }
        }
    }

    private fun clearViewListeners(view: View) {
        view.setOnTouchListener(null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            view.setOnApplyWindowInsetsListener(null)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                clearViewListeners(view.getChildAt(i))
            }
            view.removeAllViews()
        }
    }

    private fun safeDetachView(view: View?) {
        if (view == null) return
        if (view is EditOverlayRoot) view.unregisterBackCallback()
        if (view.isAttachedToWindow || view.parent != null) {
            try {
                windowManager.removeViewImmediate(view)
            } catch (_: IllegalArgumentException) {
            } catch (_: Exception) {
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {}
            }
        }
        clearViewListeners(view)
    }

    private fun detachAllWindows(cancelEngine: Boolean = true) {
        safeDetachView(editorRoot)
        editorRoot = null
        editWindowParams = null
        connectionCanvas = null
        editToolbar = null
        inspectorView = null
        inspectorPickUpdater = null
        inspectorNodeCoordsUpdater = null
        editTriggerViews.clear()
        lastImeBottomPx = 0

        safeDetachView(previewRoot)
        previewRoot = null

        if (cancelEngine) touchEngine.cancelAll()
        playTriggerWindows.forEach { safeDetachView(it) }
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
        if (!allowTextFocus) flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!effectiveFocusable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(
            width, height, resolveOverlayWindowType(), flags, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = xPos
            y = yPos
            softInputMode = when {
                allowTextFocus -> WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                effectiveFocusable -> WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                else -> WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
            }
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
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
            if (panel.translationY != 0f) panel.translationY = 0f
            return
        }
        val rootHeight = root.height
        if (rootHeight <= 0) return
        val visibleBottom = rootHeight - imeBottomPx - dp(8f)
        val panelLp = panel.layoutParams as? FrameLayout.LayoutParams ?: return
        val panelHeight = panel.height.takeIf { it > 0 } ?: dp(280f)
        val overlap = (panelLp.topMargin + panelHeight) - visibleBottom
        panel.translationY = if (overlap > 0) {
            -overlap.coerceAtMost((panelLp.topMargin - dp(12f)).coerceAtLeast(0)).toFloat()
        } else {
            0f
        }
    }

    private fun resolveTriggerSizePx(sizeDp: Float, maxBoundPx: Int = Int.MAX_VALUE): Int {
        val safeDp = MappingNodeConfig.clampTriggerSizeDp(sizeDp)
        val minPx = dpF(MappingNodeConfig.MIN_TRIGGER_SIZE_DP).roundToInt().coerceAtLeast(1)
        val maxPx = dpF(MappingNodeConfig.MAX_TRIGGER_SIZE_DP).roundToInt().coerceAtLeast(minPx)
        val rawPx = dpF(safeDp).roundToInt().coerceIn(minPx, maxPx)
        return if (maxBoundPx > 0) rawPx.coerceAtMost(maxBoundPx) else rawPx
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachPlayTriggerWindows() {
        val (screenW, screenH) = getScreenBounds()
        val maxFitPx = if (screenW > 0 && screenH > 0) minOf(screenW, screenH) else Int.MAX_VALUE
        val hasInitialError = touchEngine.getLastInjectorError() != null
        for (node in nodes) {
            val safeSizeDp = MappingNodeConfig.clampTriggerSizeDp(node.triggerSizeDp)
            val safeOpacity = MappingNodeConfig.clampTriggerOpacity(node.triggerOpacity)
            val sizePx = resolveTriggerSizePx(safeSizeDp, maxFitPx)
            val xPos = clampTriggerTopLeftPx(node.triggerX, screenW, sizePx, 0.22f)
            val yPos = clampTriggerTopLeftPx(node.triggerY, screenH, sizePx, 0.35f)

            val triggerView = TriggerBubbleView(
                context = uiContext,
                label = node.label,
                badge = node.mode.badgeCode,
                accentColor = modeColor(node.mode),
                sizeDp = safeSizeDp,
                opacity = safeOpacity,
                isEditVisual = false
            ).apply { setErrorVisual(hasInitialError) }

            triggerView.setOnTouchListener { v, event ->
                val bubble = v as? TriggerBubbleView
                when (val action = event.actionMasked) {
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

            val params = createWindowParams(sizePx, sizePx, touchable = true, xPos = xPos, yPos = yPos)
            try {
                windowManager.addView(triggerView, params)
                playTriggerWindows.add(triggerView)
            } catch (e: Exception) {
                Log.e(TAG, "Failed adding Play Trigger window '${node.label}': ${e.message}")
            }
        }

        if (nodes.isNotEmpty() && playTriggerWindows.isEmpty()) {
            safeDetachView(previewRoot)
            previewRoot = null
            overlayVisible = false
            touchEngine.pauseInjection()
            postErrorFeedback("Unable to display touch mapping overlay")
            notifyStateChanged()
        }
    }

    private fun attachPlayTargetPreviewWindow() {
        val container = FrameLayout(uiContext)
        val canvas = MappingConnectionCanvas(uiContext, { nodes }, isEditCanvas = false)
        val (baseW, baseH) = getProfileBounds()
        canvas.syncMacroVisuals(nodes, baseW, baseH)
        container.addView(
            canvas,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        val params = createWindowParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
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
                applyImeShiftForInspector(insets.getInsets(WindowInsets.Type.ime()).bottom)
                insets
            }
        }

        val canvas = MappingConnectionCanvas(uiContext, { nodes }, isEditCanvas = true)
        canvas.syncMacroVisuals(nodes, baseW, baseH)
        root.addView(
            canvas,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        connectionCanvas = canvas

        populateEditableMarkers(root, screenW, screenH)
        val selected = openPanelNodeId?.let { id -> nodes.firstOrNull { it.id == id } }
        if (selected != null) attachMovableNodeInspector(root, selected, screenW, screenH)
        attachToolbarTo(root)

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
            if (!needsKeyboard) root.requestFocus()
        } catch (e: Exception) {
            safeDetachView(root)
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

    private fun attachToolbarTo(root: FrameLayout) {
        val toolbar = MappingEditorUi.buildTopEditToolbar(
            context = uiContext,
            targetPreviewInPlay = targetPreviewEnabled,
            onToggleTargetPreview = { setTargetPreviewEnabled(!targetPreviewEnabled) },
            onAddMode = { addNode(it) },
            onClearAll = { clearAllNodes() },
            onDoneEdit = { toggleEditMode(false) }
        )
        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = dp(44f) }
        root.addView(toolbar, lp)
        editToolbar = toolbar
    }

    private fun refreshEditCanvasInPlace(preserveToolbar: Boolean) {
        val root = editorRoot ?: return rebuildAttachedWindows()
        val (screenW, screenH) = getScreenBounds()
        val (baseW, baseH) = getProfileBounds()
        val existingToolbar = editToolbar

        for (i in root.childCount - 1 downTo 0) {
            val child = root.getChildAt(i)
            if (child === connectionCanvas || (preserveToolbar && child === existingToolbar)) continue
            child.setOnTouchListener(null)
            root.removeViewAt(i)
        }
        inspectorView = null
        inspectorPickUpdater = null
        inspectorNodeCoordsUpdater = null
        editTriggerViews.clear()
        if (!preserveToolbar) editToolbar = null

        populateEditableMarkers(root, screenW, screenH)
        val selected = openPanelNodeId?.let { id -> nodes.firstOrNull { it.id == id } }
        if (selected != null) attachMovableNodeInspector(root, selected, screenW, screenH)

        if (preserveToolbar && existingToolbar != null && existingToolbar.parent === root) {
            existingToolbar.bringToFront()
        } else {
            attachToolbarTo(root)
        }

        connectionCanvas?.syncMacroVisuals(nodes, baseW, baseH)
        connectionCanvas?.invalidate()
        syncEditWindowKeyboardMode(root, selected?.mode == ActionMode.MULTI_TOUCH_MACRO)
    }

    private fun syncEditWindowKeyboardMode(root: FrameLayout, needsKeyboard: Boolean) {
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
            if (lastImeBottomPx > 0) applyImeShiftForInspector(lastImeBottomPx)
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
            onUpdateNode = { nodeId, transform -> updateNodeAndRefresh(nodeId, transform) },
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
            onPickCoordUpdaterReady = { inspectorPickUpdater = it },
            onNodeCoordsUpdaterReady = { inspectorNodeCoordsUpdater = it }
        )

        val panelLp = (panel.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = Gravity.TOP or Gravity.START
            val estWidth = width.takeIf { it > 0 } ?: dp(300f)
            val maxLeft = (screenW - estWidth).coerceAtLeast(0)
            val minTop = dp(40f)
            val maxTop = (screenH - dp(240f)).coerceAtLeast(minTop)
            leftMargin = if (panelPosLeftPx >= 0) {
                panelPosLeftPx.coerceIn(0, maxLeft)
            } else if (selected.triggerX > 0.48f) {
                dp(18f)
            } else {
                (screenW - estWidth - dp(56f)).coerceAtLeast(0)
            }
            topMargin = if (panelPosTopPx >= 0) panelPosTopPx.coerceIn(minTop, maxTop) else dp(96f).coerceIn(minTop, maxTop)
        }
        root.addView(panel, panelLp)
        inspectorView = panel
    }

    private fun populateEditableMarkers(root: FrameLayout, screenW: Int, screenH: Int) {
        val targetSizePx = dp(44f)
        val touchSlopPx = dp(10f).toFloat()
        val maxFitPx = if (screenW > 0 && screenH > 0) minOf(screenW, screenH) else Int.MAX_VALUE
        editTriggerViews.clear()

        for (node in nodes) {
            val accent = modeColor(node.mode)
            val isOpen = (node.id == openPanelNodeId)
            val safeSizeDp = MappingNodeConfig.clampTriggerSizeDp(node.triggerSizeDp)
            val safeOpacity = MappingNodeConfig.clampTriggerOpacity(node.triggerOpacity)
            val triggerSizePx = resolveTriggerSizePx(safeSizeDp, maxFitPx)

            val triggerView = TriggerBubbleView(
                context = uiContext,
                label = node.label,
                badge = node.mode.badgeCode,
                accentColor = accent,
                sizeDp = safeSizeDp,
                opacity = safeOpacity,
                isEditVisual = true,
                isSelected = isOpen
            )
            editTriggerViews[node.id] = triggerView
            val tLp = FrameLayout.LayoutParams(triggerSizePx, triggerSizePx).apply {
                leftMargin = clampTriggerTopLeftPx(node.triggerX, screenW, triggerSizePx, 0.22f)
                topMargin = clampTriggerTopLeftPx(node.triggerY, screenH, triggerSizePx, 0.35f)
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
                    addDraggableReticle(
                        root = root,
                        caption = "${node.label}:${previewTargetSuffix(node.mode, tIdx)}",
                        accentColor = accent,
                        normX = target.x,
                        normY = target.y,
                        fallbackNormX = 0.5f,
                        fallbackNormY = 0.5f,
                        sizePx = targetSizePx,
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
                                cur.copy(targets = cur.targets.map { if (it.id == target.id) it.copy(x = normX, y = normY) else it })
                            }
                        }
                    )
                }
            } else if (isOpen) {
                addDraggableReticle(
                    root = root,
                    caption = "${node.label}:Pick",
                    accentColor = 0xFF4FC3F7.toInt(),
                    normX = macroPickNormX,
                    normY = macroPickNormY,
                    fallbackNormX = 0.52f,
                    fallbackNormY = 0.45f,
                    sizePx = targetSizePx,
                    screenW = screenW,
                    screenH = screenH,
                    slopPx = touchSlopPx,
                    onTap = {},
                    onMoved = { normX, normY ->
                        macroPickNormX = normX
                        macroPickNormY = normY
                        val (px, py) = screenNormToProfileCoordPx(normX, normY, getProfileBounds())
                        inspectorPickUpdater?.invoke(px, py)
                    }
                )
            }
        }
    }

    private fun addDraggableReticle(
        root: FrameLayout,
        caption: String,
        accentColor: Int,
        normX: Float,
        normY: Float,
        fallbackNormX: Float,
        fallbackNormY: Float,
        sizePx: Int,
        screenW: Int,
        screenH: Int,
        slopPx: Float,
        onTap: () -> Unit,
        onMoved: (Float, Float) -> Unit
    ) {
        val half = sizePx / 2
        val reticle = TargetReticleView(uiContext, caption, accentColor)
        val lp = FrameLayout.LayoutParams(sizePx, sizePx).apply {
            leftMargin = (safeNormToPx(normX, screenW, fallbackNormX) - half)
                .coerceIn(-half, (screenW - half).coerceAtLeast(-half))
            topMargin = (safeNormToPx(normY, screenH, fallbackNormY) - half)
                .coerceIn(-half, (screenH - half).coerceAtLeast(-half))
        }
        attachDragHandler(reticle, sizePx, screenW, screenH, slopPx, allowEdgeOverflow = true, onTap, onMoved)
        root.addView(reticle, lp)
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

        view.setOnTouchListener { v, ev ->
            val lp = v.layoutParams as? FrameLayout.LayoutParams ?: return@setOnTouchListener false
            val curSizePx = lp.width.takeIf { it > 0 } ?: v.width.takeIf { it > 0 } ?: viewSizePx
            val halfSize = curSizePx / 2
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
                    if (!dragged && (abs(dx) > slopPx || abs(dy) > slopPx)) dragged = true
                    if (dragged) {
                        val minEdge = if (allowEdgeOverflow) -halfSize else 0
                        val maxLeft = if (allowEdgeOverflow) (screenW - halfSize).coerceAtLeast(minEdge) else (screenW - curSizePx).coerceAtLeast(0)
                        val maxTop = if (allowEdgeOverflow) (screenH - halfSize).coerceAtLeast(minEdge) else (screenH - curSizePx).coerceAtLeast(0)
                        val nextLeft = (startLeft + dx.roundToInt()).coerceIn(minEdge, maxLeft)
                        val nextTop = (startTop + dy.roundToInt()).coerceIn(minEdge, maxTop)
                        lp.leftMargin = nextLeft
                        lp.topMargin = nextTop
                        v.layoutParams = lp
                        onMoved(
                            ((nextLeft + halfSize) / screenW.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                            ((nextTop + halfSize) / screenH.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                        )
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) onTap()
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
            if (nodeId == openPanelNodeId) inspectorNodeCoordsUpdater?.invoke(updated)
            connectionCanvas?.invalidate()
        }
    }

    private fun updateTriggerBubbleAppearanceInPlace(updated: MappingNodeConfig) {
        val bubble = editTriggerViews[updated.id]
        if (bubble == null || bubble.parent !== editorRoot) {
            refreshEditCanvasInPlace(preserveToolbar = true)
            return
        }
        val (screenW, screenH) = getScreenBounds()
        val maxFitPx = if (screenW > 0 && screenH > 0) minOf(screenW, screenH) else Int.MAX_VALUE
        val safeSizeDp = MappingNodeConfig.clampTriggerSizeDp(updated.triggerSizeDp)
        val safeOpacity = MappingNodeConfig.clampTriggerOpacity(updated.triggerOpacity)
        val newSizePx = resolveTriggerSizePx(safeSizeDp, maxFitPx)

        bubble.updateAppearance(safeSizeDp, safeOpacity)

        val lp = bubble.layoutParams as? FrameLayout.LayoutParams
        if (lp != null) {
            val newLeft = clampTriggerTopLeftPx(updated.triggerX, screenW, newSizePx, 0.22f)
            val newTop = clampTriggerTopLeftPx(updated.triggerY, screenH, newSizePx, 0.35f)
            if (lp.width != newSizePx || lp.height != newSizePx || lp.leftMargin != newLeft || lp.topMargin != newTop) {
                lp.width = newSizePx
                lp.height = newSizePx
                lp.leftMargin = newLeft
                lp.topMargin = newTop
                bubble.layoutParams = lp
            }
        }
        connectionCanvas?.invalidate()
    }

    private fun updateNodeAndRefresh(nodeId: String, transform: (MappingNodeConfig) -> MappingNodeConfig) {
        val idx = nodes.indexOfFirst { it.id == nodeId }
        if (idx >= 0) {
            val current = nodes[idx]
            val updated = transform(current)
            if (updated == current) return
            nodes[idx] = updated
            if (isAppearanceOnlyChange(current, updated) && isEditingMode && editorRoot != null && overlayVisible) {
                updateTriggerBubbleAppearanceInPlace(updated)
                return
            }
            if (isEditingMode && editorRoot != null && overlayVisible) {
                refreshEditCanvasInPlace(preserveToolbar = true)
            } else {
                rebuildAttachedWindows()
            }
            notifyStateChanged()
        }
    }

    private fun dpF(value: Float): Float = if (!value.isFinite()) 0f else {
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, uiContext.resources.displayMetrics)
    }

    private fun spF(value: Float): Float = if (!value.isFinite()) 0f else {
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, uiContext.resources.displayMetrics)
    }

    private fun dp(value: Float): Int = dpF(value).toInt()

    private fun modeColor(mode: ActionMode): Int = when (mode) {
        ActionMode.TOUCH_REMAP -> 0xFF98F5C8.toInt()
        ActionMode.MULTIPLY -> 0xFFFFB74D.toInt()
        ActionMode.SWIPE -> 0xFF4FC3F7.toInt()
        ActionMode.ORDER -> 0xFFCE93D8.toInt()
        ActionMode.MULTI_TOUCH_MACRO -> 0xFFFF8A65.toInt()
    }

    private inner class EditOverlayRoot(context: Context) : FrameLayout(context) {
        private var backInvokedCallback: Any? = null
        private var registeredDispatcher: Any? = null

        init {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backInvokedCallback == null) {
                try {
                    val dispatcher = findOnBackInvokedDispatcher() ?: return
                    val cb = OnBackInvokedCallback { handleEditBackPressed() }
                    dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
                    backInvokedCallback = cb
                    registeredDispatcher = dispatcher
                } catch (_: Exception) {}
            }
        }

        fun unregisterBackCallback() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val cb = backInvokedCallback as? OnBackInvokedCallback ?: return
                val dispatcher = (registeredDispatcher as? OnBackInvokedDispatcher) ?: findOnBackInvokedDispatcher()
                try {
                    dispatcher?.unregisterOnBackInvokedCallback(cb)
                } catch (_: Exception) {}
                backInvokedCallback = null
                registeredDispatcher = null
            }
        }

        override fun onDetachedFromWindow() {
            unregisterBackCallback()
            super.onDetachedFromWindow()
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_DOWN) return true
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
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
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
                    macroVisualCache[node.id] = MacroCacheEntry(
                        script, baseW, baseH, MacroScriptParser.extractVisualOverlay(script, baseW, baseH)
                    )
                }
            }
            if (activeIds.isEmpty()) macroVisualCache.clear() else macroVisualCache.keys.retainAll(activeIds)
        }

        fun putMacroVisual(nodeId: String, script: String, baseW: Int, baseH: Int, parsed: MacroPreview) {
            macroVisualCache[nodeId] = MacroCacheEntry(
                script, baseW, baseH, parsed.overlay
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            if (isEditCanvas) canvas.drawColor(Color.argb(46, 6, 12, 9))

            val currentNodes = nodesProvider()
            val alpha = if (isEditCanvas) 205 else 95
            for (node in currentNodes) {
                if (!node.triggerX.isFinite() || !node.triggerY.isFinite()) continue
                val baseColor = modeColor(node.mode)
                val lineCol = withAlpha(baseColor, alpha)
                linePaint.color = lineCol
                solidPaint.color = lineCol
                arrowPaint.color = lineCol

                val tx = node.triggerX.coerceIn(0f, 1f) * w
                val ty = node.triggerY.coerceIn(0f, 1f) * h
                if (!tx.isFinite() || !ty.isFinite()) continue

                if (node.mode != ActionMode.MULTI_TOUCH_MACRO) {
                    drawStandardNode(canvas, node, tx, ty, w, h, baseColor)
                } else {
                    drawMacroNode(canvas, node, tx, ty, w, h, baseColor)
                }
            }
        }

        private fun drawStandardNode(
            canvas: Canvas,
            node: MappingNodeConfig,
            tx: Float,
            ty: Float,
            w: Float,
            h: Float,
            baseColor: Int
        ) {
            val targets = node.targets
            if (node.mode == ActionMode.SWIPE && targets.size >= 2) {
                val s = targets[0]
                val e = targets[1]
                if (s.x.isFinite() && s.y.isFinite() && e.x.isFinite() && e.y.isFinite()) {
                    val x1 = s.x.coerceIn(0f, 1f) * w
                    val y1 = s.y.coerceIn(0f, 1f) * h
                    canvas.drawLine(tx, ty, x1, y1, linePaint)
                    drawArrowLine(canvas, x1, y1, e.x.coerceIn(0f, 1f) * w, e.y.coerceIn(0f, 1f) * h)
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
                            drawArrowLine(canvas, prev.x.coerceIn(0f, 1f) * w, prev.y.coerceIn(0f, 1f) * h, px, py)
                        }
                    }
                }
            }
            if (!isEditCanvas) {
                for (idx in targets.indices) {
                    val t = targets[idx]
                    if (!t.x.isFinite() || !t.y.isFinite()) continue
                    drawPreviewReticle(
                        canvas, t.x.coerceIn(0f, 1f) * w, t.y.coerceIn(0f, 1f) * h,
                        "${node.label}:${previewTargetSuffix(node.mode, idx)}", baseColor
                    )
                }
            }
        }

        private fun drawMacroNode(
            canvas: Canvas,
            node: MappingNodeConfig,
            tx: Float,
            ty: Float,
            w: Float,
            h: Float,
            baseColor: Int
        ) {
            val visual = macroVisualCache[node.id]?.visual ?: return
            val steps = visual.steps.ifEmpty {
                visual.points.map { MacroVisualStep.Point(it) } + visual.swipes.map { MacroVisualStep.Swipe(it) }
            }
            var prevX = tx
            var prevY = ty
            for (step in steps) {
                when (step) {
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
                        ) continue
                        val sx = sw.normX1.coerceIn(0f, 1f) * w
                        val sy = sw.normY1.coerceIn(0f, 1f) * h
                        val ex = sw.normX2.coerceIn(0f, 1f) * w
                        val ey = sw.normY2.coerceIn(0f, 1f) * h
                        canvas.drawLine(prevX, prevY, sx, sy, linePaint)
                        drawArrowLine(canvas, sx, sy, ex, ey)
                        drawPreviewReticle(canvas, sx, sy, "${sw.label}a", baseColor)
                        drawPreviewReticle(canvas, ex, ey, "${sw.label}b", baseColor)
                        prevX = ex
                        prevY = ey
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

        private fun drawArrowLine(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float) {
            if (!x1.isFinite() || !y1.isFinite() || !x2.isFinite() || !y2.isFinite()) return
            canvas.drawLine(x1, y1, x2, y2, solidPaint)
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
            canvas.drawPath(arrowPath, arrowPaint)
        }
    }

    private inner class TriggerBubbleView(
        context: Context,
        private val label: String,
        private val badge: String,
        private val accentColor: Int,
        sizeDp: Float,
        opacity: Float,
        private val isEditVisual: Boolean,
        private val isSelected: Boolean = false
    ) : View(context) {

        private var sizeDp: Float = MappingNodeConfig.clampTriggerSizeDp(sizeDp)
        private var opacity: Float = MappingNodeConfig.clampTriggerOpacity(opacity)
        private var pressed = false
        private var hasError = false
        private val minInsetPx = dpF(2.5f)
        private val strokePadPx = dpF(1.25f)
        private val minBadgeGapPx = dpF(1.5f)
        private val pressedTextColor = 0xFF082115.toInt()
        private val errorRingColor = 0xFFFF6B6B.toInt()

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        fun updateAppearance(nextSizeDp: Float, nextOpacity: Float) {
            val clampedSize = MappingNodeConfig.clampTriggerSizeDp(nextSizeDp)
            val clampedOpacity = MappingNodeConfig.clampTriggerOpacity(nextOpacity)
            if (sizeDp != clampedSize || opacity != clampedOpacity) {
                sizeDp = clampedSize
                opacity = clampedOpacity
                invalidate()
            }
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
            val emphasized = isSelected || pressed || hasError
            val strokePx = dpF(computeTriggerStrokeWidthDp(sizeDp, emphasized))
            val insetPx = maxOf(minInsetPx, strokePx / 2f + strokePadPx)
            val r = (minOf(width, height) / 2f - insetPx).coerceAtLeast(8f)
            val effectiveAlpha = if (pressed) 1.0f else MappingNodeConfig.clampTriggerOpacity(opacity)
            val displayAccent = if (!isEditVisual && hasError) errorRingColor else accentColor

            bgPaint.color = if (pressed) {
                withAlpha(displayAccent, (220 * effectiveAlpha).roundToInt())
            } else {
                Color.argb((185 * effectiveAlpha).roundToInt(), 16, 24, 20)
            }
            ringPaint.strokeWidth = strokePx
            val ringAlpha = (235 * effectiveAlpha).roundToInt().let {
                if (isEditVisual && isSelected) it.coerceAtLeast(110) else it
            }
            ringPaint.color = withAlpha(if (isSelected) Color.WHITE else displayAccent, ringAlpha)

            canvas.drawCircle(cx, cy, r, bgPaint)
            canvas.drawCircle(cx, cy, r, ringPaint)

            val showBadge = isEditVisual || pressed
            var labelTextPx = spF(computeTriggerLabelTextSp(sizeDp)).coerceAtMost(r * 0.92f)
            textPaint.textSize = labelTextPx
            if (label.isNotEmpty()) {
                val measuredLabelW = textPaint.measureText(label)
                val maxLabelW = r * 1.62f
                if (measuredLabelW > maxLabelW && measuredLabelW > 0f) {
                    labelTextPx *= (maxLabelW / measuredLabelW)
                    textPaint.textSize = labelTextPx
                }
            }
            textPaint.color = if (pressed) {
                pressedTextColor
            } else {
                withAlpha(0xFFF0F8F4.toInt(), (245 * effectiveAlpha).roundToInt())
            }

            if (showBadge) {
                var badgeTextPx = spF(computeTriggerBadgeTextSp(sizeDp)).coerceAtMost(r * 0.52f)
                subPaint.textSize = badgeTextPx
                if (badge.isNotEmpty()) {
                    val measuredBadgeW = subPaint.measureText(badge)
                    val maxBadgeW = r * 1.48f
                    if (measuredBadgeW > maxBadgeW && measuredBadgeW > 0f) {
                        badgeTextPx *= (maxBadgeW / measuredBadgeW)
                        subPaint.textSize = badgeTextPx
                    }
                }
                val badgeAlpha = (235 * effectiveAlpha).roundToInt().let {
                    if (isEditVisual) it.coerceAtLeast(100) else it
                }
                subPaint.color = if (pressed) pressedTextColor else withAlpha(displayAccent, badgeAlpha)

                val labelH = (-textPaint.fontMetrics.ascent).coerceAtLeast(labelTextPx * 0.72f)
                val badgeH = (-subPaint.fontMetrics.ascent).coerceAtLeast(badgeTextPx * 0.72f)
                val gap = (badgeTextPx * 0.28f).coerceAtLeast(minBadgeGapPx)
                val topY = cy - (labelH + gap + badgeH) / 2f
                canvas.drawText(label, cx, topY + labelH, textPaint)
                canvas.drawText(badge, cx, topY + labelH + gap + badgeH, subPaint)
            } else {
                val fm = textPaint.fontMetrics
                val baseline = cy - (fm.ascent + fm.descent) / 2f
                canvas.drawText(label, cx, baseline, textPaint)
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
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(190, 12, 18, 15) }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = accentColor
            strokeWidth = strokePx
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
            textSize = dp(9f).toFloat()
            color = accentColor
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = (minOf(width, height) / 2f - insetPx).coerceAtLeast(8f)
            canvas.drawCircle(cx, cy, r, fillPaint)
            canvas.drawCircle(cx, cy, r, ringPaint)
            canvas.drawCircle(cx, cy, dotRadiusPx, ringPaint)
            canvas.drawText(caption, cx, cy - r * 0.25f, textPaint)
        }
    }
}

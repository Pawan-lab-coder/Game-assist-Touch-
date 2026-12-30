package com.example.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.window.WindowMetricsHelper
import com.example.data.GestureStepEntity
import com.example.data.GestureStepType
import com.example.data.PresetWithDetails
import com.example.data.SimulationSequenceEntity
import com.example.data.SimulationWithSteps
import com.example.engine.BezierMath
import com.example.engine.ConfigSeverity
import com.example.engine.GesturePathProcessor
import com.example.engine.RawTouchSample
import com.example.engine.TapNodeTimingMode
import com.example.engine.TouchAssistAccessibilityService
import com.example.engine.TouchModeContract
import com.example.ui.theme.GameAssistOverlayTheme
import com.example.ui.theme.MonoTypography
import com.example.ui.theme.OverlayDragHandleHeader
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

// [BLOCK: TOUCH_SIMULATION_EDITOR]
/**
 * On-screen Visual Alignment Canvas & Live Gesture Recorder Overlay:
 * 1. Separate higher-Z-order draggable HUD Control Bar window (`hudView`) so Stop/Save, Try Again,
 *    Rec Live, Pass-Thru, and Add Step buttons ALWAYS receive clicks cleanly and can be moved
 *    anywhere on screen without blocking underlying game elements.
 * 2. Visual Edit Mode renders numbered M3 macro nodes (#1, #2, #3), precision crosshair reticles,
 *    animated directional swipe/Bezier arrows, `ms` delay badges, `ON_RELEASE` / `SWIPE_HOLD`
 *    badges, and dynamic vector connector lines from each active Trigger to its linked macro.
 * 3. Zero-jump drag-and-drop for every node & Bezier control point + draggable Material 3
 *    Node Popover (`nodePopoverView`) with Micro-Nudge D-Pad (`1px` / `5px`) & Hold-Swipe toggle.
 */
class CanvasOverlayController(
    private val context: Context,
    private val windowManager: WindowManager,
    private val onAddStep: (Long, GestureStepType, Float, Float) -> Unit,
    private val onUpdateStep: (GestureStepEntity) -> Unit,
    private val onDeleteStep: (Long) -> Unit,
    private val onUpdateSimulation: (SimulationSequenceEntity) -> Unit,
    private val onSaveRecordedSequence: (Long?, List<GestureStepEntity>) -> Unit,
    private val onTestSimulation: (SimulationWithSteps) -> Unit,
    private val onToggleShowConnections: (Boolean) -> Unit = {},
    private val onCloseCanvas: () -> Unit
) {
    private enum class NodeHandleKind {
        START, END, CTRL1, CTRL2
    }

    private data class DragTarget(
        val stepId: Long,
        val kind: NodeHandleKind,
        val offsetX: Float,
        val offsetY: Float
    )

    private val layoutUpdater = FrameCoalescedLayoutUpdater(windowManager)

    private var canvasView: ComposeView? = null
    private var canvasOwner: OverlayLifecycleOwner? = null
    private var canvasParams: WindowManager.LayoutParams? = null

    private var hudView: ComposeView? = null
    private var hudOwner: OverlayLifecycleOwner? = null
    private var hudParams: WindowManager.LayoutParams? = null

    private var nodePopoverView: ComposeView? = null
    private var nodePopoverOwner: OverlayLifecycleOwner? = null
    private var nodePopoverParams: WindowManager.LayoutParams? = null

    private var activePresetState by mutableStateOf<PresetWithDetails?>(null)
    private var selectedSimulationIdState by mutableStateOf<Long?>(null)
    private var selectedStepIdState by mutableStateOf<Long?>(null)
    private var selectedHandleKindState by mutableStateOf(NodeHandleKind.START)
    private var draggedStepOverride by mutableStateOf<GestureStepEntity?>(null)
    private var themeEpochState by mutableIntStateOf(0)

    private var isRecordingState by mutableStateOf(false)
    private var isPassthroughState by mutableStateOf(false)
    private val recordedSteps = mutableStateListOf<GestureStepEntity>()
    private val liveStrokePoints = mutableStateListOf<Offset>()
    private val rawRecordingSamples = mutableListOf<RawTouchSample>()

    private var recordingSessionStartMonoMs by mutableLongStateOf(0L)
    private var recordingElapsedMsState by mutableLongStateOf(0L)
    private var strokeStartMonoMs: Long = 0L
    private var lastStrokeEndMonoMs: Long = 0L

    private var activeDragTarget: DragTarget? = null
    private var downTouchX = 0f
    private var downTouchY = 0f
    private var isDraggingNode = false

    val isShowing: Boolean get() = canvasView != null

    fun show(preset: PresetWithDetails?, startInRecording: Boolean = false) {
        activePresetState = preset
        if (selectedSimulationIdState == null ||
            preset?.simulations?.none { it.sequence.id == selectedSimulationIdState } == true
        ) {
            selectedSimulationIdState = preset?.simulations?.firstOrNull()?.sequence?.id
        }

        if (startInRecording) {
            startFreshRecordingSession()
        }

        if (canvasView != null) {
            updateCanvasTouchability()
            return
        }

        // 1. Full-screen Visual Canvas + Capture Window
        val cParams = OverlayWindowFactory.createNonFocusableParams(
            x = 0,
            y = 0,
            width = WindowManager.LayoutParams.MATCH_PARENT,
            height = WindowManager.LayoutParams.MATCH_PARENT,
            touchable = !isPassthroughState
        )
        canvasParams = cParams
        val cOwner = OverlayLifecycleOwner().apply { performRestore(null) }
        canvasOwner = cOwner
        val cView = ComposeView(context).apply {
            cOwner.attachToView(this)
            setContent {
                GameAssistOverlayTheme(themeEpoch = themeEpochState) {
                    CanvasLayerContent()
                }
            }
        }
        canvasView = cView
        windowManager.addView(cView, cParams)
        cOwner.onStart()

        // 2. Separate Higher-Z-Order Draggable Floating HUD Control Bar Window
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val hudEstW = WindowMetricsHelper.dpToPx(context, 340f)
        val hudEstH = WindowMetricsHelper.dpToPx(context, 128f)
        val (hx, hy) = WindowMetricsHelper.clampPosition(
            (metrics.widthPx - hudEstW) / 2,
            WindowMetricsHelper.dpToPx(context, 18f),
            hudEstW,
            hudEstH,
            metrics,
            marginPx = 8
        )
        val hParams = OverlayWindowFactory.createNonFocusableParams(
            x = hx,
            y = hy,
            touchable = true
        )
        hudParams = hParams
        val hOwner = OverlayLifecycleOwner().apply { performRestore(null) }
        hudOwner = hOwner
        val hView = ComposeView(context).apply {
            hOwner.attachToView(this)
            setContent {
                GameAssistOverlayTheme(themeEpoch = themeEpochState) {
                    HudControlBarContent()
                }
            }
        }
        hudView = hView
        windowManager.addView(hView, hParams)
        hOwner.onStart()
    }

    fun updatePreset(preset: PresetWithDetails?) {
        activePresetState = preset
        val sims = preset?.simulations ?: emptyList()
        if (sims.none { it.sequence.id == selectedSimulationIdState }) {
            selectedSimulationIdState = sims.firstOrNull()?.sequence?.id
        }
        val currentSteps = currentSelectedSimulation()?.orderedSteps ?: emptyList()
        if (selectedStepIdState != null && currentSteps.none { it.id == selectedStepIdState }) {
            dismissNodePopover()
        }
    }

    fun onConfigurationChanged(newConfig: Configuration) {
        OverlayWindowFactory.dispatchConfigChangeSafe(canvasView, newConfig)
        OverlayWindowFactory.dispatchConfigChangeSafe(hudView, newConfig)
        OverlayWindowFactory.dispatchConfigChangeSafe(nodePopoverView, newConfig)
        themeEpochState++
        clampToScreenBounds()
    }

    fun bringHudAndPopoversToFront() {
        hudView?.let { hv ->
            hudParams?.let { hp ->
                runCatching {
                    if (hv.isAttachedToWindow) {
                        layoutUpdater.clearView(hv)
                        windowManager.removeViewImmediate(hv)
                        windowManager.addView(hv, hp)
                    }
                }
            }
        }
        nodePopoverView?.let { pv ->
            nodePopoverParams?.let { pp ->
                runCatching {
                    if (pv.isAttachedToWindow) {
                        layoutUpdater.clearView(pv)
                        windowManager.removeViewImmediate(pv)
                        windowManager.addView(pv, pp)
                    }
                }
            }
        }
    }

    fun clampToScreenBounds() {
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        hudView?.let { hv ->
            hudParams?.let { hp ->
                val hw = hv.width.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 340f)
                val hh = hv.height.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 128f)
                val (nx, ny) = WindowMetricsHelper.clampPosition(hp.x, hp.y, hw, hh, metrics, 8)
                hp.x = nx
                hp.y = ny
                layoutUpdater.scheduleUpdate(hv, hp)
            }
        }
        nodePopoverView?.let { pv ->
            nodePopoverParams?.let { pp ->
                val pw = pv.width.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 300f)
                val ph = pv.height.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 420f)
                val (nx, ny) = WindowMetricsHelper.clampPosition(pp.x, pp.y, pw, ph, metrics, 8)
                pp.x = nx
                pp.y = ny
                layoutUpdater.scheduleUpdate(pv, pp)
            }
        }
    }

    fun dismiss() {
        isRecordingState = false
        isPassthroughState = false
        draggedStepOverride = null
        recordedSteps.clear()
        liveStrokePoints.clear()
        rawRecordingSamples.clear()
        dismissNodePopover()
        layoutUpdater.cancelAll()

        layoutUpdater.clearView(hudView)
        OverlayWindowFactory.removeViewSafe(windowManager, hudView)
        hudView = null
        hudOwner?.onDestroy()
        hudOwner = null
        hudParams = null

        layoutUpdater.clearView(canvasView)
        OverlayWindowFactory.removeViewSafe(windowManager, canvasView)
        canvasView = null
        canvasOwner?.onDestroy()
        canvasOwner = null
        canvasParams = null
    }

    private fun moveHudToExact(targetX: Int, targetY: Int) {
        val view = hudView ?: return
        val params = hudParams ?: return
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val hw = view.width.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 340f)
        val hh = view.height.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 128f)
        val (nx, ny) = WindowMetricsHelper.clampPosition(targetX, targetY, hw, hh, metrics, 8)
        if (abs(params.x - nx) < 1 && abs(params.y - ny) < 1) return
        params.x = nx
        params.y = ny
        layoutUpdater.scheduleUpdate(view, params)
    }

    private fun moveNodePopoverToExact(targetX: Int, targetY: Int) {
        val view = nodePopoverView ?: return
        val params = nodePopoverParams ?: return
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val pw = view.width.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 304f)
        val ph = view.height.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 420f)
        val (nx, ny) = WindowMetricsHelper.clampPosition(targetX, targetY, pw, ph, metrics, 8)
        if (abs(params.x - nx) < 1 && abs(params.y - ny) < 1) return
        params.x = nx
        params.y = ny
        layoutUpdater.scheduleUpdate(view, params)
    }

    private fun currentSelectedSimulation(): SimulationWithSteps? {
        val sims = activePresetState?.simulations ?: return null
        return sims.firstOrNull { it.sequence.id == selectedSimulationIdState } ?: sims.firstOrNull()
    }

    private fun startFreshRecordingSession() {
        dismissNodePopover()
        draggedStepOverride = null
        recordedSteps.clear()
        liveStrokePoints.clear()
        rawRecordingSamples.clear()
        isPassthroughState = false
        lastStrokeEndMonoMs = 0L
        recordingSessionStartMonoMs = SystemClock.elapsedRealtime()
        recordingElapsedMsState = 0L
        isRecordingState = true
        updateCanvasTouchability()
    }

    private fun stopAndCommitRecording() {
        isRecordingState = false
        rawRecordingSamples.clear()
        liveStrokePoints.clear()
        if (recordedSteps.isNotEmpty()) {
            onSaveRecordedSequence(selectedSimulationIdState, recordedSteps.toList())
            recordedSteps.clear()
        }
    }

    private fun updateCanvasTouchability() {
        val view = canvasView ?: return
        val params = canvasParams ?: return
        val shouldPassThrough = isPassthroughState && !isRecordingState
        val nextFlags = if (shouldPassThrough) {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        if (nextFlags != params.flags) {
            params.flags = nextFlags
            layoutUpdater.scheduleUpdate(view, params, forceImmediate = true)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    private fun CanvasLayerContent() {
        val touchSlop = remember { ViewConfiguration.get(context).scaledTouchSlop }
        val colors = MaterialTheme.colorScheme
        val selectedSim = currentSelectedSimulation()
        val dragOverride = draggedStepOverride
        val displaySteps by remember(isRecordingState, recordedSteps.size, selectedSim, dragOverride) {
            derivedStateOf {
                val base = if (isRecordingState || recordedSteps.isNotEmpty()) {
                    recordedSteps.toList()
                } else {
                    selectedSim?.orderedSteps ?: emptyList()
                }
                if (dragOverride != null) {
                    base.map { if (it.id == dragOverride.id) dragOverride else it }
                } else {
                    base
                }
            }
        }

        val infiniteTransition = rememberInfiniteTransition(label = "swipe_flow")
        val arrowPhase by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "arrow_phase"
        )

        val badgeBgColor = colors.surfaceContainerHigh.copy(alpha = 0.92f).toArgb()
        val badgeTextColor = colors.onSurface.toArgb()
        val warnBadgeColor = colors.secondary.toArgb()
        val holdBadgeColor = colors.tertiary.toArgb()

        // Zero-allocation cached drawing objects
        val labelPaint = remember {
            Paint().apply {
                isAntiAlias = true
                textSize = 28f
                textAlign = Paint.Align.CENTER
                isFakeBoldText = true
            }
        }
        val badgeBgPaint = remember(badgeBgColor) {
            Paint().apply {
                isAntiAlias = true
                color = badgeBgColor
            }
        }
        val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f) }
        val badgeRingDashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 5f), 0f) }
        val reusableBezierPath = remember { Path() }
        val reusableLivePath = remember { Path() }
        val reusableRect = remember { RectF() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    if (isPassthroughState && !isRecordingState) {
                        Color.Transparent
                    } else {
                        colors.scrim.copy(alpha = 0.22f)
                    }
                )
                .pointerInteropFilter { event ->
                    val livePassthrough = isPassthroughState
                    val liveRecording = isRecordingState
                    if (livePassthrough && !liveRecording) return@pointerInteropFilter false

                    if (liveRecording) {
                        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
                        val rawX = event.rawX.coerceIn(0f, metrics.widthPx.toFloat())
                        val rawY = event.rawY.coerceIn(0f, metrics.heightPx.toFloat())
                        val nowMono = SystemClock.elapsedRealtime()

                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                strokeStartMonoMs = nowMono
                                liveStrokePoints.clear()
                                rawRecordingSamples.clear()
                                rawRecordingSamples.add(RawTouchSample(rawX, rawY, nowMono))
                                liveStrokePoints.add(Offset(rawX, rawY))
                                true
                            }
                            MotionEvent.ACTION_MOVE -> {
                                val lastRaw = rawRecordingSamples.lastOrNull()
                                rawRecordingSamples.add(RawTouchSample(rawX, rawY, nowMono))
                                // Only append visible preview vertices when finger moves >= 2px
                                if (lastRaw == null || hypot(rawX - lastRaw.x, rawY - lastRaw.y) >= 2f) {
                                    liveStrokePoints.add(Offset(rawX, rawY))
                                }
                                true
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                rawRecordingSamples.add(RawTouchSample(rawX, rawY, nowMono))
                                val processed = GesturePathProcessor.processStroke(
                                    rawSamples = rawRecordingSamples.toList(),
                                    simulationId = 0L,
                                    baseOrder = recordedSteps.size
                                )
                                if (processed.isNotEmpty()) {
                                    if (recordedSteps.isNotEmpty()) {
                                        val postDelay = if (lastStrokeEndMonoMs > 0L) {
                                            (strokeStartMonoMs - lastStrokeEndMonoMs).coerceIn(20L, 3000L)
                                        } else {
                                            50L
                                        }
                                        val prevIdx = recordedSteps.lastIndex
                                        recordedSteps[prevIdx] = recordedSteps[prevIdx].copy(postDelayMs = postDelay)
                                    }
                                    recordedSteps.addAll(processed)
                                    lastStrokeEndMonoMs = nowMono
                                }
                                rawRecordingSamples.clear()
                                liveStrokePoints.clear()
                                true
                            }
                            else -> false
                        }
                    } else {
                        // Read fresh steps directly from mutable state to avoid stale captures
                        val steps = currentSelectedSimulation()?.orderedSteps ?: return@pointerInteropFilter false
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                downTouchX = event.rawX
                                downTouchY = event.rawY
                                isDraggingNode = false

                                val hit = findNearestHandle(steps, event.rawX, event.rawY, maxRadiusPx = 68f)
                                activeDragTarget = hit
                                hit != null
                            }
                            MotionEvent.ACTION_MOVE -> {
                                val target = activeDragTarget ?: return@pointerInteropFilter false
                                if (!isDraggingNode && (hypot(event.rawX - downTouchX, event.rawY - downTouchY) > touchSlop)) {
                                    isDraggingNode = true
                                }
                                if (isDraggingNode) {
                                    val step = steps.firstOrNull { it.id == target.stepId } ?: return@pointerInteropFilter false
                                    val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
                                    val nx = (event.rawX - target.offsetX).coerceIn(12f, metrics.widthPx - 12f)
                                    val ny = (event.rawY - target.offsetY).coerceIn(12f, metrics.heightPx - 12f)
                                    val updated = applyHandlePosition(step, target.kind, nx, ny)
                                    // Local override during drag prevents Room emit -> recomposition loops
                                    draggedStepOverride = updated
                                    selectedStepIdState = updated.id
                                    selectedHandleKindState = target.kind
                                }
                                true
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                val target = activeDragTarget
                                val pendingOverride = draggedStepOverride
                                if (target != null && isDraggingNode && pendingOverride != null) {
                                    onUpdateStep(pendingOverride)
                                } else if (target != null && !isDraggingNode) {
                                    val step = steps.firstOrNull { it.id == target.stepId }
                                    if (step != null) {
                                        selectedStepIdState = step.id
                                        selectedHandleKindState = target.kind
                                        showNodePopover(step)
                                    }
                                } else if (target == null) {
                                    dismissNodePopover()
                                }
                                draggedStepOverride = null
                                activeDragTarget = null
                                isDraggingNode = false
                                target != null
                            }
                            else -> false
                        }
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val connectorDash = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), -arrowPhase * 28f)

                val nodeBackdrop = colors.surfaceContainerLow.copy(alpha = 0.84f)
                val primaryColor = colors.primary
                val secondaryColor = colors.secondary
                val tertiaryColor = colors.tertiary
                val errorColor = colors.error

                // 1. Trigger-to-Macro / Trigger-to-Action Connector Lines (OFF by default unless toggled)
                val preset = activePresetState
                if (preset != null && !isRecordingState && preset.preset.showConnections) {
                    preset.triggers.forEach { trigger ->
                        val halfTriggerPx = WindowMetricsHelper.dpToPx(context, trigger.sizeDp) / 2f
                        val tCenter = Offset(trigger.xPos + halfTriggerPx, trigger.yPos + halfTriggerPx)
                        val relAction = trigger.releaseAction
                        val linkedFirstStep = preset.simulations
                            .firstOrNull { it.sequence.id == trigger.linkedSimulationId }
                            ?.orderedSteps
                            ?.firstOrNull { it.stepType != GestureStepType.DELAY }
                        if (linkedFirstStep != null) {
                            val mStart = if (dragOverride?.id == linkedFirstStep.id) {
                                Offset(dragOverride.startX, dragOverride.startY)
                            } else {
                                Offset(linkedFirstStep.startX, linkedFirstStep.startY)
                            }
                            drawLine(
                                color = primaryColor.copy(alpha = 0.65f),
                                start = tCenter,
                                end = mStart,
                                strokeWidth = 3f,
                                pathEffect = connectorDash
                            )
                            drawCircle(primaryColor, radius = 5f, center = tCenter)
                        } else if (relAction != null) {
                            val target = Offset(relAction.x, relAction.y)
                            drawLine(
                                color = secondaryColor.copy(alpha = 0.65f),
                                start = tCenter,
                                end = target,
                                strokeWidth = 2.5f,
                                pathEffect = connectorDash
                            )
                            drawCircle(secondaryColor, radius = 5f, center = target)
                        }
                    }
                }

                // 2. Macro Click / Linear / Bezier Nodes, Directional Arrows, & Badges
                displaySteps.forEachIndexed { idx, step ->
                    val isSelected = !isRecordingState && step.id == selectedStepIdState
                    val start = Offset(step.startX, step.startY)
                    val end = Offset(step.endX, step.endY)

                    when (step.stepType) {
                        GestureStepType.TAP -> {
                            val tapBadge = when {
                                step.holdUntilRelease && step.executeOnRelease -> "HOLD • REL"
                                step.holdUntilRelease -> "HOLD"
                                step.executeOnRelease -> "ON_RELEASE"
                                else -> null
                            }
                            val tapBadgeColor = if (step.holdUntilRelease) holdBadgeColor else warnBadgeColor
                            drawCrosshairNode(
                                center = start,
                                numberText = "#${idx + 1}",
                                accentColor = when {
                                    isSelected -> errorColor
                                    step.holdUntilRelease -> tertiaryColor
                                    step.executeOnRelease -> secondaryColor
                                    else -> primaryColor
                                },
                                backdropColor = nodeBackdrop,
                                selected = isSelected,
                                labelPaint = labelPaint,
                                bgPaint = badgeBgPaint,
                                badgeRect = reusableRect,
                                badgeDashEffect = badgeRingDashEffect,
                                textColor = badgeTextColor,
                                badgeLabel = tapBadge,
                                badgeTextColor = tapBadgeColor
                            )
                        }
                        GestureStepType.LINEAR_SWIPE -> {
                            val swipeLineColor = if (step.holdAtEndUntilRelease) tertiaryColor else primaryColor
                            drawLine(
                                color = swipeLineColor.copy(alpha = 0.85f),
                                start = start,
                                end = end,
                                strokeWidth = if (isSelected) 5f else 4f,
                                pathEffect = dashEffect
                            )
                            val ax = start.x + (end.x - start.x) * arrowPhase
                            val ay = start.y + (end.y - start.y) * arrowPhase
                            val angle = atan2(end.y - start.y, end.x - start.x)
                            drawDirectionalArrow(Offset(ax, ay), angle, swipeLineColor)

                            drawCrosshairNode(
                                center = start,
                                numberText = "#${idx + 1}",
                                accentColor = if (isSelected && selectedHandleKindState == NodeHandleKind.START) errorColor else primaryColor,
                                backdropColor = nodeBackdrop,
                                selected = isSelected && selectedHandleKindState == NodeHandleKind.START,
                                labelPaint = labelPaint,
                                bgPaint = badgeBgPaint,
                                badgeRect = reusableRect,
                                badgeDashEffect = badgeRingDashEffect,
                                textColor = badgeTextColor
                            )
                            drawCrosshairNode(
                                center = end,
                                numberText = "END",
                                accentColor = if (isSelected && selectedHandleKindState == NodeHandleKind.END) errorColor else tertiaryColor,
                                backdropColor = nodeBackdrop,
                                selected = isSelected && selectedHandleKindState == NodeHandleKind.END,
                                labelPaint = labelPaint,
                                bgPaint = badgeBgPaint,
                                badgeRect = reusableRect,
                                badgeDashEffect = badgeRingDashEffect,
                                textColor = badgeTextColor,
                                badgeLabel = if (step.holdAtEndUntilRelease) "SWIPE_HOLD" else null,
                                badgeTextColor = holdBadgeColor
                            )
                        }
                        GestureStepType.BEZIER_SWIPE -> {
                            reusableBezierPath.reset()
                            reusableBezierPath.moveTo(step.startX, step.startY)
                            reusableBezierPath.cubicTo(
                                step.controlX1,
                                step.controlY1,
                                step.controlX2,
                                step.controlY2,
                                step.endX,
                                step.endY
                            )
                            drawPath(
                                path = reusableBezierPath,
                                color = secondaryColor.copy(alpha = 0.9f),
                                style = Stroke(width = if (isSelected) 5.5f else 4.5f)
                            )

                            val (bx, by) = BezierMath.cubicPoint(
                                arrowPhase,
                                step.startX, step.startY,
                                step.controlX1, step.controlY1,
                                step.controlX2, step.controlY2,
                                step.endX, step.endY
                            )
                            val nextT = (arrowPhase + 0.04f).coerceAtMost(1f)
                            val (nx, ny) = BezierMath.cubicPoint(
                                nextT,
                                step.startX, step.startY,
                                step.controlX1, step.controlY1,
                                step.controlX2, step.controlY2,
                                step.endX, step.endY
                            )
                            drawDirectionalArrow(Offset(bx, by), atan2(ny - by, nx - bx), primaryColor)

                            val c1 = Offset(step.controlX1, step.controlY1)
                            val c2 = Offset(step.controlX2, step.controlY2)
                            drawLine(secondaryColor.copy(alpha = 0.45f), start, c1, 2f)
                            drawLine(secondaryColor.copy(alpha = 0.45f), end, c2, 2f)

                            drawCrosshairNode(
                                center = c1,
                                numberText = "C1",
                                accentColor = secondaryColor,
                                backdropColor = nodeBackdrop,
                                selected = isSelected && selectedHandleKindState == NodeHandleKind.CTRL1,
                                labelPaint = labelPaint,
                                bgPaint = badgeBgPaint,
                                badgeRect = reusableRect,
                                badgeDashEffect = badgeRingDashEffect,
                                textColor = badgeTextColor,
                                radiusPx = 20f
                            )
                            drawCrosshairNode(
                                center = c2,
                                numberText = "C2",
                                accentColor = secondaryColor,
                                backdropColor = nodeBackdrop,
                                selected = isSelected && selectedHandleKindState == NodeHandleKind.CTRL2,
                                labelPaint = labelPaint,
                                bgPaint = badgeBgPaint,
                                badgeRect = reusableRect,
                                badgeDashEffect = badgeRingDashEffect,
                                textColor = badgeTextColor,
                                radiusPx = 20f
                            )
                            drawCrosshairNode(
                                center = start,
                                numberText = "#${idx + 1}",
                                accentColor = if (isSelected && selectedHandleKindState == NodeHandleKind.START) errorColor else primaryColor,
                                backdropColor = nodeBackdrop,
                                selected = isSelected && selectedHandleKindState == NodeHandleKind.START,
                                labelPaint = labelPaint,
                                bgPaint = badgeBgPaint,
                                badgeRect = reusableRect,
                                badgeDashEffect = badgeRingDashEffect,
                                textColor = badgeTextColor
                            )
                            drawCrosshairNode(
                                center = end,
                                numberText = "END",
                                accentColor = if (isSelected && selectedHandleKindState == NodeHandleKind.END) errorColor else tertiaryColor,
                                backdropColor = nodeBackdrop,
                                selected = isSelected && selectedHandleKindState == NodeHandleKind.END,
                                labelPaint = labelPaint,
                                bgPaint = badgeBgPaint,
                                badgeRect = reusableRect,
                                badgeDashEffect = badgeRingDashEffect,
                                textColor = badgeTextColor,
                                badgeLabel = if (step.holdAtEndUntilRelease) "SWIPE_HOLD" else null,
                                badgeTextColor = holdBadgeColor
                            )
                        }
                        GestureStepType.DELAY -> Unit
                    }

                    if (idx < displaySteps.lastIndex) {
                        val nextStep = displaySteps[idx + 1]
                        if (step.stepType != GestureStepType.DELAY && nextStep.stepType != GestureStepType.DELAY) {
                            val from = if (step.stepType == GestureStepType.TAP) start else end
                            val to = Offset(nextStep.startX, nextStep.startY)
                            drawLine(
                                color = secondaryColor.copy(alpha = 0.45f),
                                start = from,
                                end = to,
                                strokeWidth = 2f,
                                pathEffect = dashEffect
                            )
                            val mid = Offset((from.x + to.x) / 2f, (from.y + to.y) / 2f)
                            drawDelayBadge(mid, "+${step.postDelayMs}ms", labelPaint, badgeBgPaint, reusableRect, warnBadgeColor)
                        }
                    }
                }

                // Live recording finger trail (reusable Path, zero per-frame allocation)
                if (liveStrokePoints.size > 1) {
                    reusableLivePath.reset()
                    reusableLivePath.moveTo(liveStrokePoints[0].x, liveStrokePoints[0].y)
                    for (i in 1 until liveStrokePoints.size) {
                        val pt = liveStrokePoints[i]
                        reusableLivePath.lineTo(pt.x, pt.y)
                    }
                    drawPath(
                        path = reusableLivePath,
                        color = errorColor,
                        style = Stroke(width = 5.5f)
                    )
                }
            }
        }
    }

    @Composable
    private fun HudControlBarContent() {
        val selectedSim = currentSelectedSimulation()
        val sims = activePresetState?.simulations ?: emptyList()
        val colors = MaterialTheme.colorScheme
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val hasResolutionMismatch = activePresetState?.preset?.hasResolutionMismatch(
            metrics.widthPx,
            metrics.heightPx
        ) == true

        LaunchedEffect(isRecordingState, recordingSessionStartMonoMs) {
            while (isRecordingState) {
                recordingElapsedMsState = (SystemClock.elapsedRealtime() - recordingSessionStartMonoMs).coerceAtLeast(0L)
                delay(64L)
            }
        }

        val headerSubtitle by remember(isRecordingState, recordedSteps.size, recordingElapsedMsState, selectedSim) {
            derivedStateOf {
                if (isRecordingState) {
                    "${recordedSteps.size} strokes • ${recordingElapsedMsState}ms"
                } else {
                    "${selectedSim?.orderedSteps?.size ?: 0} steps • Tap node or drag bar"
                }
            }
        }

        Surface(
            modifier = Modifier
                .widthIn(min = 296.dp, max = 440.dp)
                .padding(4.dp),
            shape = RoundedCornerShape(16.dp),
            color = colors.surfaceContainerHigh.copy(alpha = 0.96f),
            tonalElevation = 0.dp,
            border = BorderStroke(
                1.dp,
                if (isRecordingState) colors.error else colors.outlineVariant
            )
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Draggable Top Header + Live Stroke & ms Counter + Close
                OverlayDragHandleHeader(
                    title = if (isRecordingState) "Live Recording" else "Overlay Studio • ${selectedSim?.sequence?.name ?: "Macro"}",
                    subtitle = headerSubtitle,
                    accentColor = if (isRecordingState) colors.error else colors.primary,
                    getWindowPosition = {
                        val p = hudParams
                        (p?.x ?: 0) to (p?.y ?: 0)
                    },
                    onMoveWindow = { nx, ny -> moveHudToExact(nx, ny) },
                    trailingActions = {
                        IconButton(
                            onClick = { onCloseCanvas() }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close visual canvas overlay",
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                )

                if (hasResolutionMismatch) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.secondaryContainer.copy(alpha = 0.7f))
                            .border(1.dp, colors.secondary.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = "Display resolution changed",
                            tint = colors.onSecondaryContainer,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "Screen size changed vs saved preset (coords clamped)",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Macro Switcher Row (when not recording)
                if (!isRecordingState && sims.isNotEmpty()) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        items(sims, key = { it.sequence.id }) { sim ->
                            val selected = sim.sequence.id == selectedSim?.sequence?.id
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) colors.primaryContainer else colors.surfaceContainerLow)
                                    .border(
                                        1.dp,
                                        if (selected) colors.primary else colors.outlineVariant,
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable {
                                        selectedSimulationIdState = sim.sequence.id
                                        dismissNodePopover()
                                    }
                                    .padding(horizontal = 9.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = sim.sequence.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // Action Row: Recording Controls OR Visual Edit Controls
                if (isRecordingState) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.secondaryContainer)
                                .border(1.dp, colors.secondary, RoundedCornerShape(10.dp))
                                .clickable { startFreshRecordingSession() }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Reset and try recording again",
                                tint = colors.onSecondaryContainer,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Try Again",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSecondaryContainer,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Row(
                            modifier = Modifier
                                .weight(1.2f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.tertiaryContainer)
                                .border(1.dp, colors.tertiary, RoundedCornerShape(10.dp))
                                .clickable { stopAndCommitRecording() }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Stop,
                                contentDescription = "Stop recording and save steps",
                                tint = colors.onTertiaryContainer,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Stop & Save",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onTertiaryContainer,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        HudChipButton(
                            label = "Rec",
                            containerColor = colors.errorContainer,
                            contentColor = colors.onErrorContainer,
                            borderColor = colors.error,
                            icon = Icons.Default.FiberManualRecord,
                            onClick = { startFreshRecordingSession() }
                        )

                        val simId = selectedSim?.sequence?.id
                        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
                        val cx = metrics.widthPx / 2f
                        val cy = metrics.heightPx / 2f

                        HudChipButton(
                            label = "+Tap",
                            containerColor = colors.primaryContainer,
                            contentColor = colors.onPrimaryContainer,
                            borderColor = colors.primary,
                            icon = Icons.Default.Add,
                            onClick = { if (simId != null) onAddStep(simId, GestureStepType.TAP, cx, cy) }
                        )
                        HudChipButton(
                            label = "+Swipe",
                            containerColor = colors.tertiaryContainer,
                            contentColor = colors.onTertiaryContainer,
                            borderColor = colors.tertiary,
                            icon = Icons.Default.Add,
                            onClick = { if (simId != null) onAddStep(simId, GestureStepType.LINEAR_SWIPE, cx, cy) }
                        )
                        HudChipButton(
                            label = "+Curve",
                            containerColor = colors.secondaryContainer,
                            contentColor = colors.onSecondaryContainer,
                            borderColor = colors.secondary,
                            icon = Icons.Default.Add,
                            onClick = { if (simId != null) onAddStep(simId, GestureStepType.BEZIER_SWIPE, cx, cy) }
                        )
                        HudChipButton(
                            label = if (isPassthroughState) "Edit" else "Game",
                            containerColor = if (isPassthroughState) colors.secondaryContainer else colors.surfaceContainerLow,
                            contentColor = if (isPassthroughState) colors.onSecondaryContainer else colors.onSurfaceVariant,
                            borderColor = if (isPassthroughState) colors.secondary else colors.outlineVariant,
                            icon = Icons.Default.TouchApp,
                            onClick = {
                                isPassthroughState = !isPassthroughState
                                updateCanvasTouchability()
                            }
                        )
                        val connectionsOn = activePresetState?.preset?.showConnections == true
                        HudChipButton(
                            label = if (connectionsOn) "Links" else "NoLink",
                            containerColor = if (connectionsOn) colors.primaryContainer else colors.surfaceContainerLow,
                            contentColor = if (connectionsOn) colors.onPrimaryContainer else colors.onSurfaceVariant,
                            borderColor = if (connectionsOn) colors.primary else colors.outlineVariant,
                            icon = Icons.Default.PlayArrow,
                            onClick = { onToggleShowConnections(!connectionsOn) }
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun HudChipButton(
        label: String,
        containerColor: Color,
        contentColor: Color,
        borderColor: Color,
        icon: androidx.compose.ui.graphics.vector.ImageVector,
        onClick: () -> Unit
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(containerColor)
                .border(1.dp, borderColor.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                .clickable { onClick() }
                .padding(horizontal = 7.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Icon(icon, contentDescription = label, tint = contentColor, modifier = Modifier.size(12.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = contentColor, fontWeight = FontWeight.SemiBold)
        }
    }

    private fun showNodePopover(step: GestureStepEntity) {
        selectedStepIdState = step.id
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val popW = WindowMetricsHelper.dpToPx(context, 304f)
        val popH = WindowMetricsHelper.dpToPx(context, 420f)
        val (hx, hy) = getHandleCoordinates(step, selectedHandleKindState)

        val prefX = if (hx + popW + 48 < metrics.widthPx) hx.roundToInt() + 36 else hx.roundToInt() - popW - 36
        val prefY = hy.roundToInt() - popH / 3
        val (cx, cy) = WindowMetricsHelper.clampPosition(prefX, prefY, popW, popH, metrics, 10)

        if (nodePopoverView != null) {
            nodePopoverParams?.let { pp ->
                pp.x = cx
                pp.y = cy
                layoutUpdater.scheduleUpdate(nodePopoverView, pp, forceImmediate = true)
            }
            return
        }

        val params = OverlayWindowFactory.createNonFocusableParams(x = cx, y = cy, touchable = true)
        nodePopoverParams = params
        val owner = OverlayLifecycleOwner().apply { performRestore(null) }
        nodePopoverOwner = owner
        val view = ComposeView(context).apply {
            owner.attachToView(this)
            setContent {
                GameAssistOverlayTheme(themeEpoch = themeEpochState) {
                    NodeCustomizationPopover()
                }
            }
        }
        nodePopoverView = view
        windowManager.addView(view, params)
        owner.onStart()
    }

    fun dismissNodePopover() {
        layoutUpdater.clearView(nodePopoverView)
        OverlayWindowFactory.removeViewSafe(windowManager, nodePopoverView)
        nodePopoverView = null
        nodePopoverOwner?.onDestroy()
        nodePopoverOwner = null
        nodePopoverParams = null
        selectedStepIdState = null
    }

    @Composable
    private fun NodeCustomizationPopover() {
        val sim = currentSelectedSimulation() ?: return
        val baseStep = sim.orderedSteps.firstOrNull { it.id == selectedStepIdState } ?: return
        val step = draggedStepOverride?.takeIf { it.id == baseStep.id } ?: baseStep
        val handleKind = selectedHandleKindState
        val (hx, hy) = getHandleCoordinates(step, handleKind)
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val maxPopoverHeight = (metrics.heightDp * 0.78f).coerceIn(300f, 580f).dp
        val colors = MaterialTheme.colorScheme
        val coordText by remember(hx, hy) {
            derivedStateOf { "XY (${hx.roundToInt()}, ${hy.roundToInt()})px" }
        }

        Surface(
            modifier = Modifier
                .widthIn(min = 286.dp, max = 328.dp)
                .heightIn(max = maxPopoverHeight)
                .padding(4.dp),
            shape = RoundedCornerShape(16.dp),
            color = colors.surfaceContainerHigh.copy(alpha = 0.96f),
            tonalElevation = 0.dp,
            border = BorderStroke(1.dp, colors.secondary.copy(alpha = 0.65f))
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Draggable Header Bar (drag isolated to left handle; Delete/Close unblocked)
                OverlayDragHandleHeader(
                    title = "Node #${step.stepOrder + 1} (${handleKind.name})",
                    subtitle = coordText,
                    accentColor = colors.secondary,
                    getWindowPosition = {
                        val p = nodePopoverParams
                        (p?.x ?: 0) to (p?.y ?: 0)
                    },
                    onMoveWindow = { nx, ny -> moveNodePopoverToExact(nx, ny) },
                    trailingActions = {
                        IconButton(
                            onClick = {
                                val idToDelete = step.id
                                draggedStepOverride = null
                                onDeleteStep(idToDelete)
                                dismissNodePopover()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Delete macro step",
                                tint = colors.error,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        IconButton(
                            onClick = { dismissNodePopover() }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close node popover",
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                )

                // Micro-Nudge D-Pad (1px / 5px) for exact pixel placement
                MicroNudgeDPad(
                    xCoord = hx.roundToInt(),
                    yCoord = hy.roundToInt(),
                    accentColor = colors.primary,
                    onNudge = { dx, dy ->
                        val curMetrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
                        val nx = (hx + dx).coerceIn(4f, curMetrics.widthPx - 4f)
                        val ny = (hy + dy).coerceIn(4f, curMetrics.heightPx - 4f)
                        onUpdateStep(applyHandlePosition(step, handleKind, nx, ny))
                    }
                )

                // Step Type Switcher (auto-clears incompatible flags & initializes valid endpoints)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(
                        GestureStepType.TAP to "Tap",
                        GestureStepType.LINEAR_SWIPE to "Swipe",
                        GestureStepType.BEZIER_SWIPE to "Bezier"
                    ).forEach { (type, label) ->
                        val selected = step.stepType == type
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) colors.primaryContainer else colors.surfaceContainerLow)
                                .border(
                                    1.dp,
                                    if (selected) colors.primary else colors.outlineVariant,
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable {
                                    onUpdateStep(TouchModeContract.applyStepTypeChange(step, type))
                                }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                // Mutually Exclusive 3-Way Tap Node Timing Mode (prevents mixing HOLD + ON_RELEASE)
                if (step.stepType == GestureStepType.TAP) {
                    val activeTiming = TapNodeTimingMode.fromStep(step)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surfaceContainerLow)
                            .border(1.dp, colors.outlineVariant, RoundedCornerShape(10.dp))
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Tap Timing Mode (Select 1)",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            TapNodeTimingMode.entries.forEach { timing ->
                                val selected = activeTiming == timing
                                val (bg, fg, borderCol) = when {
                                    !selected -> Triple(colors.surfaceContainerHigh, colors.onSurfaceVariant, colors.outlineVariant)
                                    timing == TapNodeTimingMode.HOLD_UNTIL_RELEASE ->
                                        Triple(colors.tertiaryContainer, colors.onTertiaryContainer, colors.tertiary)
                                    timing == TapNodeTimingMode.EXECUTE_ON_RELEASE ->
                                        Triple(colors.secondaryContainer, colors.onSecondaryContainer, colors.secondary)
                                    else -> Triple(colors.primaryContainer, colors.onPrimaryContainer, colors.primary)
                                }
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(bg)
                                        .border(1.dp, borderCol, RoundedCornerShape(8.dp))
                                        .clickable {
                                            onUpdateStep(TouchModeContract.applyTapNodeTiming(step, timing))
                                        }
                                        .padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = timing.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = fg,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        Text(
                            text = when (activeTiming) {
                                TapNodeTimingMode.NORMAL -> "Instant timed tap using duration slider below."
                                TapNodeTimingMode.HOLD_UNTIL_RELEASE -> "HOLD: Keeps virtual finger pressed until trigger release."
                                TapNodeTimingMode.EXECUTE_ON_RELEASE -> "ON_RELEASE: Arms on press, taps when trigger lifts."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = when (activeTiming) {
                                TapNodeTimingMode.NORMAL -> colors.onSurfaceVariant
                                TapNodeTimingMode.HOLD_UNTIL_RELEASE -> colors.tertiary
                                TapNodeTimingMode.EXECUTE_ON_RELEASE -> colors.secondary
                            }
                        )
                    }
                }

                // Linked Trigger Conflict Warning Note
                val linkedIssues = remember(activePresetState, sim.sequence.id, step) {
                    val preset = activePresetState ?: return@remember emptyList()
                    val accReady = TouchAssistAccessibilityService.isConnected.value
                    preset.triggers
                        .filter { it.linkedSimulationId == sim.sequence.id }
                        .flatMap { trig ->
                            TouchModeContract.resolveExecutionPlan(trig, sim, accReady).issues
                                .filter { it.severity == ConfigSeverity.ERROR || it.severity == ConfigSeverity.WARNING }
                                .map { "[${trig.label}] ${it.message}" }
                        }
                }
                if (linkedIssues.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.errorContainer.copy(alpha = 0.72f))
                            .border(1.dp, colors.error.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = "Trigger conflict warning",
                                tint = colors.error,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "Linked Trigger Notice",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onErrorContainer,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        linkedIssues.take(2).forEach { msg ->
                            Text(
                                text = "• $msg",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onErrorContainer
                            )
                        }
                    }
                }

                // Swipe Node "Hold Swipe Until Trigger Release" Toggle
                if (step.isSwipeStep) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surfaceContainerLow)
                            .border(
                                1.dp,
                                if (step.holdAtEndUntilRelease) colors.tertiary else colors.outlineVariant,
                                RoundedCornerShape(10.dp)
                            )
                            .clickable {
                                onUpdateStep(step.copy(holdAtEndUntilRelease = !step.holdAtEndUntilRelease))
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "Hold Swipe Until Release",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (step.holdAtEndUntilRelease) colors.tertiary else colors.onSurface,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (step.holdAtEndUntilRelease) {
                                    "SWIPE_HOLD: Keep finger pressed at endpoint"
                                } else {
                                    "Release swipe immediately after duration"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(
                            checked = step.holdAtEndUntilRelease,
                            onCheckedChange = { checked ->
                                onUpdateStep(step.copy(holdAtEndUntilRelease = checked))
                            }
                        )
                    }
                }

                // Duration ms slider
                Column {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Duration", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        Text("${step.durationMs}ms", style = MonoTypography.readoutSmall, color = colors.tertiary)
                    }
                    Slider(
                        value = step.durationMs.toFloat().coerceIn(15f, 1500f),
                        onValueChange = { onUpdateStep(step.copy(durationMs = it.roundToInt().toLong())) },
                        valueRange = 15f..1500f,
                        modifier = Modifier.height(26.dp)
                    )
                }

                // Post-Action Delay ms slider
                Column {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Post Delay", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        Text("${step.postDelayMs}ms", style = MonoTypography.readoutSmall, color = colors.secondary)
                    }
                    Slider(
                        value = step.postDelayMs.toFloat().coerceIn(0f, 1500f),
                        onValueChange = { onUpdateStep(step.copy(postDelayMs = it.roundToInt().toLong())) },
                        valueRange = 0f..1500f,
                        modifier = Modifier.height(26.dp)
                    )
                }

                // Repeat Count & Run Test
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(1, 3, 5, 0).forEach { loopVal ->
                            val selected = sim.sequence.loopCount == loopVal
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) colors.primaryContainer else colors.surfaceContainerLow)
                                    .border(
                                        1.dp,
                                        if (selected) colors.primary else colors.outlineVariant,
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable {
                                        onUpdateSimulation(sim.sequence.copy(loopCount = loopVal))
                                    }
                                    .padding(horizontal = 8.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = if (loopVal == 0) "∞" else "${loopVal}x",
                                    style = MonoTypography.readoutSmall,
                                    color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Button(
                        onClick = { onTestSimulation(sim) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.tertiary,
                            contentColor = colors.onTertiary
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Test", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    private fun findNearestHandle(
        steps: List<GestureStepEntity>,
        touchX: Float,
        touchY: Float,
        maxRadiusPx: Float
    ): DragTarget? {
        var bestDist = maxRadiusPx
        var best: DragTarget? = null
        steps.forEach { step ->
            if (step.stepType == GestureStepType.DELAY) return@forEach
            val handles = buildList {
                add(NodeHandleKind.START to Offset(step.startX, step.startY))
                if (step.stepType == GestureStepType.LINEAR_SWIPE || step.stepType == GestureStepType.BEZIER_SWIPE) {
                    add(NodeHandleKind.END to Offset(step.endX, step.endY))
                }
                if (step.stepType == GestureStepType.BEZIER_SWIPE) {
                    add(NodeHandleKind.CTRL1 to Offset(step.controlX1, step.controlY1))
                    add(NodeHandleKind.CTRL2 to Offset(step.controlX2, step.controlY2))
                }
            }
            handles.forEach { (kind, pos) ->
                val d = hypot(touchX - pos.x, touchY - pos.y)
                if (d < bestDist) {
                    bestDist = d
                    best = DragTarget(
                        stepId = step.id,
                        kind = kind,
                        offsetX = touchX - pos.x,
                        offsetY = touchY - pos.y
                    )
                }
            }
        }
        return best
    }

    private fun getHandleCoordinates(step: GestureStepEntity, kind: NodeHandleKind): Pair<Float, Float> {
        return when (kind) {
            NodeHandleKind.START -> step.startX to step.startY
            NodeHandleKind.END -> step.endX to step.endY
            NodeHandleKind.CTRL1 -> step.controlX1 to step.controlY1
            NodeHandleKind.CTRL2 -> step.controlX2 to step.controlY2
        }
    }

    private fun applyHandlePosition(
        step: GestureStepEntity,
        kind: NodeHandleKind,
        nx: Float,
        ny: Float
    ): GestureStepEntity {
        return when (kind) {
            NodeHandleKind.START -> step.copy(startX = nx, startY = ny)
            NodeHandleKind.END -> step.copy(endX = nx, endY = ny)
            NodeHandleKind.CTRL1 -> step.copy(controlX1 = nx, controlY1 = ny)
            NodeHandleKind.CTRL2 -> step.copy(controlX2 = nx, controlY2 = ny)
        }
    }

    private fun DrawScope.drawCrosshairNode(
        center: Offset,
        numberText: String,
        accentColor: Color,
        backdropColor: Color,
        selected: Boolean,
        labelPaint: Paint,
        bgPaint: Paint,
        badgeRect: RectF,
        badgeDashEffect: PathEffect,
        textColor: Int,
        radiusPx: Float = 28f,
        badgeLabel: String? = null,
        badgeTextColor: Int = textColor
    ) {
        drawCircle(
            color = backdropColor,
            radius = radiusPx,
            center = center
        )
        if (!badgeLabel.isNullOrBlank()) {
            drawCircle(
                color = accentColor.copy(alpha = 0.85f),
                radius = radiusPx + 6f,
                center = center,
                style = Stroke(
                    width = 2f,
                    pathEffect = badgeDashEffect
                )
            )
        }
        drawCircle(
            color = accentColor,
            radius = radiusPx,
            center = center,
            style = Stroke(width = if (selected) 4f else 2.5f)
        )
        drawLine(accentColor.copy(alpha = 0.7f), Offset(center.x - radiusPx * 0.65f, center.y), Offset(center.x + radiusPx * 0.65f, center.y), 1.5f)
        drawLine(accentColor.copy(alpha = 0.7f), Offset(center.x, center.y - radiusPx * 0.65f), Offset(center.x, center.y + radiusPx * 0.65f), 1.5f)
        drawCircle(Color.White, radius = 3f, center = center)

        labelPaint.color = textColor
        val textY = center.y - radiusPx - 10f
        badgeRect.set(center.x - 32f, textY - 26f, center.x + 32f, textY + 8f)
        drawContext.canvas.nativeCanvas.drawRoundRect(badgeRect, 10f, 10f, bgPaint)
        drawContext.canvas.nativeCanvas.drawText(numberText, center.x, textY - 2f, labelPaint)

        if (!badgeLabel.isNullOrBlank()) {
            val prevSize = labelPaint.textSize
            labelPaint.textSize = 21f
            labelPaint.color = badgeTextColor
            val badgeTop = center.y + radiusPx + 10f
            badgeRect.set(center.x - 68f, badgeTop, center.x + 68f, badgeTop + 28f)
            drawContext.canvas.nativeCanvas.drawRoundRect(badgeRect, 9f, 9f, bgPaint)
            drawContext.canvas.nativeCanvas.drawText(badgeLabel, center.x, badgeTop + 21f, labelPaint)
            labelPaint.textSize = prevSize
        }
    }

    private fun DrawScope.drawDirectionalArrow(tip: Offset, angleRad: Float, color: Color) {
        val wing = 16f
        val leftX = tip.x - wing * cos(angleRad - 0.55f)
        val leftY = tip.y - wing * sin(angleRad - 0.55f)
        val rightX = tip.x - wing * cos(angleRad + 0.55f)
        val rightY = tip.y - wing * sin(angleRad + 0.55f)
        drawLine(color, Offset(leftX, leftY), tip, strokeWidth = 4f)
        drawLine(color, Offset(rightX, rightY), tip, strokeWidth = 4f)
    }

    private fun DrawScope.drawDelayBadge(
        center: Offset,
        text: String,
        labelPaint: Paint,
        bgPaint: Paint,
        badgeRect: RectF,
        textColor: Int
    ) {
        labelPaint.color = textColor
        badgeRect.set(center.x - 52f, center.y - 20f, center.x + 52f, center.y + 14f)
        drawContext.canvas.nativeCanvas.drawRoundRect(badgeRect, 12f, 12f, bgPaint)
        drawContext.canvas.nativeCanvas.drawText(text, center.x, center.y + 5f, labelPaint)
    }
}

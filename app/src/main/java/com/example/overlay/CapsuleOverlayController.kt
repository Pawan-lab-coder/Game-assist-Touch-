package com.example.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.window.EdgeDockSide
import com.example.core.window.WindowMetricsHelper
import com.example.data.PresetWithDetails
import com.example.engine.ActiveEngineType
import com.example.engine.EngineRuntimeState
import com.example.engine.SystemControlManager
import com.example.ui.theme.GameAssistTouchTheme
import com.example.ui.theme.MonoTypography
import kotlin.math.abs
import kotlin.math.roundToInt

// [BLOCK: CAPSULE_MINI_BAR]
/**
 * Manages the floating Capsule Mini-Bar overlay window:
 * - Collapsed state: unobtrusive Material 3 pill with Master Power Toggle, zero-jump Drag Handle
 *   (long-press expands dock), Quick Edit Mode toggle, and Visual Canvas / Recorder toggle.
 * - Edge-minimized state: when Auto-Minimize is enabled, smoothly animates & snaps to the closest
 *   left/right screen edge as a slim M3 tab after dragging ends.
 * - Expanded Quick-Panel (Long-Press or Dock button): horizontal Preset Switcher (+ New / Delete),
 *   Edge-Snap toggle, Spawn Trigger shortcut, and real-time continuous Brightness & Volume strips.
 */
class CapsuleOverlayController(
    private val context: Context,
    private val windowManager: WindowManager,
    private val systemControlManager: SystemControlManager,
    private val onToggleMasterPower: (Boolean) -> Unit,
    private val onToggleEditMode: () -> Unit,
    private val onToggleCanvasRecorder: () -> Unit,
    private val onToggleAutoMinimizeToEdge: (Boolean) -> Unit,
    private val onSelectPreset: (Long) -> Unit,
    private val onCreatePresetQuick: () -> Unit,
    private val onDeleteActivePreset: (Long) -> Unit,
    private val onSpawnTrigger: () -> Unit,
    private val onSavePosition: (Int, Int) -> Unit,
    private val onReleaseAllTouches: () -> Unit,
    private val onCloseService: () -> Unit
) {
    private val layoutUpdater = FrameCoalescedLayoutUpdater(windowManager)

    private var composeView: ComposeView? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var presetsState by mutableStateOf<List<PresetWithDetails>>(emptyList())
    private var activePresetState by mutableStateOf<PresetWithDetails?>(null)
    private var engineState by mutableStateOf(EngineRuntimeState())
    private var isEditModeState by mutableStateOf(false)
    private var isCanvasVisibleState by mutableStateOf(false)
    private var isExpandedState by mutableStateOf(false)
    private var edgeDockSideState by mutableStateOf(EdgeDockSide.NONE)
    private var edgeSnapAnimator: ValueAnimator? = null
    private var brightnessPercentState by mutableIntStateOf(systemControlManager.getBrightnessPercent())
    private var volumePercentState by mutableIntStateOf(systemControlManager.getMediaVolumePercent())
    private var hasWriteSettingsState by mutableStateOf(systemControlManager.canWriteSystemSettings())
    private var themeEpochState by mutableIntStateOf(0)

    fun show(initialX: Int, initialY: Int) {
        if (composeView != null) return
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val estimatedW = WindowMetricsHelper.dpToPx(context, 180f)
        val estimatedH = WindowMetricsHelper.dpToPx(context, 52f)
        val (clampedX, clampedY) = WindowMetricsHelper.clampPosition(
            initialX,
            initialY,
            estimatedW,
            estimatedH,
            metrics,
            marginPx = WindowMetricsHelper.dpToPx(context, 8f)
        )

        val params = OverlayWindowFactory.createNonFocusableParams(
            x = clampedX,
            y = clampedY,
            touchable = true
        )
        layoutParams = params

        val owner = OverlayLifecycleOwner().apply { performRestore(null) }
        lifecycleOwner = owner

        val view = ComposeView(context).apply {
            owner.attachToView(this)
            setContent {
                GameAssistTouchTheme(themeEpoch = themeEpochState) {
                    CapsuleOverlayContent()
                }
            }
        }
        composeView = view
        windowManager.addView(view, params)
        owner.onStart()
    }

    fun updateState(
        presets: List<PresetWithDetails>,
        activePreset: PresetWithDetails?,
        editMode: Boolean,
        canvasVisible: Boolean,
        runtimeEngineState: EngineRuntimeState = engineState
    ) {
        if (presetsState != presets) presetsState = presets
        if (activePresetState != activePreset) activePresetState = activePreset
        if (isEditModeState != editMode) isEditModeState = editMode
        if (isCanvasVisibleState != canvasVisible) isCanvasVisibleState = canvasVisible
        if (engineState != runtimeEngineState) engineState = runtimeEngineState
        val autoMinimize = activePreset?.preset?.autoMinimizeToEdge ?: true
        if ((!autoMinimize || editMode || canvasVisible) && edgeDockSideState != EdgeDockSide.NONE) {
            undockFromEdge(expandDock = false)
        }
        // Only poll system brightness/volume IPC when the Quick Dock is actually visible
        if (isExpandedState) {
            brightnessPercentState = systemControlManager.getBrightnessPercent()
            volumePercentState = systemControlManager.getMediaVolumePercent()
            hasWriteSettingsState = systemControlManager.canWriteSystemSettings()
        }
    }

    fun updateEngineState(runtimeEngineState: EngineRuntimeState) {
        if (engineState.activeEngine != runtimeEngineState.activeEngine ||
            engineState.activePointerIds != runtimeEngineState.activePointerIds ||
            engineState.loopGuardTrips != runtimeEngineState.loopGuardTrips ||
            engineState.watchdogTrips != runtimeEngineState.watchdogTrips ||
            engineState.activeLoopsCount != runtimeEngineState.activeLoopsCount
        ) {
            engineState = runtimeEngineState
        }
    }

    fun onConfigurationChanged(newConfig: Configuration) {
        OverlayWindowFactory.dispatchConfigChangeSafe(composeView, newConfig)
        themeEpochState++
        clampToScreenBounds()
    }

    fun clampToScreenBounds() {
        val view = composeView ?: return
        val params = layoutParams ?: return
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        if (edgeDockSideState != EdgeDockSide.NONE && !isExpandedState) {
            val tabW = WindowMetricsHelper.dpToPx(context, 28f)
            val tabH = WindowMetricsHelper.dpToPx(context, 60f)
            val snapX = if (edgeDockSideState == EdgeDockSide.RIGHT) {
                (metrics.widthPx - tabW).coerceAtLeast(0)
            } else {
                0
            }
            val (_, ny) = WindowMetricsHelper.clampPosition(
                snapX,
                params.y,
                tabW,
                tabH,
                metrics,
                marginPx = WindowMetricsHelper.dpToPx(context, 8f)
            )
            params.x = snapX
            params.y = ny
            layoutUpdater.scheduleUpdate(view, params, forceImmediate = true)
            return
        }

        val w = view.width.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 220f)
        val h = view.height.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 52f)
        val (nx, ny) = WindowMetricsHelper.clampPosition(
            params.x,
            params.y,
            w,
            h,
            metrics,
            marginPx = WindowMetricsHelper.dpToPx(context, 8f)
        )
        params.x = nx
        params.y = ny
        layoutUpdater.scheduleUpdate(view, params)
    }

    fun dismiss() {
        edgeSnapAnimator?.cancel()
        edgeSnapAnimator = null
        edgeDockSideState = EdgeDockSide.NONE
        layoutUpdater.cancelAll()
        layoutUpdater.clearView(composeView)
        OverlayWindowFactory.removeViewSafe(windowManager, composeView)
        composeView = null
        lifecycleOwner?.onDestroy()
        lifecycleOwner = null
        layoutParams = null
    }

    private fun undockFromEdge(expandDock: Boolean) {
        val prevSide = edgeDockSideState
        edgeSnapAnimator?.cancel()
        edgeSnapAnimator = null
        edgeDockSideState = EdgeDockSide.NONE
        if (expandDock) {
            isExpandedState = true
        }

        val view = composeView ?: return
        val params = layoutParams ?: return
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val estFullW = WindowMetricsHelper.dpToPx(context, if (expandDock) 300f else 220f)
        val estH = WindowMetricsHelper.dpToPx(context, 56f)
        val marginPx = WindowMetricsHelper.dpToPx(context, 8f)
        val targetX = when (prevSide) {
            EdgeDockSide.RIGHT -> (metrics.widthPx - estFullW - marginPx).coerceAtLeast(marginPx)
            EdgeDockSide.LEFT -> marginPx
            EdgeDockSide.NONE -> params.x
        }
        val (nx, ny) = WindowMetricsHelper.clampPosition(targetX, params.y, estFullW, estH, metrics, marginPx)
        params.x = nx
        params.y = ny
        layoutUpdater.scheduleUpdate(view, params, forceImmediate = true)
    }

    private fun snapToClosestEdgeIfEligible() {
        val autoMinimize = activePresetState?.preset?.autoMinimizeToEdge ?: true
        val view = composeView ?: return
        val params = layoutParams ?: return
        if (!autoMinimize || isExpandedState || isEditModeState || isCanvasVisibleState) {
            onSavePosition(params.x, params.y)
            return
        }

        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val currentW = view.width.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 210f)
        val currentH = view.height.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 52f)
        val dockedTabW = WindowMetricsHelper.dpToPx(context, 28f)
        val verticalMargin = WindowMetricsHelper.dpToPx(context, 8f)

        val snap = WindowMetricsHelper.computeEdgeSnapTarget(
            currentX = params.x,
            currentY = params.y,
            currentWidthPx = currentW,
            dockedTabWidthPx = dockedTabW,
            overlayHeightPx = currentH,
            metrics = metrics,
            verticalMarginPx = verticalMargin
        )

        val startX = params.x
        params.y = snap.targetY
        edgeSnapAnimator?.cancel()

        if (abs(snap.targetX - startX) <= 2) {
            params.x = snap.targetX
            edgeDockSideState = snap.side
            layoutUpdater.scheduleUpdate(view, params, forceImmediate = true)
            onSavePosition(snap.targetX, snap.targetY)
            return
        }

        val animator = ValueAnimator.ofInt(startX, snap.targetX).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val animatedX = anim.animatedValue as Int
                val activeView = composeView ?: return@addUpdateListener
                val activeParams = layoutParams ?: return@addUpdateListener
                if (!activeView.isAttachedToWindow) {
                    cancel()
                    return@addUpdateListener
                }
                activeParams.x = animatedX
                layoutUpdater.scheduleUpdate(activeView, activeParams)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    val activeView = composeView ?: return
                    val activeParams = layoutParams ?: return
                    activeParams.x = snap.targetX
                    activeParams.y = snap.targetY
                    edgeDockSideState = snap.side
                    layoutUpdater.scheduleUpdate(activeView, activeParams, forceImmediate = true)
                    onSavePosition(snap.targetX, snap.targetY)
                }
            })
        }
        edgeSnapAnimator = animator
        animator.start()
    }

    private fun moveToExact(targetX: Int, targetY: Int) {
        val view = composeView ?: return
        val params = layoutParams ?: return
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val w = view.width.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 180f)
        val h = view.height.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 52f)
        val (nx, ny) = WindowMetricsHelper.clampPosition(
            targetX,
            targetY,
            w,
            h,
            metrics,
            marginPx = WindowMetricsHelper.dpToPx(context, 4f)
        )
        if (abs(params.x - nx) < 1 && abs(params.y - ny) < 1) return
        params.x = nx
        params.y = ny
        layoutUpdater.scheduleUpdate(view, params)
    }

    @SuppressLint("ClickableViewAccessibility")
    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    private fun CapsuleOverlayContent() {
        val masterEnabled = activePresetState?.preset?.masterEnabled ?: true
        val autoMinimize = activePresetState?.preset?.autoMinimizeToEdge ?: true
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val dockMaxWidth = (metrics.widthDp * 0.90f).coerceIn(270f, 460f).dp
        val touchSlop = remember { ViewConfiguration.get(context).scaledTouchSlop }
        val mainHandler = remember { Handler(Looper.getMainLooper()) }
        val colors = MaterialTheme.colorScheme

        var dragOffsetX by remember { mutableFloatStateOf(0f) }
        var dragOffsetY by remember { mutableFloatStateOf(0f) }
        var downRawX by remember { mutableFloatStateOf(0f) }
        var downRawY by remember { mutableFloatStateOf(0f) }
        var isDragging by remember { mutableStateOf(false) }
        var longPressTriggered by remember { mutableStateOf(false) }

        val longPressRunnable = remember {
            Runnable {
                if (!isDragging) {
                    longPressTriggered = true
                    brightnessPercentState = systemControlManager.getBrightnessPercent()
                    volumePercentState = systemControlManager.getMediaVolumePercent()
                    hasWriteSettingsState = systemControlManager.canWriteSystemSettings()
                    if (edgeDockSideState != EdgeDockSide.NONE) {
                        undockFromEdge(expandDock = true)
                    } else {
                        isExpandedState = !isExpandedState
                        clampToScreenBounds()
                    }
                }
            }
        }

        // Edge-Minimized M3 Tab (when docked to LEFT or RIGHT screen edge)
        if (edgeDockSideState != EdgeDockSide.NONE && !isExpandedState) {
            val isLeftEdge = edgeDockSideState == EdgeDockSide.LEFT
            val tabShape = if (isLeftEdge) {
                RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp)
            } else {
                RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp)
            }
            val statusColor = if (masterEnabled) colors.tertiary else colors.error

            Surface(
                modifier = Modifier
                    .width(28.dp)
                    .height(60.dp)
                    .pointerInteropFilter { event ->
                        val params = layoutParams ?: return@pointerInteropFilter false
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                edgeSnapAnimator?.cancel()
                                downRawX = event.rawX
                                downRawY = event.rawY
                                dragOffsetX = event.rawX - params.x
                                dragOffsetY = event.rawY - params.y
                                isDragging = false
                                longPressTriggered = false
                                mainHandler.postDelayed(longPressRunnable, 360L)
                                true
                            }
                            MotionEvent.ACTION_MOVE -> {
                                if (!isDragging && (abs(event.rawX - downRawX) > touchSlop || abs(event.rawY - downRawY) > touchSlop)) {
                                    isDragging = true
                                    mainHandler.removeCallbacks(longPressRunnable)
                                    if (edgeDockSideState != EdgeDockSide.NONE) {
                                        undockFromEdge(expandDock = false)
                                        dragOffsetX = event.rawX - params.x
                                        dragOffsetY = event.rawY - params.y
                                    }
                                }
                                if (isDragging) {
                                    moveToExact(
                                        (event.rawX - dragOffsetX).roundToInt(),
                                        (event.rawY - dragOffsetY).roundToInt()
                                    )
                                }
                                true
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                mainHandler.removeCallbacks(longPressRunnable)
                                if (isDragging) {
                                    snapToClosestEdgeIfEligible()
                                } else if (!longPressTriggered) {
                                    undockFromEdge(expandDock = false)
                                }
                                isDragging = false
                                true
                            }
                            else -> false
                        }
                    },
                shape = tabShape,
                color = colors.surfaceContainerHigh.copy(alpha = 0.94f),
                tonalElevation = 0.dp,
                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.7f))
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Icon(
                        imageVector = if (isLeftEdge) {
                            Icons.AutoMirrored.Filled.KeyboardArrowRight
                        } else {
                            Icons.AutoMirrored.Filled.KeyboardArrowLeft
                        },
                        contentDescription = "Expand minimized capsule from screen edge",
                        tint = colors.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Box(
                        modifier = Modifier
                            .width(12.dp)
                            .height(2.dp)
                            .background(colors.primary.copy(alpha = 0.65f))
                    )
                }
            }
            return
        }

        Column(
            modifier = Modifier.padding(4.dp),
            horizontalAlignment = Alignment.Start
        ) {
            // Collapsed Pill Capsule
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = colors.surfaceContainerHigh.copy(alpha = 0.94f),
                tonalElevation = 0.dp,
                border = BorderStroke(
                    1.dp,
                    if (masterEnabled) colors.primary.copy(alpha = 0.65f) else colors.outlineVariant
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // Drag Handle + Long-Press Expand Trigger (Zero-Jump Offset Dragging + Auto Edge Snap)
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(
                                if (isExpandedState) colors.primaryContainer else colors.surfaceContainerLow
                            )
                            .pointerInteropFilter { event ->
                                val params = layoutParams ?: return@pointerInteropFilter false
                                when (event.actionMasked) {
                                    MotionEvent.ACTION_DOWN -> {
                                        edgeSnapAnimator?.cancel()
                                        downRawX = event.rawX
                                        downRawY = event.rawY
                                        dragOffsetX = event.rawX - params.x
                                        dragOffsetY = event.rawY - params.y
                                        isDragging = false
                                        longPressTriggered = false
                                        mainHandler.postDelayed(longPressRunnable, 360L)
                                        true
                                    }
                                    MotionEvent.ACTION_MOVE -> {
                                        if (!isDragging && (abs(event.rawX - downRawX) > touchSlop || abs(event.rawY - downRawY) > touchSlop)) {
                                            isDragging = true
                                            mainHandler.removeCallbacks(longPressRunnable)
                                        }
                                        if (isDragging) {
                                            moveToExact(
                                                (event.rawX - dragOffsetX).roundToInt(),
                                                (event.rawY - dragOffsetY).roundToInt()
                                            )
                                        }
                                        true
                                    }
                                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                        mainHandler.removeCallbacks(longPressRunnable)
                                        if (isDragging) {
                                            snapToClosestEdgeIfEligible()
                                        } else if (!longPressTriggered) {
                                            isExpandedState = !isExpandedState
                                        }
                                        isDragging = false
                                        true
                                    }
                                    else -> false
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.DragIndicator,
                            contentDescription = "Drag capsule or long-press to expand quick panel",
                            tint = if (isExpandedState) colors.onPrimaryContainer else colors.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    // Master Power Toggle
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(
                                if (masterEnabled) colors.tertiaryContainer else colors.errorContainer
                            )
                            .border(
                                1.dp,
                                if (masterEnabled) colors.tertiary else colors.error,
                                CircleShape
                            )
                            .clickable { onToggleMasterPower(!masterEnabled) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.PowerSettingsNew,
                            contentDescription = if (masterEnabled) "Disable active triggers" else "Enable active triggers",
                            tint = if (masterEnabled) colors.onTertiaryContainer else colors.onErrorContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    // Quick Edit Mode Button
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(if (isEditModeState) colors.primaryContainer else colors.surfaceContainerLow)
                            .border(
                                1.dp,
                                if (isEditModeState) colors.primary else colors.outlineVariant,
                                CircleShape
                            )
                            .clickable { onToggleEditMode() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "Toggle visual overlay edit mode",
                            tint = if (isEditModeState) colors.onPrimaryContainer else colors.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    // Visual Canvas & Gesture Recorder Toggle
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(if (isCanvasVisibleState) colors.secondaryContainer else colors.surfaceContainerLow)
                            .border(
                                1.dp,
                                if (isCanvasVisibleState) colors.secondary else colors.outlineVariant,
                                CircleShape
                            )
                            .clickable { onToggleCanvasRecorder() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.TouchApp,
                            contentDescription = "Toggle on-screen touch canvas and recorder",
                            tint = if (isCanvasVisibleState) colors.onSecondaryContainer else colors.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    // Expand Dock Hint
                    IconButton(
                        onClick = { isExpandedState = !isExpandedState },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "Expand quick dock",
                            tint = if (isExpandedState) colors.primary else colors.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            // Expanded Quick-Panel Dock
            AnimatedVisibility(
                visible = isExpandedState,
                enter = fadeIn() + expandHorizontally(),
                exit = fadeOut() + shrinkHorizontally()
            ) {
                Surface(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .widthIn(min = 270.dp, max = dockMaxWidth),
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainerHigh.copy(alpha = 0.96f),
                    tonalElevation = 0.dp,
                    border = BorderStroke(1.dp, colors.outlineVariant)
                ) {
                    val backendBadge by remember {
                        derivedStateOf {
                            when (engineState.activeEngine) {
                                ActiveEngineType.SHIZUKU_BINDER -> "Shizuku"
                                ActiveEngineType.ACCESSIBILITY_GESTURE -> "Accessibility"
                                ActiveEngineType.UNAVAILABLE -> "Standby"
                            }
                        }
                    }
                    val activePointersCount by remember {
                        derivedStateOf { engineState.activePointerIds.size }
                    }
                    val totalTrips by remember {
                        derivedStateOf { engineState.loopGuardTrips + engineState.watchdogTrips }
                    }
                    val hasResolutionMismatch = activePresetState?.preset?.hasResolutionMismatch(
                        metrics.widthPx,
                        metrics.heightPx
                    ) == true

                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Quick Dock",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                // Auto-Minimize to Screen Edge Toggle
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (autoMinimize) colors.tertiaryContainer else colors.surfaceContainerLow)
                                        .border(
                                            1.dp,
                                            if (autoMinimize) colors.tertiary else colors.outlineVariant,
                                            RoundedCornerShape(8.dp)
                                        )
                                        .clickable { onToggleAutoMinimizeToEdge(!autoMinimize) }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = if (autoMinimize) "Edge On" else "Edge Off",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (autoMinimize) colors.onTertiaryContainer else colors.onSurfaceVariant,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }

                                // Spawn Trigger directly from Capsule Dock
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colors.primaryContainer)
                                        .border(1.dp, colors.primary, RoundedCornerShape(8.dp))
                                        .clickable { onSpawnTrigger() }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AddCircleOutline,
                                        contentDescription = "Spawn floating trigger",
                                        tint = colors.onPrimaryContainer,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = "Trigger",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.onPrimaryContainer,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }

                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Stop floating overlay service",
                                    tint = colors.onSurfaceVariant,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clickable { onCloseService() }
                                )
                            }
                        }

                        // Quick Diagnostics Pill + 1-Tap Release All Touches Panic Button
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.surfaceContainerLow)
                                .border(
                                    1.dp,
                                    if (activePointersCount > 0 || totalTrips > 0) colors.error.copy(alpha = 0.65f) else colors.outlineVariant,
                                    RoundedCornerShape(10.dp)
                                )
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                                Text(
                                    text = "$backendBadge • $activePointersCount held" + if (totalTrips > 0) " • ${totalTrips} guard" else "",
                                    style = MonoTypography.readoutSmall,
                                    color = when {
                                        engineState.activeEngine == ActiveEngineType.UNAVAILABLE -> colors.error
                                        activePointersCount > 0 -> colors.tertiary
                                        else -> colors.primary
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (hasResolutionMismatch) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Warning,
                                            contentDescription = "Display resolution mismatch",
                                            tint = colors.secondary,
                                            modifier = Modifier.size(11.dp)
                                        )
                                        Text(
                                            text = "Display resized vs saved preset",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.secondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (activePointersCount > 0) colors.error else colors.errorContainer)
                                    .border(1.dp, colors.error, RoundedCornerShape(8.dp))
                                    .clickable { onReleaseAllTouches() }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Release All",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (activePointersCount > 0) colors.onError else colors.onErrorContainer,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        }

                        // Horizontal Preset Switcher + Quick Create/Delete
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            items(presetsState, key = { it.preset.id }) { item ->
                                val selected = item.preset.id == activePresetState?.preset?.id
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) colors.primaryContainer else colors.surfaceContainerLow)
                                        .border(
                                            1.dp,
                                            if (selected) colors.primary else colors.outlineVariant,
                                            RoundedCornerShape(8.dp)
                                        )
                                        .clickable { onSelectPreset(item.preset.id) }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = item.preset.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (selected && presetsState.size > 1) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = "Delete preset",
                                            tint = colors.error,
                                            modifier = Modifier
                                                .size(14.dp)
                                                .clickable { onDeleteActivePreset(item.preset.id) }
                                        )
                                    }
                                }
                            }
                            item {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colors.tertiaryContainer)
                                        .border(1.dp, colors.tertiary, RoundedCornerShape(8.dp))
                                        .clickable { onCreatePresetQuick() }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = "Create new preset",
                                        tint = colors.onTertiaryContainer,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = "Preset",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.onTertiaryContainer,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }

                        // Continuous Brightness Swipe Strip
                        ContinuousSwipeStrip(
                            label = if (hasWriteSettingsState) "Brightness" else "Brightness (Grant WRITE_SETTINGS)",
                            percent = brightnessPercentState,
                            accentColor = colors.primary,
                            icon = {
                                Icon(
                                    imageVector = Icons.Default.Brightness6,
                                    contentDescription = "Screen brightness control",
                                    tint = colors.primary,
                                    modifier = Modifier.size(15.dp)
                                )
                            },
                            onPercentChange = { next ->
                                brightnessPercentState = next
                                systemControlManager.setBrightnessPercent(next)
                            }
                        )

                        // Continuous Media Volume Swipe Strip
                        ContinuousSwipeStrip(
                            label = "Media Volume",
                            percent = volumePercentState,
                            accentColor = colors.tertiary,
                            icon = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                    contentDescription = "Media volume control",
                                    tint = colors.tertiary,
                                    modifier = Modifier.size(15.dp)
                                )
                            },
                            onPercentChange = { next ->
                                volumePercentState = next
                                systemControlManager.setMediaVolumePercent(next)
                            }
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun ContinuousSwipeStrip(
        label: String,
        percent: Int,
        accentColor: Color,
        icon: @Composable () -> Unit,
        onPercentChange: (Int) -> Unit
    ) {
        val colors = MaterialTheme.colorScheme
        var stripWidthPx by remember { mutableIntStateOf(1) }
        var currentPercent by remember(percent) { mutableIntStateOf(percent) }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    icon()
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "${currentPercent}%",
                    style = MonoTypography.readoutMedium,
                    color = accentColor
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.surfaceContainerLow)
                    .border(1.dp, colors.outlineVariant, RoundedCornerShape(8.dp))
                    .pointerInput(Unit) {
                        stripWidthPx = size.width.coerceAtLeast(1)
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                val ratio = (offset.x / stripWidthPx.toFloat()).coerceIn(0f, 1f)
                                val next = (ratio * 100f).roundToInt()
                                if (next != currentPercent) {
                                    currentPercent = next
                                    onPercentChange(next)
                                }
                            },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                val ratio = (change.position.x / stripWidthPx.toFloat()).coerceIn(0f, 1f)
                                val next = (ratio * 100f).roundToInt()
                                if (next != currentPercent) {
                                    currentPercent = next
                                    onPercentChange(next)
                                }
                            }
                        )
                    }
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(fraction = (currentPercent / 100f).coerceIn(0.02f, 1f))
                        .background(accentColor.copy(alpha = 0.28f))
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 8.dp)
                ) {
                    Text(
                        text = "Swipe to adjust",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant
                    )
                }
            }
        }
    }
}

package com.example.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.window.WindowMetricsHelper
import com.example.data.DispatchEnginePreference
import com.example.data.GestureAction
import com.example.data.GestureActionCodec
import com.example.data.GestureActionType
import com.example.data.OverlayTriggerEntity
import com.example.data.PresetWithDetails
import com.example.data.ReleaseMode
import com.example.data.SimulationWithSteps
import com.example.data.TouchPolicy
import com.example.data.TriggerSource
import com.example.data.VolumeKeyBinding
import com.example.engine.DispatchBackendTag
import com.example.engine.DualTouchEngine
import com.example.engine.InputDispatchRouter
import com.example.engine.TouchAssistAccessibilityService
import com.example.engine.TouchModeContract
import com.example.engine.TriggerDispatchBadge
import com.example.ui.theme.GameAssistOverlayTheme
import com.example.ui.theme.HolographicOverlayColorScheme
import com.example.ui.theme.MonoTypography
import com.example.ui.theme.OverlayDragHandleHeader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

// [BLOCK: OVERLAY_TRIGGER_ENGINE]
/**
 * GG Game Space (`BaseFloatingWindow` / `FloatingWindowManager`) style trigger controller:
 * - Active floating trigger buttons use lightweight native Android [FloatingTriggerView]
 *   (FrameLayout + GradientDrawable + direct `onTouchEvent`) for ZERO Compose recomposition lag
 *   and exact multi-touch `pointerId` dispatch with true screen coordinates (`getRawX(idx)`).
 * - Enforces Android 12+ `WindowManager.LayoutParams.alpha <= 0.78f` on PASS_THROUGH play-mode
 *   windows so the OS never treats the button as an obscuring overlay.
 * - Uses Compose ONLY for the Edit Mode customization popover.
 */
class TriggerOverlayController(
    private val context: Context,
    private val windowManager: WindowManager,
    private val dualTouchEngine: DualTouchEngine,
    private val inputDispatchRouter: InputDispatchRouter,
    private val serviceScope: CoroutineScope,
    private val onUpdateTrigger: (OverlayTriggerEntity) -> Unit,
    private val onDeleteTrigger: (Long) -> Unit,
    private val onCreateQuickSimulation: () -> Unit
) {
    private data class TriggerWindowSlot(
        @Volatile var trigger: OverlayTriggerEntity,
        val view: FloatingTriggerView,
        val params: WindowManager.LayoutParams
    )

    private val layoutUpdater = FrameCoalescedLayoutUpdater(windowManager)
    private val slots = mutableMapOf<Long, TriggerWindowSlot>()
    private val volumePressedStates = mutableStateMapOf<Long, Boolean>()
    private val volumeArmedStates = mutableStateMapOf<Long, Boolean>()

    private var currentPresetState by mutableStateOf<PresetWithDetails?>(null)
    private var editModeState by mutableStateOf(false)
    private var themeEpochState by mutableIntStateOf(0)

    private var popoverView: ComposeView? = null
    private var popoverOwner: OverlayLifecycleOwner? = null
    private var popoverParams: WindowManager.LayoutParams? = null
    private var editingTriggerState by mutableStateOf<OverlayTriggerEntity?>(null)
    private var availableSimulationsState by mutableStateOf<List<SimulationWithSteps>>(emptyList())

    private val mainHandler = Handler(Looper.getMainLooper())
    private var routerBadgeJob: Job? = null

    init {
        routerBadgeJob = serviceScope.launch {
            inputDispatchRouter.routerState.collect { snapshot ->
                mainHandler.post {
                    slots.values.forEach { slot ->
                        val badge = snapshot.badgesByTriggerId[slot.trigger.stableTriggerId]
                        slot.view.updateVisual(
                            trigger = slot.trigger,
                            isEditMode = editModeState,
                            isSelected = editModeState && editingTriggerState?.id == slot.trigger.id,
                            badge = badge,
                            volPressed = volumePressedStates[slot.trigger.id] == true,
                            volArmed = volumeArmedStates[slot.trigger.id] == true
                        )
                    }
                }
            }
        }
    }

    fun setVolumeVisualState(triggerId: Long, pressed: Boolean, armed: Boolean) {
        mainHandler.post {
            volumePressedStates[triggerId] = pressed
            volumeArmedStates[triggerId] = armed
            slots[triggerId]?.let { slot ->
                slot.view.updateVisual(
                    trigger = slot.trigger,
                    isEditMode = editModeState,
                    isSelected = editModeState && editingTriggerState?.id == slot.trigger.id,
                    badge = inputDispatchRouter.routerState.value.badgesByTriggerId[slot.trigger.stableTriggerId],
                    volPressed = pressed,
                    volArmed = armed
                )
            }
        }
    }

    private fun computeWindowAlpha(trigger: OverlayTriggerEntity, isEditMode: Boolean): Float {
        if (isEditMode) return 0.96f
        val requested = trigger.alpha.coerceIn(0.15f, 1f)
        // Android 12+ blocks pass-through touches when WindowManager.LayoutParams.alpha > 0.8f
        return if (trigger.touchPolicy == TouchPolicy.PASS_THROUGH) {
            minOf(requested, ANDROID_12_MAX_SAFE_ALPHA)
        } else {
            requested
        }
    }

    fun syncPreset(preset: PresetWithDetails?, isEditMode: Boolean) {
        currentPresetState = preset
        editModeState = isEditMode
        availableSimulationsState = preset?.simulations ?: emptyList()

        val masterEnabled = preset?.preset?.masterEnabled ?: false
        val desiredTriggers = if (preset != null && (masterEnabled || isEditMode)) {
            preset.triggers.filter { it.isEnabled || isEditMode }
        } else {
            emptyList()
        }

        val desiredIds = desiredTriggers.map { it.id }.toSet()
        val toRemove = slots.keys.filter { it !in desiredIds }
        toRemove.forEach { removeSlot(it) }

        val badgeMap = inputDispatchRouter.routerState.value.badgesByTriggerId

        desiredTriggers.forEach { trigger ->
            val existing = slots[trigger.id]
            if (existing == null) {
                createSlot(trigger)
            } else {
                existing.trigger = trigger
                existing.view.bindTrigger(trigger)
                val sizePx = WindowMetricsHelper.dpToPx(context, trigger.sizeDp.coerceIn(28f, 96f))
                val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
                val (cx, cy) = WindowMetricsHelper.clampPosition(trigger.xPos, trigger.yPos, sizePx, sizePx, metrics)
                val shouldBeTouchable = isEditMode || trigger.supportsTouchInput
                val nextFlags = if (shouldBeTouchable) {
                    existing.params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                } else {
                    existing.params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                }
                val nextAlpha = computeWindowAlpha(trigger, isEditMode)
                val flagsChanged = nextFlags != existing.params.flags
                val alphaChanged = abs(existing.params.alpha - nextAlpha) > 0.01f
                val geometryChanged = existing.params.x != cx ||
                    existing.params.y != cy ||
                    existing.params.width != sizePx ||
                    existing.params.height != sizePx
                if (flagsChanged || alphaChanged || geometryChanged) {
                    existing.params.x = cx
                    existing.params.y = cy
                    existing.params.width = sizePx
                    existing.params.height = sizePx
                    existing.params.flags = nextFlags
                    existing.params.alpha = nextAlpha
                    layoutUpdater.scheduleUpdate(existing.view, existing.params, forceImmediate = flagsChanged || alphaChanged)
                }
                existing.view.updateVisual(
                    trigger = trigger,
                    isEditMode = isEditMode,
                    isSelected = isEditMode && editingTriggerState?.id == trigger.id,
                    badge = badgeMap[trigger.stableTriggerId],
                    volPressed = volumePressedStates[trigger.id] == true,
                    volArmed = volumeArmedStates[trigger.id] == true
                )
            }
        }

        editingTriggerState?.let { editing ->
            val updated = desiredTriggers.firstOrNull { it.id == editing.id }
            if (updated == null || !isEditMode) {
                dismissPopover()
            } else {
                editingTriggerState = updated
            }
        }
    }

    fun onConfigurationChanged(newConfig: Configuration) {
        OverlayWindowFactory.dispatchConfigChangeSafe(popoverView, newConfig)
        themeEpochState++
        clampAllToScreenBounds()
    }

    fun bringTriggersToFront() {
        slots.values.forEach { slot ->
            runCatching {
                if (slot.view.isAttachedToWindow) {
                    layoutUpdater.clearView(slot.view)
                    windowManager.removeViewImmediate(slot.view)
                    windowManager.addView(slot.view, slot.params)
                }
            }
        }
        popoverView?.let { pv ->
            popoverParams?.let { pp ->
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

    fun clampAllToScreenBounds() {
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        slots.values.forEach { slot ->
            val sizePx = WindowMetricsHelper.dpToPx(context, slot.trigger.sizeDp.coerceIn(28f, 96f))
            val (nx, ny) = WindowMetricsHelper.clampPosition(slot.params.x, slot.params.y, sizePx, sizePx, metrics)
            slot.params.x = nx
            slot.params.y = ny
            layoutUpdater.scheduleUpdate(slot.view, slot.params)
        }
        popoverView?.let { pv ->
            popoverParams?.let { pp ->
                val pw = pv.width.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 316f)
                val ph = pv.height.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 460f)
                val (nx, ny) = WindowMetricsHelper.clampPosition(pp.x, pp.y, pw, ph, metrics, 8)
                pp.x = nx
                pp.y = ny
                layoutUpdater.scheduleUpdate(pv, pp)
            }
        }
    }

    fun dismissAll() {
        routerBadgeJob?.cancel()
        routerBadgeJob = null
        slots.keys.toList().forEach { removeSlot(it) }
        dismissPopover()
        layoutUpdater.cancelAll()
    }

    private fun createSlot(trigger: OverlayTriggerEntity) {
        val sizePx = WindowMetricsHelper.dpToPx(context, trigger.sizeDp.coerceIn(28f, 96f))
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val (cx, cy) = WindowMetricsHelper.clampPosition(trigger.xPos, trigger.yPos, sizePx, sizePx, metrics)

        val params = OverlayWindowFactory.createNonFocusableParams(
            x = cx,
            y = cy,
            width = sizePx,
            height = sizePx,
            touchable = editModeState || trigger.supportsTouchInput,
            windowAlpha = computeWindowAlpha(trigger, editModeState)
        )
        val view = FloatingTriggerView(context, trigger)
        view.updateVisual(
            trigger = trigger,
            isEditMode = editModeState,
            isSelected = editModeState && editingTriggerState?.id == trigger.id,
            badge = inputDispatchRouter.routerState.value.badgesByTriggerId[trigger.stableTriggerId],
            volPressed = volumePressedStates[trigger.id] == true,
            volArmed = volumeArmedStates[trigger.id] == true
        )
        slots[trigger.id] = TriggerWindowSlot(trigger, view, params)
        windowManager.addView(view, params)
    }

    private fun removeSlot(triggerId: Long) {
        val slot = slots.remove(triggerId) ?: return
        volumePressedStates.remove(triggerId)
        volumeArmedStates.remove(triggerId)
        dualTouchEngine.stopJob("trigger_$triggerId")
        layoutUpdater.clearView(slot.view)
        OverlayWindowFactory.removeViewSafe(windowManager, slot.view)
    }

    private fun moveSlotToExact(triggerId: Long, targetX: Int, targetY: Int) {
        val slot = slots[triggerId] ?: return
        val sizePx = slot.params.width
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val (nx, ny) = WindowMetricsHelper.clampPosition(targetX, targetY, sizePx, sizePx, metrics)
        if (abs(slot.params.x - nx) < 1 && abs(slot.params.y - ny) < 1) return
        slot.params.x = nx
        slot.params.y = ny
        layoutUpdater.scheduleUpdate(slot.view, slot.params)
    }

    private fun movePopoverToExact(targetX: Int, targetY: Int) {
        val view = popoverView ?: return
        val params = popoverParams ?: return
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val pw = view.width.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 316f)
        val ph = view.height.takeIf { it > 0 } ?: WindowMetricsHelper.dpToPx(context, 460f)
        val (nx, ny) = WindowMetricsHelper.clampPosition(targetX, targetY, pw, ph, metrics, 8)
        if (abs(params.x - nx) < 1 && abs(params.y - ny) < 1) return
        params.x = nx
        params.y = ny
        layoutUpdater.scheduleUpdate(view, params)
    }

    /**
     * Exact screen-coordinate helper handling cutouts/status bars across API 24-36+.
     */
    private fun extractRawScreenCoords(event: MotionEvent, pointerIndex: Int): Pair<Float, Float> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            event.getRawX(pointerIndex) to event.getRawY(pointerIndex)
        } else {
            val offsetX = event.rawX - event.x
            val offsetY = event.rawY - event.y
            (event.getX(pointerIndex) + offsetX) to (event.getY(pointerIndex) + offsetY)
        }
    }

    /**
     * Native GG Game Space (`BaseFloatingWindow`) style trigger view.
     * Bypasses Compose touch dispatch entirely in Play Mode for zero-latency multi-touch gaming.
     */
    @SuppressLint("ViewConstructor")
    private inner class FloatingTriggerView(
        context: Context,
        private var currentTrigger: OverlayTriggerEntity
    ) : FrameLayout(context) {

        private val bgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
        }
        private val labelView = TextView(context).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        private val statusView = TextView(context).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private val activePointers = mutableSetOf<Int>()

        private var downRawX = 0f
        private var downRawY = 0f
        private var dragOffsetX = 0f
        private var dragOffsetY = 0f
        private var dragging = false

        init {
            background = bgDrawable
            val stack = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(labelView)
                addView(statusView)
            }
            addView(
                stack,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            )
            contentDescription = "Floating trigger ${currentTrigger.label}"
        }

        fun bindTrigger(trigger: OverlayTriggerEntity) {
            currentTrigger = trigger
            contentDescription = "Floating trigger ${trigger.label}"
        }

        fun updateVisual(
            trigger: OverlayTriggerEntity,
            isEditMode: Boolean,
            isSelected: Boolean,
            badge: TriggerDispatchBadge?,
            volPressed: Boolean,
            volArmed: Boolean
        ) {
            currentTrigger = trigger
            val scheme = HolographicOverlayColorScheme
            val isHeld = activePointers.isNotEmpty() || badge?.isHeld == true || volPressed
            val isReleaseArmed = badge?.releaseArmed == true || volArmed
            val isErr = badge?.backend == DispatchBackendTag.ERR
            val isShz = badge?.backend == DispatchBackendTag.SHZ

            val accent = when {
                isSelected -> scheme.secondary.toArgb()
                isErr -> scheme.error.toArgb()
                isHeld -> scheme.tertiary.toArgb()
                isReleaseArmed -> scheme.secondary.toArgb()
                trigger.touchPolicy == TouchPolicy.BLOCK_TOUCH -> scheme.secondary.toArgb()
                else -> scheme.primary.toArgb()
            }
            val fill = when {
                isHeld -> scheme.tertiaryContainer.copy(alpha = 0.88f).toArgb()
                isReleaseArmed -> scheme.secondaryContainer.copy(alpha = 0.86f).toArgb()
                else -> scheme.surfaceContainerHigh.copy(alpha = 0.86f).toArgb()
            }
            val strokeWidthPx = if (isEditMode || isHeld || isReleaseArmed) {
                WindowMetricsHelper.dpToPx(context, 2.2f)
            } else {
                WindowMetricsHelper.dpToPx(context, 1.5f)
            }

            bgDrawable.setColor(fill)
            bgDrawable.setStroke(strokeWidthPx, accent)

            labelView.text = trigger.label
            labelView.setTextColor(accent)

            val policyShort = trigger.touchPolicy.shortCode
            statusView.text = when {
                isEditMode && trigger.releaseMode != ReleaseMode.NONE -> "$policyShort•REL"
                isEditMode -> policyShort
                badge != null && badge.backend != DispatchBackendTag.IDLE -> badge.badgeText
                else -> policyShort
            }
            statusView.setTextColor(
                when {
                    isErr -> scheme.error.toArgb()
                    isShz -> scheme.tertiary.toArgb()
                    badge?.backend == DispatchBackendTag.A11Y -> scheme.primary.toArgb()
                    else -> scheme.onSurfaceVariant.toArgb()
                }
            )
            invalidate()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val slot = slots[currentTrigger.id] ?: return false
            val liveTrigger = slot.trigger
            val linkedSim = currentPresetState?.simulations?.firstOrNull {
                it.sequence.id == liveTrigger.linkedSimulationId
            }

            if (editModeState) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        dragOffsetX = event.rawX - slot.params.x
                        dragOffsetY = event.rawY - slot.params.y
                        dragging = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!dragging && (abs(event.rawX - downRawX) > touchSlop || abs(event.rawY - downRawY) > touchSlop)) {
                            dragging = true
                        }
                        if (dragging) {
                            val nextX = (event.rawX - dragOffsetX).roundToInt()
                            val nextY = (event.rawY - dragOffsetY).roundToInt()
                            moveSlotToExact(liveTrigger.id, nextX, nextY)
                            val updated = liveTrigger.copy(xPos = slot.params.x, yPos = slot.params.y)
                            slot.trigger = updated
                            currentTrigger = updated
                            if (editingTriggerState?.id == updated.id) {
                                editingTriggerState = updated
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (dragging) {
                            val updated = liveTrigger.copy(xPos = slot.params.x, yPos = slot.params.y)
                            slot.trigger = updated
                            currentTrigger = updated
                            onUpdateTrigger(updated)
                            if (editingTriggerState?.id == updated.id) {
                                editingTriggerState = updated
                            }
                        } else {
                            showPopover(liveTrigger)
                        }
                        dragging = false
                        return true
                    }
                }
                return false
            }

            if (!liveTrigger.supportsTouchInput) return false

            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            val hitRadius = minOf(w, h) / 2f
            val actionIdx = event.actionIndex
            val pointerId = event.getPointerId(actionIdx)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    val lx = event.getX(actionIdx)
                    val ly = event.getY(actionIdx)
                    // Pass corner touches cleanly outside the circular trigger ring
                    if (liveTrigger.touchPolicy == TouchPolicy.PASS_THROUGH &&
                        hypot(lx - w / 2f, ly - h / 2f) > hitRadius
                    ) {
                        return false
                    }
                    val (rawX, rawY) = extractRawScreenCoords(event, actionIdx)
                    activePointers.add(pointerId)
                    inputDispatchRouter.onTriggerPointerDown(
                        trigger = liveTrigger,
                        pointerId = pointerId,
                        rawX = rawX,
                        rawY = rawY,
                        linkedSim = linkedSim
                    )
                    updateVisual(
                        trigger = liveTrigger,
                        isEditMode = false,
                        isSelected = false,
                        badge = inputDispatchRouter.routerState.value.badgesByTriggerId[liveTrigger.stableTriggerId],
                        volPressed = volumePressedStates[liveTrigger.id] == true,
                        volArmed = volumeArmedStates[liveTrigger.id] == true
                    )
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    var handled = false
                    for (i in 0 until event.pointerCount) {
                        val pid = event.getPointerId(i)
                        if (activePointers.contains(pid)) {
                            val (rawX, rawY) = extractRawScreenCoords(event, i)
                            inputDispatchRouter.onTriggerPointerMove(liveTrigger, pid, rawX, rawY)
                            handled = true
                        }
                    }
                    return handled
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    if (activePointers.remove(pointerId)) {
                        val (rawX, rawY) = extractRawScreenCoords(event, actionIdx)
                        inputDispatchRouter.onTriggerPointerUp(
                            trigger = liveTrigger,
                            pointerId = pointerId,
                            rawX = rawX,
                            rawY = rawY,
                            linkedSim = linkedSim
                        )
                        updateVisual(
                            trigger = liveTrigger,
                            isEditMode = false,
                            isSelected = false,
                            badge = inputDispatchRouter.routerState.value.badgesByTriggerId[liveTrigger.stableTriggerId],
                            volPressed = volumePressedStates[liveTrigger.id] == true,
                            volArmed = volumeArmedStates[liveTrigger.id] == true
                        )
                        return true
                    }
                    return false
                }
                MotionEvent.ACTION_CANCEL -> {
                    val tracked = activePointers.toList()
                    activePointers.clear()
                    tracked.forEach { pid ->
                        val idx = event.findPointerIndex(pid)
                        val (rawX, rawY) = if (idx >= 0) {
                            extractRawScreenCoords(event, idx)
                        } else {
                            (slot.params.x + w / 2f) to (slot.params.y + h / 2f)
                        }
                        inputDispatchRouter.onTriggerPointerCancel(liveTrigger, pid, rawX, rawY)
                    }
                    updateVisual(
                        trigger = liveTrigger,
                        isEditMode = false,
                        isSelected = false,
                        badge = inputDispatchRouter.routerState.value.badgesByTriggerId[liveTrigger.stableTriggerId],
                        volPressed = volumePressedStates[liveTrigger.id] == true,
                        volArmed = volumeArmedStates[liveTrigger.id] == true
                    )
                    return true
                }
                else -> return false
            }
        }

        // Match Android accessibility requirement for custom views with onTouchEvent
        override fun performClick(): Boolean = super.performClick()
    }

    private fun showPopover(trigger: OverlayTriggerEntity) {
        editingTriggerState = trigger
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val popW = WindowMetricsHelper.dpToPx(context, 316f)
        val popH = WindowMetricsHelper.dpToPx(context, 460f)
        val triggerSizePx = WindowMetricsHelper.dpToPx(context, trigger.sizeDp)

        val preferredX = if (trigger.xPos + triggerSizePx + popW + 16 < metrics.widthPx) {
            trigger.xPos + triggerSizePx + 12
        } else {
            trigger.xPos - popW - 12
        }
        val preferredY = trigger.yPos - (popH / 4)
        val (cx, cy) = WindowMetricsHelper.clampPosition(preferredX, preferredY, popW, popH, metrics, 10)

        if (popoverView != null) {
            popoverParams?.let { pp ->
                pp.x = cx
                pp.y = cy
                layoutUpdater.scheduleUpdate(popoverView, pp, forceImmediate = true)
            }
            return
        }

        val params = OverlayWindowFactory.createNonFocusableParams(x = cx, y = cy, touchable = true)
        popoverParams = params
        val owner = OverlayLifecycleOwner().apply { performRestore(null) }
        popoverOwner = owner
        val view = ComposeView(context).apply {
            owner.attachToView(this)
            setContent {
                GameAssistOverlayTheme(themeEpoch = themeEpochState) {
                    TriggerCustomizationPopover()
                }
            }
        }
        popoverView = view
        windowManager.addView(view, params)
        owner.onStart()
    }

    fun dismissPopover() {
        layoutUpdater.clearView(popoverView)
        OverlayWindowFactory.removeViewSafe(windowManager, popoverView)
        popoverView = null
        popoverOwner?.onDestroy()
        popoverOwner = null
        popoverParams = null
        editingTriggerState = null
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun TriggerCustomizationPopover() {
        val trigger = editingTriggerState ?: return
        val metrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
        val maxPopoverHeight = (metrics.heightDp * 0.80f).coerceIn(320f, 640f).dp
        val colors = MaterialTheme.colorScheme
        var sizeDp by remember(trigger.id, trigger.sizeDp) { mutableFloatStateOf(trigger.sizeDp) }
        var alpha by remember(trigger.id, trigger.alpha) { mutableFloatStateOf(trigger.alpha) }
        var delayMs by remember(trigger.id, trigger.releaseDelayMs) { mutableFloatStateOf(trigger.releaseDelayMs.toFloat()) }
        var debounceMs by remember(trigger.id, trigger.debounceMs) { mutableFloatStateOf(trigger.debounceMs.toFloat()) }
        var dropdownExpanded by remember { mutableStateOf(false) }

        val accessibilityConnected by TouchAssistAccessibilityService.isConnected.collectAsState()
        val routerSnapshot by inputDispatchRouter.routerState.collectAsState()
        val badge = routerSnapshot.badgesByTriggerId[trigger.stableTriggerId]
            ?: TriggerDispatchBadge(triggerId = trigger.stableTriggerId)

        val linkedSim = availableSimulationsState.firstOrNull { it.sequence.id == trigger.linkedSimulationId }
        val linkedSimName = linkedSim?.sequence?.name ?: "Unlinked (None)"

        fun commitTriggerUpdate(next: OverlayTriggerEntity) {
            val sanitized = TouchModeContract.sanitizeTrigger(next)
            editingTriggerState = sanitized
            slots[sanitized.id]?.let { slot ->
                slot.trigger = sanitized
                slot.view.bindTrigger(sanitized)
                slot.view.updateVisual(
                    trigger = sanitized,
                    isEditMode = editModeState,
                    isSelected = true,
                    badge = inputDispatchRouter.routerState.value.badgesByTriggerId[sanitized.stableTriggerId],
                    volPressed = volumePressedStates[sanitized.id] == true,
                    volArmed = volumeArmedStates[sanitized.id] == true
                )
            }
            onUpdateTrigger(sanitized)
        }

        Surface(
            modifier = Modifier
                .widthIn(min = 296.dp, max = 342.dp)
                .heightIn(max = maxPopoverHeight)
                .padding(4.dp),
            shape = RoundedCornerShape(16.dp),
            color = colors.surfaceContainerHigh.copy(alpha = 0.97f),
            tonalElevation = 0.dp,
            border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.65f))
        ) {
            val coordText by remember(trigger.xPos, trigger.yPos, trigger.shortUuid) {
                derivedStateOf { "ID:${trigger.shortUuid} • (${trigger.xPos}, ${trigger.yPos})px" }
            }
            val hasResolutionMismatch = currentPresetState?.preset?.hasResolutionMismatch(
                metrics.widthPx,
                metrics.heightPx
            ) == true

            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OverlayDragHandleHeader(
                    title = "Trigger [${trigger.label}] • ${badge.badgeText}",
                    subtitle = coordText,
                    accentColor = colors.primary,
                    getWindowPosition = {
                        val p = popoverParams
                        (p?.x ?: 0) to (p?.y ?: 0)
                    },
                    onMoveWindow = { nx, ny -> movePopoverToExact(nx, ny) },
                    trailingActions = {
                        IconButton(
                            onClick = {
                                dualTouchEngine.invalidateTrigger(trigger.id)
                                onDeleteTrigger(trigger.id)
                                dismissPopover()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Delete trigger",
                                tint = colors.error,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        IconButton(onClick = { dismissPopover() }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close trigger config",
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
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = "Resolution mismatch warning",
                            tint = colors.onSecondaryContainer,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Preset saved at different resolution; coordinates are clamped.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSecondaryContainer
                        )
                    }
                }

                MicroNudgeDPad(
                    xCoord = trigger.xPos,
                    yCoord = trigger.yPos,
                    accentColor = colors.primary,
                    onNudge = { dx, dy ->
                        val curMetrics = WindowMetricsHelper.computeOverlayScreenMetrics(context)
                        val sizePx = WindowMetricsHelper.dpToPx(context, trigger.sizeDp)
                        val (nx, ny) = WindowMetricsHelper.clampPosition(
                            trigger.xPos + dx,
                            trigger.yPos + dy,
                            sizePx,
                            sizePx,
                            curMetrics
                        )
                        commitTriggerUpdate(trigger.copy(xPos = nx, yPos = ny))
                    }
                )

                // Explicit Touch Policy Selector (Pass-Through default vs Block Touch)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceContainerLow)
                        .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Touch Policy (Per-Trigger)",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TouchPolicy.entries.forEach { policy ->
                            val selected = trigger.touchPolicy == policy
                            val bg = when {
                                !selected -> colors.surfaceContainerHigh
                                policy == TouchPolicy.PASS_THROUGH -> colors.tertiaryContainer
                                else -> colors.secondaryContainer
                            }
                            val fg = when {
                                !selected -> colors.onSurfaceVariant
                                policy == TouchPolicy.PASS_THROUGH -> colors.onTertiaryContainer
                                else -> colors.onSecondaryContainer
                            }
                            val border = when {
                                !selected -> colors.outlineVariant
                                policy == TouchPolicy.PASS_THROUGH -> colors.tertiary
                                else -> colors.secondary
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(bg)
                                    .border(1.dp, border, RoundedCornerShape(8.dp))
                                    .clickable {
                                        commitTriggerUpdate(TouchModeContract.applyTouchPolicy(trigger, policy))
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = policy.displayName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = fg,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    Text(
                        text = if (trigger.touchPolicy == TouchPolicy.PASS_THROUGH) {
                            "Shizuku: unified multi-touch stream (zero blocking). Accessibility: forwards tap-through on lift."
                        } else {
                            "Consumes touches on this trigger button only; game screen stays free."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant
                    )
                }

                // Explicit Release Mode Selector (4-way)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceContainerLow)
                        .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Release Mode (Fires When Pointer Lifts)",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.secondary,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ReleaseMode.entries.forEach { mode ->
                            val selected = trigger.releaseMode == mode
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) colors.secondaryContainer else colors.surfaceContainerHigh)
                                    .border(
                                        1.dp,
                                        if (selected) colors.secondary else colors.outlineVariant,
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable {
                                        commitTriggerUpdate(TouchModeContract.applyReleaseMode(trigger, mode))
                                    }
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = mode.displayName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    if (trigger.releaseMode != ReleaseMode.NONE) {
                        ActionCoordinateEditor(
                            title = "Release Action Target",
                            action = trigger.releaseAction ?: GestureAction(
                                type = if (trigger.releaseMode == ReleaseMode.SWIPE_AFTER_RELEASE) GestureActionType.SWIPE else GestureActionType.TAP,
                                x = trigger.xPos.toFloat(),
                                y = trigger.yPos.toFloat(),
                                endX = (trigger.xPos + 160).coerceAtMost(metrics.widthPx).toFloat(),
                                endY = trigger.yPos.toFloat()
                            ),
                            maxWidthPx = metrics.widthPx,
                            maxHeightPx = metrics.heightPx,
                            onChange = { updated ->
                                commitTriggerUpdate(trigger.copy(releaseActionJson = GestureActionCodec.encode(updated)))
                            }
                        )

                        Column {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Release Delay", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                                Text("${delayMs.roundToInt()}ms", style = MonoTypography.readoutSmall, color = colors.secondary)
                            }
                            Slider(
                                value = delayMs,
                                onValueChange = { delayMs = it },
                                onValueChangeFinished = {
                                    commitTriggerUpdate(trigger.copy(releaseDelayMs = delayMs.roundToInt().toLong()))
                                },
                                valueRange = 0f..500f,
                                modifier = Modifier.height(26.dp)
                            )
                        }

                        Column {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Release Debounce", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                                Text("${debounceMs.roundToInt()}ms", style = MonoTypography.readoutSmall, color = colors.primary)
                            }
                            Slider(
                                value = debounceMs,
                                onValueChange = { debounceMs = it },
                                onValueChangeFinished = {
                                    commitTriggerUpdate(trigger.copy(debounceMs = debounceMs.roundToInt().toLong()))
                                },
                                valueRange = 0f..200f,
                                modifier = Modifier.height(26.dp)
                            )
                        }
                    }
                }

                // Independent Press Action Editor (Optional)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceContainerLow)
                        .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val hasPressAction = trigger.pressAction != null
                    TriggerToggleRow(
                        title = "Custom Press Action",
                        subtitle = if (hasPressAction) "Independent tap/swipe on down" else "No extra press action",
                        checked = hasPressAction,
                        accentColor = colors.tertiary,
                        onCheckedChange = { enabled ->
                            val json = if (enabled) {
                                GestureActionCodec.encode(
                                    GestureAction(
                                        type = GestureActionType.TAP,
                                        x = trigger.xPos.toFloat(),
                                        y = trigger.yPos.toFloat(),
                                        durationMs = 35L
                                    )
                                )
                            } else {
                                null
                            }
                            commitTriggerUpdate(trigger.copy(pressActionJson = json))
                        }
                    )
                    if (hasPressAction) {
                        ActionCoordinateEditor(
                            title = "Press Action Target",
                            action = trigger.pressAction!!,
                            maxWidthPx = metrics.widthPx,
                            maxHeightPx = metrics.heightPx,
                            onChange = { updated ->
                                commitTriggerUpdate(trigger.copy(pressActionJson = GestureActionCodec.encode(updated)))
                            }
                        )
                    }
                }

                // Per-Trigger Dispatch Backend Selector (AUTO / SHZ / A11Y)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceContainerLow)
                        .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            text = "Dispatch Backend",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Q:${badge.queueDepth} • Drop:${badge.droppedCount}",
                            style = MonoTypography.readoutSmall,
                            color = colors.onSurfaceVariant
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        DispatchEnginePreference.entries.forEach { pref ->
                            val selected = trigger.dispatchMode == pref
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) colors.primaryContainer else colors.surfaceContainerHigh)
                                    .border(
                                        1.dp,
                                        if (selected) colors.primary else colors.outlineVariant,
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable {
                                        commitTriggerUpdate(trigger.copy(dispatchMode = pref))
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = pref.shortCode,
                                    style = MonoTypography.readoutSmall,
                                    color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                // Size & Opacity
                Column {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Size", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        Text("${sizeDp.roundToInt()}dp", style = MonoTypography.readoutSmall, color = colors.primary)
                    }
                    Slider(
                        value = sizeDp,
                        onValueChange = { sizeDp = it },
                        onValueChangeFinished = {
                            commitTriggerUpdate(trigger.copy(sizeDp = sizeDp.coerceIn(28f, 96f)))
                        },
                        valueRange = 28f..96f,
                        modifier = Modifier.height(26.dp)
                    )
                }

                Column {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Opacity (capped 78% in Pass-Through)", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        Text("${(alpha * 100).roundToInt()}%", style = MonoTypography.readoutSmall, color = colors.tertiary)
                    }
                    Slider(
                        value = alpha,
                        onValueChange = { alpha = it },
                        onValueChangeFinished = {
                            commitTriggerUpdate(trigger.copy(alpha = alpha.coerceIn(0.15f, 1f)))
                        },
                        valueRange = 0.15f..1f,
                        modifier = Modifier.height(26.dp)
                    )
                }

                // Physical Volume Button Binding
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceContainerLow)
                        .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Input Source & Volume Key",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.tertiary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TriggerSource.entries.forEach { src ->
                            val selected = trigger.triggerSource == src
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) colors.tertiaryContainer else colors.surfaceContainerHigh)
                                    .border(1.dp, if (selected) colors.tertiary else colors.outlineVariant, RoundedCornerShape(8.dp))
                                    .clickable { commitTriggerUpdate(trigger.copy(triggerSource = src)) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = src.shortCode,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) colors.onTertiaryContainer else colors.onSurfaceVariant,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    if (trigger.triggerSource != TriggerSource.TOUCH) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(VolumeKeyBinding.VOLUME_UP, VolumeKeyBinding.VOLUME_DOWN).forEach { binding ->
                                val selected = trigger.volumeKeyBinding == binding
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) colors.primaryContainer else colors.surfaceContainerHigh)
                                        .border(1.dp, if (selected) colors.primary else colors.outlineVariant, RoundedCornerShape(8.dp))
                                        .clickable { commitTriggerUpdate(trigger.copy(volumeKeyBinding = binding)) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = binding.displayName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                        TriggerToggleRow(
                            title = "Suppress System Volume",
                            subtitle = "Avoid volume OSD popup",
                            checked = trigger.consumeVolumeKey,
                            accentColor = colors.primary,
                            onCheckedChange = { commitTriggerUpdate(trigger.copy(consumeVolumeKey = it)) }
                        )
                        if (!accessibilityConnected) {
                            Text(
                                text = "Enable AccessibilityService or Shizuku in Engine tab for hardware keys.",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.error
                            )
                        }
                    }
                }

                // Optional Linked Macro (defaults to Unlinked — never auto-wired)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.surfaceContainerLow)
                                .border(1.dp, colors.outlineVariant, RoundedCornerShape(10.dp))
                                .clickable { dropdownExpanded = true }
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Optional Linked Macro", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                                Text(
                                    text = linkedSimName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = "Select optional linked macro",
                                tint = colors.primary
                            )
                        }
                        DropdownMenu(
                            expanded = dropdownExpanded,
                            onDismissRequest = { dropdownExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Unlinked (None)") },
                                onClick = {
                                    dropdownExpanded = false
                                    commitTriggerUpdate(trigger.copy(linkedSimulationId = null))
                                }
                            )
                            availableSimulationsState.forEach { sim ->
                                DropdownMenuItem(
                                    text = { Text("${sim.sequence.name} (${sim.orderedSteps.size} steps)") },
                                    onClick = {
                                        dropdownExpanded = false
                                        commitTriggerUpdate(trigger.copy(linkedSimulationId = sim.sequence.id))
                                    }
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.tertiaryContainer)
                            .border(1.dp, colors.tertiary, RoundedCornerShape(10.dp))
                            .clickable { onCreateQuickSimulation() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Create new macro sequence",
                            tint = colors.onTertiaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun ActionCoordinateEditor(
        title: String,
        action: GestureAction,
        maxWidthPx: Int,
        maxHeightPx: Int,
        onChange: (GestureAction) -> Unit
    ) {
        val colors = MaterialTheme.colorScheme
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(title, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                Text(
                    text = "(${action.x.roundToInt()}, ${action.y.roundToInt()})",
                    style = MonoTypography.readoutSmall,
                    color = colors.primary
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(GestureActionType.TAP, GestureActionType.SWIPE).forEach { type ->
                    val selected = action.type == type
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (selected) colors.primaryContainer else colors.surfaceContainerHigh)
                            .border(1.dp, if (selected) colors.primary else colors.outlineVariant, RoundedCornerShape(6.dp))
                            .clickable { onChange(action.copy(type = type)) }
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = type.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Slider(
                    value = action.x.coerceIn(0f, maxWidthPx.toFloat()),
                    onValueChange = { onChange(action.copy(x = it)) },
                    valueRange = 0f..maxWidthPx.toFloat().coerceAtLeast(100f),
                    modifier = Modifier.weight(1f).height(24.dp)
                )
                Slider(
                    value = action.y.coerceIn(0f, maxHeightPx.toFloat()),
                    onValueChange = { onChange(action.copy(y = it)) },
                    valueRange = 0f..maxHeightPx.toFloat().coerceAtLeast(100f),
                    modifier = Modifier.weight(1f).height(24.dp)
                )
            }
            if (action.type == GestureActionType.SWIPE) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Swipe End", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    Text(
                        text = "(${action.endX.roundToInt()}, ${action.endY.roundToInt()})",
                        style = MonoTypography.readoutSmall,
                        color = colors.tertiary
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Slider(
                        value = action.endX.coerceIn(0f, maxWidthPx.toFloat()),
                        onValueChange = { onChange(action.copy(endX = it)) },
                        valueRange = 0f..maxWidthPx.toFloat().coerceAtLeast(100f),
                        modifier = Modifier.weight(1f).height(24.dp)
                    )
                    Slider(
                        value = action.endY.coerceIn(0f, maxHeightPx.toFloat()),
                        onValueChange = { onChange(action.copy(endY = it)) },
                        valueRange = 0f..maxHeightPx.toFloat().coerceAtLeast(100f),
                        modifier = Modifier.weight(1f).height(24.dp)
                    )
                }
            }
        }
    }

    @Composable
    private fun TriggerToggleRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        accentColor: Color,
        onCheckedChange: (Boolean) -> Unit
    ) {
        val colors = MaterialTheme.colorScheme
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onCheckedChange(!checked) }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (checked) accentColor else colors.onSurface,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }

    companion object {
        // Android 12+ (API 31+) blocks pass-through touches if WindowManager alpha exceeds 0.8f
        private const val ANDROID_12_MAX_SAFE_ALPHA = 0.78f
    }
}

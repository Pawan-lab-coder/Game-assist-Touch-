package com.example.engine

import android.graphics.Path
import android.os.SystemClock
import com.example.data.DispatchEnginePreference
import com.example.data.GestureStepEntity
import com.example.data.GestureStepType
import com.example.data.SimulationWithSteps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

// [BLOCK: PERMISSION_AND_BACKEND_MANAGER]

enum class ActiveEngineType(val label: String) {
    SHIZUKU_BINDER("Shizuku • Low-Latency Binder"),
    ACCESSIBILITY_GESTURE("Accessibility • Gesture API"),
    UNAVAILABLE("Standby • No Dispatcher Active")
}

data class DispatchTelemetryEvent(
    val timestampMs: Long,
    val engineLabel: String,
    val actionSummary: String,
    val latencyMs: Long,
    val success: Boolean
)

data class EngineRuntimeState(
    val activeEngine: ActiveEngineType = ActiveEngineType.UNAVAILABLE,
    val shizukuReady: Boolean = false,
    val accessibilityReady: Boolean = false,
    val preference: DispatchEnginePreference = DispatchEnginePreference.AUTO,
    val activeLoopsCount: Int = 0,
    val activePointerIds: Set<Int> = emptySet(),
    val loopGuardTrips: Int = 0,
    val watchdogTrips: Int = 0,
    val recentLogs: List<DispatchTelemetryEvent> = emptyList()
)

interface TouchDispatcher {
    val engineType: ActiveEngineType
    fun isReady(): Boolean
    suspend fun dispatchTap(x: Float, y: Float, durationMs: Long = 35L, pointerId: Int = 8): Boolean
    suspend fun dispatchTapAndHold(
        x: Float,
        y: Float,
        pointerId: Int = 8,
        holdSignal: CompletableDeferred<Unit>
    ): Boolean

    suspend fun dispatchLinearSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 120L,
        pointerId: Int = 8
    ): Boolean

    suspend fun dispatchBezierSwipe(step: GestureStepEntity, pointerId: Int = 8): Boolean
    suspend fun dispatchSwipeAndHold(
        step: GestureStepEntity,
        pointerId: Int = 8,
        holdSignal: CompletableDeferred<Unit>
    ): Boolean

    fun forceReleaseAllPointers() {}

    suspend fun dispatchStep(step: GestureStepEntity, pointerId: Int = 8): Boolean {
        return when (step.stepType) {
            GestureStepType.TAP -> dispatchTap(step.startX, step.startY, step.durationMs, pointerId)
            GestureStepType.LINEAR_SWIPE -> dispatchLinearSwipe(
                step.startX,
                step.startY,
                step.endX,
                step.endY,
                step.durationMs,
                pointerId
            )
            GestureStepType.BEZIER_SWIPE -> dispatchBezierSwipe(step, pointerId)
            GestureStepType.DELAY -> {
                delay(step.durationMs.coerceIn(1L, 30_000L))
                true
            }
        }
    }
}

object BezierMath {
    /**
     * Evaluates a cubic Bezier curve at parameter t in [0f, 1f].
     */
    fun cubicPoint(
        t: Float,
        p0x: Float,
        p0y: Float,
        p1x: Float,
        p1y: Float,
        p2x: Float,
        p2y: Float,
        p3x: Float,
        p3y: Float
    ): Pair<Float, Float> {
        val u = 1f - t
        val tt = t * t
        val uu = u * u
        val uuu = uu * u
        val ttt = tt * t

        val x = uuu * p0x + 3f * uu * t * p1x + 3f * u * tt * p2x + ttt * p3x
        val y = uuu * p0y + 3f * uu * t * p1y + 3f * u * tt * p2y + ttt * p3y
        return x to y
    }

    fun buildAndroidPath(step: GestureStepEntity): Path {
        val path = Path()
        path.moveTo(step.startX, step.startY)
        when (step.stepType) {
            GestureStepType.TAP -> {
                path.lineTo(step.startX + 0.5f, step.startY + 0.5f)
            }
            GestureStepType.LINEAR_SWIPE -> {
                path.lineTo(step.endX, step.endY)
            }
            GestureStepType.BEZIER_SWIPE -> {
                path.cubicTo(
                    step.controlX1,
                    step.controlY1,
                    step.controlX2,
                    step.controlY2,
                    step.endX,
                    step.endY
                )
            }
            GestureStepType.DELAY -> Unit
        }
        return path
    }
}

/**
 * Coordinates primary (Shizuku Binder) and fallback (AccessibilityService) dispatchers with:
 * - Active virtual pointer ID tracking so power-off / preset-switch / panic releases all held fingers
 * - Per-trigger watchdog timeouts & hard cycle caps (loopGuardTrips / watchdogTrips)
 * - Both Tap Hold-Until-Release and Swipe Hold-Until-Release execution paths
 */
class DualTouchEngine(
    private val shizukuDispatcher: ShizukuTouchDispatcher,
    private val accessibilityDispatcher: AccessibilityTouchDispatcher
) {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val activeJobs = mutableMapOf<String, Job>()
    private val armedReleaseSteps = mutableMapOf<String, Pair<SimulationWithSteps, List<GestureStepEntity>>>()
    private val activeHoldSignals = mutableMapOf<String, CompletableDeferred<Unit>>()
    private val fingerPool = VirtualFingerPool(maxFingers = VirtualFingerPool.MAX_CONCURRENT_FINGERS)
    private val trackedPointers = mutableSetOf<Int>()

    private val _state = MutableStateFlow(EngineRuntimeState())
    val state: StateFlow<EngineRuntimeState> = _state.asStateFlow()

    private fun acquirePointerId(key: String): Int = fingerPool.acquire(key)

    private fun releasePointerId(key: String) {
        fingerPool.release(key)
    }

    fun refreshAvailability(preference: DispatchEnginePreference = _state.value.preference) {
        val shizukuReady = shizukuDispatcher.isReady()
        val accReady = accessibilityDispatcher.isReady()
        val active = resolveActiveType(preference, shizukuReady, accReady)
        _state.update {
            if (it.activeEngine == active &&
                it.shizukuReady == shizukuReady &&
                it.accessibilityReady == accReady &&
                it.preference == preference
            ) {
                it
            } else {
                it.copy(
                    activeEngine = active,
                    shizukuReady = shizukuReady,
                    accessibilityReady = accReady,
                    preference = preference
                )
            }
        }
    }

    private fun resolveActiveType(
        preference: DispatchEnginePreference,
        shizukuReady: Boolean,
        accReady: Boolean
    ): ActiveEngineType {
        return when (preference) {
            DispatchEnginePreference.AUTO -> when {
                shizukuReady -> ActiveEngineType.SHIZUKU_BINDER
                accReady -> ActiveEngineType.ACCESSIBILITY_GESTURE
                else -> ActiveEngineType.UNAVAILABLE
            }
            DispatchEnginePreference.SHIZUKU_ONLY ->
                if (shizukuReady) ActiveEngineType.SHIZUKU_BINDER else ActiveEngineType.UNAVAILABLE
            DispatchEnginePreference.ACCESSIBILITY_ONLY ->
                if (accReady) ActiveEngineType.ACCESSIBILITY_GESTURE else ActiveEngineType.UNAVAILABLE
        }
    }

    private fun pickDispatchers(): List<TouchDispatcher> {
        val pref = _state.value.preference
        return when (pref) {
            DispatchEnginePreference.AUTO -> listOfNotNull(
                shizukuDispatcher.takeIf { it.isReady() },
                accessibilityDispatcher.takeIf { it.isReady() }
            )
            DispatchEnginePreference.SHIZUKU_ONLY -> listOfNotNull(
                shizukuDispatcher.takeIf { it.isReady() }
            )
            DispatchEnginePreference.ACCESSIBILITY_ONLY -> listOfNotNull(
                accessibilityDispatcher.takeIf { it.isReady() }
            )
        }
    }

    suspend fun dispatchTapDirect(x: Float, y: Float, durationMs: Long = 30L, pointerId: Int = 14): Boolean {
        val start = SystemClock.elapsedRealtime()
        val candidates = pickDispatchers()
        markPointerDown(pointerId)
        try {
            for (dispatcher in candidates) {
                val ok = dispatcher.dispatchTap(x, y, durationMs, pointerId)
                if (ok) {
                    logEvent(dispatcher.engineType.name, "TAP (${x.toInt()}, ${y.toInt()})", SystemClock.elapsedRealtime() - start, true)
                    return true
                }
            }
            logEvent("NONE", "TAP (${x.toInt()}, ${y.toInt()}) FAILED", SystemClock.elapsedRealtime() - start, false)
            return false
        } finally {
            markPointerUp(pointerId)
        }
    }

    fun hasExecuteOnReleaseNodes(sequence: SimulationWithSteps?): Boolean {
        return sequence?.orderedSteps?.any { it.executeOnRelease } == true
    }

    fun hasSwipeHoldSteps(sequence: SimulationWithSteps?): Boolean {
        return sequence?.orderedSteps?.any { it.isSwipeStep && it.holdAtEndUntilRelease } == true
    }

    fun hasTapHoldSteps(sequence: SimulationWithSteps?): Boolean {
        return sequence?.orderedSteps?.any { it.isTapHoldStep } == true
    }

    fun hasAnyHoldNodeSteps(sequence: SimulationWithSteps?): Boolean {
        return sequence?.orderedSteps?.any {
            (it.isSwipeStep && it.holdAtEndUntilRelease) || it.isTapHoldStep
        } == true
    }

    /**
     * Unified execution entry point shared by BOTH touch triggers and hardware volume keys.
     * Driven strictly by [TriggerExecutionPlan] so behavior never diverges or mixes modes.
     */
    fun executePlanDown(key: String, plan: TriggerExecutionPlan) {
        val sim = plan.linkedSimulation ?: return
        when (plan.action) {
            EffectiveTriggerAction.HOLD_SWIPE_ENDPOINT,
            EffectiveTriggerAction.HOLD_ACTIVE_NODE -> {
                startSwipeAndHold(
                    key = key,
                    sequence = sim,
                    forceHoldSwipe = plan.forceHoldSwipe
                )
            }
            EffectiveTriggerAction.HOLD_REPEAT_LOOP -> {
                startHoldLoop(key, sim)
            }
            EffectiveTriggerAction.FIRE_ON_RELEASE,
            EffectiveTriggerAction.FIRE_ON_RELEASE_TAP_THROUGH -> {
                if (plan.hasReleaseNodes && !plan.trigger.isEffectiveHoldToRelease) {
                    armSequenceForRelease(key, sim)
                }
            }
            EffectiveTriggerAction.SINGLE_RUN,
            EffectiveTriggerAction.SINGLE_RUN_TAP_THROUGH,
            EffectiveTriggerAction.UNLINKED_TAP_THROUGH,
            EffectiveTriggerAction.UNLINKED_BLOCKED -> Unit
        }
    }

    /**
     * Completes the matching ACTION_UP phase for [plan].
     * Returns `true` if the caller should also dispatch a physical tap-through at trigger center.
     */
    fun executePlanUp(key: String, plan: TriggerExecutionPlan, fireRelease: Boolean = true): Boolean {
        val sim = plan.linkedSimulation
        return when (plan.action) {
            EffectiveTriggerAction.HOLD_SWIPE_ENDPOINT,
            EffectiveTriggerAction.HOLD_ACTIVE_NODE -> {
                releaseSwipeAndHold(key)
                false
            }
            EffectiveTriggerAction.HOLD_REPEAT_LOOP -> {
                stopJob(key)
                false
            }
            EffectiveTriggerAction.FIRE_ON_RELEASE,
            EffectiveTriggerAction.FIRE_ON_RELEASE_TAP_THROUGH -> {
                if (fireRelease) {
                    if (plan.hasReleaseNodes && !plan.trigger.isEffectiveHoldToRelease) {
                        commitArmedRelease(key)
                    } else if (sim != null) {
                        executeSequenceOnce(key, sim)
                    }
                    plan.useTapThrough
                } else {
                    cancelArmedRelease(key)
                    false
                }
            }
            EffectiveTriggerAction.SINGLE_RUN,
            EffectiveTriggerAction.SINGLE_RUN_TAP_THROUGH -> {
                if (sim != null) {
                    executeSequenceOnce(key, sim)
                }
                plan.useTapThrough
            }
            EffectiveTriggerAction.UNLINKED_TAP_THROUGH -> true
            EffectiveTriggerAction.UNLINKED_BLOCKED -> false
        }
    }

    fun executePlanCancel(key: String, plan: TriggerExecutionPlan) {
        when (plan.action) {
            EffectiveTriggerAction.HOLD_SWIPE_ENDPOINT,
            EffectiveTriggerAction.HOLD_ACTIVE_NODE -> releaseSwipeAndHold(key)
            EffectiveTriggerAction.HOLD_REPEAT_LOOP -> stopJob(key)
            else -> cancelArmedRelease(key)
        }
    }

    fun executeSequenceOnce(key: String, sequence: SimulationWithSteps) {
        cancelJob(key)
        clearKeySignals(key)
        val pointerId = acquirePointerId(key)
        val job = engineScope.launch {
            try {
                val completed = withTimeoutOrNull(MAX_EXECUTION_MS) {
                    runSequenceInternal(sequence = sequence, forceInfiniteLoop = false, pointerId = pointerId)
                    true
                }
                if (completed == null) {
                    recordWatchdogTrip("${sequence.sequence.name} timeout (${MAX_EXECUTION_MS}ms)")
                }
            } finally {
                releasePointerId(key)
            }
        }
        trackJob(key, job)
    }

    /**
     * Executes steps up to the first Hold node (either a Tap with `holdUntilRelease = true`
     * or a Swipe with `holdAtEndUntilRelease = true` / `forceHoldSwipe`), keeps the virtual
     * pointer held down until `releaseSwipeAndHold(key)` / `releaseHold(key)` fires or the
     * watchdog timeout elapses.
     */
    fun startSwipeAndHold(key: String, sequence: SimulationWithSteps, forceHoldSwipe: Boolean = false) {
        cancelJob(key)
        clearKeySignals(key)
        val ordered = sequence.orderedSteps
        if (ordered.isEmpty()) return

        val explicitHoldIdx = ordered.indexOfFirst {
            it.isTapHoldStep || (it.isSwipeStep && it.holdAtEndUntilRelease)
        }
        val holdIdx = if (explicitHoldIdx >= 0) {
            explicitHoldIdx
        } else if (forceHoldSwipe) {
            ordered.indexOfLast { it.isSwipeStep }
        } else {
            -1
        }

        if (holdIdx < 0) {
            executeSequenceOnce(key, sequence)
            return
        }

        val holdSignal = CompletableDeferred<Unit>()
        synchronized(activeHoldSignals) {
            activeHoldSignals[key] = holdSignal
        }

        val pointerId = acquirePointerId(key)
        val leadingSteps = ordered.subList(0, holdIdx)
        val holdStep = ordered[holdIdx]
        val trailingSteps = if (holdIdx + 1 < ordered.size) ordered.subList(holdIdx + 1, ordered.size) else emptyList()

        val job = engineScope.launch {
            markPointerDown(pointerId)
            try {
                if (leadingSteps.isNotEmpty()) {
                    runStepsOnce(sequence.sequence.name, leadingSteps, pointerId)
                }
                if (coroutineContext.isActive && !holdSignal.isCompleted) {
                    val stepStart = SystemClock.elapsedRealtime()
                    val dispatchers = pickDispatchers()
                    var success = false
                    var usedEngine = "NONE"

                    val withinWatchdog = withTimeoutOrNull(HOLD_WATCHDOG_TIMEOUT_MS) {
                        for (dispatcher in dispatchers) {
                            val ok = if (holdStep.isTapHoldStep) {
                                dispatcher.dispatchTapAndHold(holdStep.startX, holdStep.startY, pointerId, holdSignal)
                            } else {
                                dispatcher.dispatchSwipeAndHold(holdStep, pointerId, holdSignal)
                            }
                            if (ok) {
                                success = true
                                usedEngine = dispatcher.engineType.name
                                break
                            }
                        }
                        true
                    }
                    if (withinWatchdog == null) {
                        holdSignal.complete(Unit)
                        recordWatchdogTrip("${sequence.sequence.name} hold watchdog (${HOLD_WATCHDOG_TIMEOUT_MS}ms)")
                    }
                    val label = if (holdStep.isTapHoldStep) "TAP_HOLD" else "SWIPE_HOLD"
                    logEvent(
                        engineLabel = usedEngine,
                        actionSummary = "${sequence.sequence.name} • $label #${holdStep.stepOrder + 1}",
                        latencyMs = SystemClock.elapsedRealtime() - stepStart,
                        success = success
                    )
                }
                if (trailingSteps.isNotEmpty() && coroutineContext.isActive) {
                    runStepsOnce("${sequence.sequence.name} [POST]", trailingSteps, pointerId)
                }
            } finally {
                holdSignal.complete(Unit)
                synchronized(activeHoldSignals) {
                    if (activeHoldSignals[key] === holdSignal) {
                        activeHoldSignals.remove(key)
                    }
                }
                markPointerUp(pointerId)
                releasePointerId(key)
            }
        }
        trackJob(key, job)
    }

    fun releaseSwipeAndHold(key: String) {
        val signal = synchronized(activeHoldSignals) { activeHoldSignals.remove(key) }
        signal?.complete(Unit)
    }

    fun armSequenceForRelease(key: String, sequence: SimulationWithSteps) {
        cancelJob(key)
        clearKeySignals(key)
        val ordered = sequence.orderedSteps
        if (ordered.isEmpty()) return

        val pointerId = acquirePointerId(key)
        val firstReleaseIdx = ordered.indexOfFirst { it.executeOnRelease }
        if (firstReleaseIdx < 0) {
            synchronized(armedReleaseSteps) {
                armedReleaseSteps[key] = sequence to ordered
            }
            return
        }

        val immediateSteps = ordered.subList(0, firstReleaseIdx)
        val deferredSteps = ordered.subList(firstReleaseIdx, ordered.size)
        synchronized(armedReleaseSteps) {
            armedReleaseSteps[key] = sequence to deferredSteps
        }
        if (immediateSteps.isNotEmpty()) {
            val job = engineScope.launch {
                runStepsOnce(sequence.sequence.name, immediateSteps, pointerId)
            }
            trackJob(key, job)
        }
    }

    fun commitArmedRelease(key: String) {
        val armed = synchronized(armedReleaseSteps) { armedReleaseSteps.remove(key) } ?: return
        val (sequence, stepsToFire) = armed
        if (stepsToFire.isEmpty()) {
            releasePointerId(key)
            return
        }
        cancelJob(key)
        val pointerId = acquirePointerId(key)
        val job = engineScope.launch {
            try {
                runStepsOnce("${sequence.sequence.name} [REL]", stepsToFire, pointerId)
            } finally {
                releasePointerId(key)
            }
        }
        trackJob(key, job)
    }

    fun cancelArmedRelease(key: String) {
        clearKeySignals(key)
        cancelJob(key)
        releasePointerId(key)
    }

    fun startHoldLoop(key: String, sequence: SimulationWithSteps) {
        cancelJob(key)
        clearKeySignals(key)
        val pointerId = acquirePointerId(key)
        val job = engineScope.launch {
            try {
                val completed = withTimeoutOrNull(MAX_EXECUTION_MS) {
                    runSequenceInternal(sequence = sequence, forceInfiniteLoop = true, pointerId = pointerId)
                    true
                }
                if (completed == null) {
                    recordWatchdogTrip("${sequence.sequence.name} hold-loop watchdog (${MAX_EXECUTION_MS}ms)")
                }
            } finally {
                releasePointerId(key)
            }
        }
        trackJob(key, job)
    }

    fun stopJob(key: String) {
        clearKeySignals(key)
        cancelJob(key)
        releasePointerId(key)
    }

    fun invalidateTrigger(triggerId: Long) {
        stopJob("trigger_$triggerId")
    }

    /**
     * Panic & lifecycle cleanup: completes all hold signals, cancels every active job,
     * clears armed steps, and forces ACTION_UP on every tracked virtual pointer in both backends.
     */
    fun releaseAllTouches() {
        stopAll()
        engineScope.launch {
            runCatching { shizukuDispatcher.forceReleaseAllPointers() }
            runCatching { accessibilityDispatcher.forceReleaseAllPointers() }
        }
        synchronized(trackedPointers) { trackedPointers.clear() }
        fingerPool.clearAll()
        _state.update { it.copy(activePointerIds = emptySet(), activeLoopsCount = 0) }
        logEvent("SAFETY", "Released all active virtual touches", 0L, true)
    }

    fun stopAll() {
        synchronized(armedReleaseSteps) { armedReleaseSteps.clear() }
        synchronized(activeHoldSignals) {
            activeHoldSignals.values.forEach { it.complete(Unit) }
            activeHoldSignals.clear()
        }
        synchronized(activeJobs) {
            activeJobs.values.forEach { it.cancel() }
            activeJobs.clear()
        }
        fingerPool.clearAll()
        _state.update { it.copy(activeLoopsCount = 0) }
    }

    private fun markPointerDown(pointerId: Int) {
        val snapshot = synchronized(trackedPointers) {
            trackedPointers.add(pointerId)
            trackedPointers.toSet()
        }
        _state.update { it.copy(activePointerIds = snapshot) }
    }

    private fun markPointerUp(pointerId: Int) {
        val snapshot = synchronized(trackedPointers) {
            trackedPointers.remove(pointerId)
            trackedPointers.toSet()
        }
        _state.update { it.copy(activePointerIds = snapshot) }
    }

    private fun clearKeySignals(key: String) {
        synchronized(armedReleaseSteps) { armedReleaseSteps.remove(key) }
        synchronized(activeHoldSignals) { activeHoldSignals.remove(key)?.complete(Unit) }
    }

    private suspend fun runStepsOnce(sequenceName: String, steps: List<GestureStepEntity>, pointerId: Int) {
        markPointerDown(pointerId)
        try {
            for (step in steps) {
                if (!coroutineContext.isActive) break
                val stepStart = SystemClock.elapsedRealtime()
                val dispatchers = pickDispatchers()
                var success = false
                var usedEngine = "NONE"

                for (dispatcher in dispatchers) {
                    if (dispatcher.dispatchStep(step, pointerId)) {
                        success = true
                        usedEngine = dispatcher.engineType.name
                        break
                    }
                }

                val elapsed = SystemClock.elapsedRealtime() - stepStart
                logEvent(
                    engineLabel = usedEngine,
                    actionSummary = "$sequenceName • ${step.stepType.name} #${step.stepOrder + 1}",
                    latencyMs = elapsed,
                    success = success
                )

                if (step.postDelayMs > 0 && coroutineContext.isActive) {
                    val deadline = SystemClock.elapsedRealtime() + step.postDelayMs.coerceAtMost(10_000L)
                    val remaining = deadline - SystemClock.elapsedRealtime()
                    if (remaining > 0) {
                        delay(remaining)
                    }
                }
            }
        } catch (_: CancellationException) {
            // Immediate clean exit on finger lift or stop command
        } finally {
            markPointerUp(pointerId)
        }
    }

    private fun trackJob(key: String, job: Job) {
        synchronized(activeJobs) {
            activeJobs[key] = job
            _state.update { it.copy(activeLoopsCount = activeJobs.size) }
        }
        job.invokeOnCompletion {
            synchronized(activeJobs) {
                if (activeJobs[key] === job) {
                    activeJobs.remove(key)
                }
                _state.update { it.copy(activeLoopsCount = activeJobs.size) }
            }
        }
    }

    private fun cancelJob(key: String) {
        synchronized(activeJobs) {
            activeJobs.remove(key)?.cancel()
            _state.update { it.copy(activeLoopsCount = activeJobs.size) }
        }
    }

    private suspend fun runSequenceInternal(
        sequence: SimulationWithSteps,
        forceInfiniteLoop: Boolean,
        pointerId: Int
    ) {
        val steps = sequence.orderedSteps
        if (steps.isEmpty()) return

        val isUnbounded = forceInfiniteLoop || sequence.sequence.loopCount <= 0
        val loopTarget = if (isUnbounded) MAX_INFINITE_LOOP_CYCLES else sequence.sequence.loopCount.coerceAtMost(MAX_INFINITE_LOOP_CYCLES)

        var iteration = 0
        markPointerDown(pointerId)
        try {
            while (coroutineContext.isActive && iteration < loopTarget) {
                iteration++
                for (step in steps) {
                    if (!coroutineContext.isActive) break
                    val stepStart = SystemClock.elapsedRealtime()
                    val dispatchers = pickDispatchers()
                    var success = false
                    var usedEngine = "NONE"

                    for (dispatcher in dispatchers) {
                        if (dispatcher.dispatchStep(step, pointerId)) {
                            success = true
                            usedEngine = dispatcher.engineType.name
                            break
                        }
                    }

                    val elapsed = SystemClock.elapsedRealtime() - stepStart
                    logEvent(
                        engineLabel = usedEngine,
                        actionSummary = "${sequence.sequence.name} • ${step.stepType.name} #${step.stepOrder + 1}",
                        latencyMs = elapsed,
                        success = success
                    )

                    if (step.postDelayMs > 0 && coroutineContext.isActive) {
                        val deadline = SystemClock.elapsedRealtime() + step.postDelayMs.coerceAtMost(10_000L)
                        val remaining = deadline - SystemClock.elapsedRealtime()
                        if (remaining > 0) {
                            delay(remaining)
                        }
                    }
                }
                if (isUnbounded && coroutineContext.isActive) {
                    delay(12L)
                }
            }
            if (isUnbounded && iteration >= MAX_INFINITE_LOOP_CYCLES) {
                _state.update { it.copy(loopGuardTrips = it.loopGuardTrips + 1) }
                logEvent("LOOP_GUARD", "${sequence.sequence.name} capped at $MAX_INFINITE_LOOP_CYCLES cycles", 0L, false)
            }
        } catch (_: CancellationException) {
            // Immediate clean exit
        } finally {
            markPointerUp(pointerId)
        }
    }

    private fun recordWatchdogTrip(summary: String) {
        _state.update { it.copy(watchdogTrips = it.watchdogTrips + 1) }
        logEvent("WATCHDOG", summary, 0L, false)
    }

    private fun logEvent(
        engineLabel: String,
        actionSummary: String,
        latencyMs: Long,
        success: Boolean
    ) {
        val event = DispatchTelemetryEvent(
            timestampMs = System.currentTimeMillis(),
            engineLabel = engineLabel,
            actionSummary = actionSummary,
            latencyMs = latencyMs,
            success = success
        )
        _state.update { state ->
            state.copy(recentLogs = (listOf(event) + state.recentLogs).take(16))
        }
    }

    companion object {
        const val MAX_INFINITE_LOOP_CYCLES = 200
        const val HOLD_WATCHDOG_TIMEOUT_MS = 15_000L
        const val MAX_EXECUTION_MS = 60_000L
    }
}

package com.example.engine

import com.example.data.DispatchEnginePreference
import com.example.data.GestureAction
import com.example.data.GestureActionType
import com.example.data.OverlayTriggerEntity
import com.example.data.ReleaseMode
import com.example.data.SimulationWithSteps
import com.example.data.TouchPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

// [BLOCK: INPUT_DISPATCH_ROUTER]
enum class DispatchBackendTag(val label: String) {
    SHZ("SHZ"),
    A11Y("A11Y"),
    ERR("ERR"),
    IDLE("IDLE")
}

data class TriggerDispatchBadge(
    val triggerId: String = "",
    val backend: DispatchBackendTag = DispatchBackendTag.IDLE,
    val lastLatencyMs: Long = 0L,
    val queueDepth: Int = 0,
    val droppedCount: Int = 0,
    val cancelledCount: Int = 0,
    val lastEventSummary: String = "Standby",
    val isHeld: Boolean = false,
    val releaseArmed: Boolean = false,
    val activePointerId: Int? = null
) {
    val badgeText: String
        get() = when {
            backend == DispatchBackendTag.IDLE -> "IDLE"
            backend == DispatchBackendTag.ERR -> "ERR"
            else -> "${backend.label} ${lastLatencyMs}ms"
        }
}

data class DispatchRouterLog(
    val timestampMs: Long,
    val triggerLabel: String,
    val backend: DispatchBackendTag,
    val eventSummary: String,
    val latencyMs: Long,
    val queueDepth: Int,
    val status: String // OK / DROPPED / CANCELLED / FALLBACK / ERROR
)

data class DispatchRouterSnapshot(
    val badgesByTriggerId: Map<String, TriggerDispatchBadge> = emptyMap(),
    val activeForwardPointerIds: Set<Int> = emptySet(),
    val activeMacroPointerIds: Set<Int> = emptySet(),
    val activePhysicalBindings: Map<Int, String> = emptyMap(), // physical pointerId -> triggerUuid
    val totalQueueDepth: Int = 0,
    val totalDropped: Int = 0,
    val totalCancelled: Int = 0,
    val recentLogs: List<DispatchRouterLog> = emptyList()
)

/**
 * Pure Kotlin pointerId-keyed release state machine with debounce & re-press cancellation.
 * Extracted cleanly so JVM unit tests can verify simultaneous Fire+Swipe+Release invariants.
 */
class PointerReleaseCoordinator(
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    data class PointerSession(
        val triggerId: String,
        val pointerId: Int,
        val downAtMs: Long,
        val releaseMode: ReleaseMode,
        val touchPolicy: TouchPolicy,
        val debounceMs: Long,
        val releaseDelayMs: Long
    )

    data class ReleaseDecision(
        val shouldScheduleRelease: Boolean,
        val effectiveDelayMs: Long,
        val cancelledPreviousPending: Boolean = false,
        val debouncedOut: Boolean = false
    )

    private val activeByPointer = ConcurrentHashMap<Int, PointerSession>()
    private val activePointerByTrigger = ConcurrentHashMap<String, Int>()
    private val lastReleaseDispatchedAtMs = ConcurrentHashMap<String, Long>()
    private val pendingReleaseTokens = ConcurrentHashMap<String, Long>()
    private var nextToken = 1L

    @Synchronized
    fun onPointerDown(session: PointerSession): Boolean {
        val hadPending = pendingReleaseTokens.remove(session.triggerId) != null
        activeByPointer[session.pointerId] = session
        activePointerByTrigger[session.triggerId] = session.pointerId
        return hadPending
    }

    @Synchronized
    fun isTriggerHeld(triggerId: String): Boolean {
        return activePointerByTrigger.containsKey(triggerId)
    }

    @Synchronized
    fun activePointerIdFor(triggerId: String): Int? = activePointerByTrigger[triggerId]

    @Synchronized
    fun activeSessionsSnapshot(): Map<Int, String> =
        activeByPointer.mapValues { it.value.triggerId }

    @Synchronized
    fun onPointerUp(triggerId: String, pointerId: Int): Pair<ReleaseDecision, Long?> {
        val session = activeByPointer.remove(pointerId)
        if (session == null || session.triggerId != triggerId) {
            return ReleaseDecision(shouldScheduleRelease = false, effectiveDelayMs = 0L) to null
        }
        if (activePointerByTrigger[triggerId] == pointerId) {
            activePointerByTrigger.remove(triggerId)
        }
        if (session.releaseMode == ReleaseMode.NONE) {
            return ReleaseDecision(shouldScheduleRelease = false, effectiveDelayMs = 0L) to null
        }

        val currentTime = nowMs()
        val lastFired = lastReleaseDispatchedAtMs[triggerId] ?: 0L
        val elapsedSinceLast = currentTime - lastFired
        val debounce = session.debounceMs.coerceIn(0L, 500L)
        if (lastFired > 0L && elapsedSinceLast < debounce) {
            return ReleaseDecision(
                shouldScheduleRelease = false,
                effectiveDelayMs = 0L,
                debouncedOut = true
            ) to null
        }

        val token = nextToken++
        pendingReleaseTokens[triggerId] = token
        val delayMs = session.releaseDelayMs.coerceIn(0L, 2000L)
        return ReleaseDecision(
            shouldScheduleRelease = true,
            effectiveDelayMs = delayMs
        ) to token
    }

    @Synchronized
    fun onPointerCancel(pointerId: Int): String? {
        val session = activeByPointer.remove(pointerId) ?: return null
        if (activePointerByTrigger[session.triggerId] == pointerId) {
            activePointerByTrigger.remove(session.triggerId)
        }
        pendingReleaseTokens.remove(session.triggerId)
        return session.triggerId
    }

    @Synchronized
    fun consumePendingReleaseToken(triggerId: String, token: Long): Boolean {
        val activeToken = pendingReleaseTokens[triggerId] ?: return false
        if (activeToken != token) return false
        pendingReleaseTokens.remove(triggerId)
        lastReleaseDispatchedAtMs[triggerId] = nowMs()
        return true
    }

    @Synchronized
    fun clearAll() {
        activeByPointer.clear()
        activePointerByTrigger.clear()
        pendingReleaseTokens.clear()
    }
}

/**
 * Non-blocking Input Dispatch Router:
 * - Separate synthetic pointer pools for PASS_THROUGH forwarding (IDs 2..5) vs macro/release actions (IDs 6..13).
 * - Per-trigger async dispatch queues (Channel-backed worker per triggerId) so UI/touch thread never stalls.
 * - Independent AUTO / SHIZUKU_ONLY / ACCESSIBILITY_ONLY routing per trigger.
 * - Shizuku-first keyevent routing to avoid Accessibility key-consumer lag & accidental volume OSDs.
 * - Live status badge telemetry (SHZ / A11Y / ERR + latency ms, queue depth, dropped/cancelled counts).
 */
class InputDispatchRouter(
    private val shizukuDispatcher: ShizukuTouchDispatcher,
    private val accessibilityDispatcher: AccessibilityTouchDispatcher,
    private val dualTouchEngine: DualTouchEngine
) {
    private val routerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private sealed class QueuedTask(val triggerLabel: String, val enqueuedAtNs: Long) {
        class ForwardDown(
            val streamKey: String,
            val x: Float,
            val y: Float,
            val dispatchMode: DispatchEnginePreference,
            label: String
        ) : QueuedTask(label, System.nanoTime())

        class ForwardMove(
            val streamKey: String,
            val x: Float,
            val y: Float,
            val dispatchMode: DispatchEnginePreference,
            label: String
        ) : QueuedTask(label, System.nanoTime())

        class ForwardUp(
            val streamKey: String,
            val x: Float,
            val y: Float,
            val dispatchMode: DispatchEnginePreference,
            label: String
        ) : QueuedTask(label, System.nanoTime())

        class Gesture(
            val action: GestureAction,
            val dispatchMode: DispatchEnginePreference,
            val linkedSim: SimulationWithSteps?,
            val reason: String,
            label: String
        ) : QueuedTask(label, System.nanoTime())

        class KeyPress(
            val keyCode: Int,
            val dispatchMode: DispatchEnginePreference,
            label: String
        ) : QueuedTask(label, System.nanoTime())
    }

    private data class TriggerQueueWorker(
        val channel: Channel<QueuedTask>,
        val depth: AtomicInteger,
        val job: Job
    )

    private val forwardPointerPool = VirtualFingerPool(maxFingers = 4) // offset +2 => IDs 2..5
    private val macroPointerPool = VirtualFingerPool(maxFingers = 8)   // offset +6 => IDs 6..13
    private val triggerWorkers = ConcurrentHashMap<String, TriggerQueueWorker>()
    private val pendingReleaseJobs = ConcurrentHashMap<String, Job>()
    private val pointerCoordinator = PointerReleaseCoordinator()

    private val _routerState = MutableStateFlow(DispatchRouterSnapshot())
    val routerState: StateFlow<DispatchRouterSnapshot> = _routerState.asStateFlow()

    private fun acquireForwardPointerId(streamKey: String): Int =
        FORWARD_POINTER_BASE + forwardPointerPool.acquire(streamKey)

    private fun releaseForwardPointerId(streamKey: String): Int? =
        forwardPointerPool.release(streamKey)?.let { FORWARD_POINTER_BASE + it }

    private fun acquireMacroPointerId(streamKey: String): Int =
        MACRO_POINTER_BASE + macroPointerPool.acquire(streamKey)

    private fun releaseMacroPointerId(streamKey: String) {
        macroPointerPool.release(streamKey)
    }

    private fun getOrCreateWorker(triggerId: String): TriggerQueueWorker {
        return triggerWorkers.computeIfAbsent(triggerId) { id ->
            val channel = Channel<QueuedTask>(capacity = PER_TRIGGER_QUEUE_CAPACITY)
            val depth = AtomicInteger(0)
            val workerJob = routerScope.launch {
                for (task in channel) {
                    val remaining = depth.decrementAndGet().coerceAtLeast(0)
                    updateBadge(id) { it.copy(queueDepth = remaining) }
                    executeTask(id, task, remaining)
                }
            }
            TriggerQueueWorker(channel, depth, workerJob)
        }
    }

    private fun enqueue(triggerId: String, task: QueuedTask): Boolean {
        val worker = getOrCreateWorker(triggerId)
        val result = worker.channel.trySend(task)
        return if (result.isSuccess) {
            val newDepth = worker.depth.incrementAndGet()
            updateBadge(triggerId) { it.copy(queueDepth = newDepth) }
            recomputeTotals()
            true
        } else {
            updateBadge(triggerId) { it.copy(droppedCount = it.droppedCount + 1, lastEventSummary = "Queue full (dropped)") }
            appendLog(
                DispatchRouterLog(
                    timestampMs = System.currentTimeMillis(),
                    triggerLabel = task.triggerLabel,
                    backend = DispatchBackendTag.ERR,
                    eventSummary = "Queue overflow — dropped",
                    latencyMs = 0L,
                    queueDepth = worker.depth.get(),
                    status = "DROPPED"
                )
            )
            recomputeTotals()
            false
        }
    }

    /**
     * Handles ACTION_DOWN / ACTION_POINTER_DOWN for a specific [pointerId] belonging to [trigger].
     *
     * GG Game Space parity:
     * - PASS_THROUGH forwards go DIRECTLY onto Shizuku's single-threaded TouchManager executor
     *   using [MultiTouchFrameTracker], merging seamlessly with every active macro/other finger.
     * - If Shizuku is NOT connected (Accessibility-only mode), we never silently swallow the
     *   touch — on lift we forward the tap/hold through Accessibility to the exact screen (x, y)
     *   so the underlying game button still responds.
     */
    fun onTriggerPointerDown(
        trigger: OverlayTriggerEntity,
        pointerId: Int,
        rawX: Float,
        rawY: Float,
        linkedSim: SimulationWithSteps?
    ) {
        val trigId = trigger.stableTriggerId
        val cancelledPending = pointerCoordinator.onPointerDown(
            PointerReleaseCoordinator.PointerSession(
                triggerId = trigId,
                pointerId = pointerId,
                downAtMs = System.currentTimeMillis(),
                releaseMode = trigger.releaseMode,
                touchPolicy = trigger.touchPolicy,
                debounceMs = trigger.debounceMs,
                releaseDelayMs = trigger.releaseDelayMs
            )
        )
        if (cancelledPending) {
            pendingReleaseJobs.remove(trigId)?.cancel()
            updateBadge(trigId) {
                it.copy(
                    cancelledCount = it.cancelledCount + 1,
                    releaseArmed = false,
                    lastEventSummary = "Release cancelled (re-press)"
                )
            }
            appendLog(
                DispatchRouterLog(
                    timestampMs = System.currentTimeMillis(),
                    triggerLabel = trigger.label,
                    backend = DispatchBackendTag.IDLE,
                    eventSummary = "Pending release cancelled on re-press",
                    latencyMs = 0L,
                    queueDepth = triggerWorkers[trigId]?.depth?.get() ?: 0,
                    status = "CANCELLED"
                )
            )
        }

        updateBadge(trigId) {
            it.copy(
                isHeld = true,
                releaseArmed = trigger.releaseMode != ReleaseMode.NONE,
                activePointerId = pointerId
            )
        }
        syncPointerSnapshots()

        // 1. PASS_THROUGH live forwarded pointer stream (unified multi-touch pool IDs 2..5)
        if (trigger.touchPolicy == TouchPolicy.PASS_THROUGH) {
            val streamKey = "fwd_${trigId}_$pointerId"
            val canUseShizuku = trigger.dispatchMode != DispatchEnginePreference.ACCESSIBILITY_ONLY && shizukuDispatcher.isReady()
            if (canUseShizuku) {
                val pid = acquireForwardPointerId(streamKey)
                syncPointerSnapshots()
                shizukuDispatcher.forwardPointerDownAsync(pid, rawX, rawY) { ok, latMs ->
                    val backend = if (ok) DispatchBackendTag.SHZ else DispatchBackendTag.ERR
                    updateBadge(trigId) {
                        it.copy(
                            backend = backend,
                            lastLatencyMs = latMs,
                            lastEventSummary = if (ok) "FWD DOWN p#$pid" else "FWD ERR p#$pid"
                        )
                    }
                    if (!ok) {
                        releaseForwardPointerId(streamKey)
                        syncPointerSnapshots()
                    }
                }
            } else {
                // Accessibility-only mode: remember down timestamp/pos via badge; tap-through fires on UP
                // so the game button beneath this trigger still gets pressed instead of being swallowed.
                updateBadge(trigId) {
                    it.copy(
                        backend = if (accessibilityDispatcher.isReady()) DispatchBackendTag.A11Y else DispatchBackendTag.ERR,
                        lastEventSummary = if (accessibilityDispatcher.isReady()) "A11Y PASS armed" else "NO SHZ/A11Y"
                    )
                }
            }
        }

        // 2. Independent per-trigger press action (if configured)
        val pressAction = trigger.pressAction
        if (pressAction != null) {
            enqueue(
                trigId,
                QueuedTask.Gesture(
                    action = pressAction,
                    dispatchMode = trigger.dispatchMode,
                    linkedSim = linkedSim,
                    reason = "PRESS",
                    label = trigger.label
                )
            )
        } else if (trigger.touchPolicy == TouchPolicy.BLOCK_TOUCH && linkedSim != null && trigger.releaseMode == ReleaseMode.NONE) {
            enqueue(
                trigId,
                QueuedTask.Gesture(
                    action = GestureAction(type = GestureActionType.MACRO, macroId = linkedSim.sequence.id),
                    dispatchMode = trigger.dispatchMode,
                    linkedSim = linkedSim,
                    reason = "PRESS_MACRO",
                    label = trigger.label
                )
            )
        }
    }

    fun onTriggerPointerMove(
        trigger: OverlayTriggerEntity,
        pointerId: Int,
        rawX: Float,
        rawY: Float
    ) {
        if (trigger.touchPolicy != TouchPolicy.PASS_THROUGH) return
        if (trigger.dispatchMode == DispatchEnginePreference.ACCESSIBILITY_ONLY || !shizukuDispatcher.isReady()) return
        val trigId = trigger.stableTriggerId
        val streamKey = "fwd_${trigId}_$pointerId"
        val pid = forwardPointerPool.peek(streamKey)?.let { FORWARD_POINTER_BASE + it } ?: return
        shizukuDispatcher.forwardPointerMoveAsync(pid, rawX, rawY)
    }

    fun onTriggerPointerUp(
        trigger: OverlayTriggerEntity,
        pointerId: Int,
        rawX: Float,
        rawY: Float,
        linkedSim: SimulationWithSteps?
    ) {
        val trigId = trigger.stableTriggerId
        if (trigger.touchPolicy == TouchPolicy.PASS_THROUGH) {
            val streamKey = "fwd_${trigId}_$pointerId"
            val shizukuPid = releaseForwardPointerId(streamKey)
            if (shizukuPid != null) {
                shizukuDispatcher.forwardPointerUpAsync(shizukuPid, rawX, rawY)
                syncPointerSnapshots()
            } else if (accessibilityDispatcher.isReady() && trigger.dispatchMode != DispatchEnginePreference.SHIZUKU_ONLY) {
                // Accessibility-only pass-through fallback: tap exact raw screen coordinates so underlying game receives it
                enqueue(
                    trigId,
                    QueuedTask.Gesture(
                        action = GestureAction(
                            type = GestureActionType.TAP,
                            x = rawX,
                            y = rawY,
                            durationMs = 28L
                        ),
                        dispatchMode = DispatchEnginePreference.ACCESSIBILITY_ONLY,
                        linkedSim = null,
                        reason = "PASS_TAP",
                        label = trigger.label
                    )
                )
            }
        }

        val (decision, token) = pointerCoordinator.onPointerUp(trigId, pointerId)
        updateBadge(trigId) {
            it.copy(
                isHeld = pointerCoordinator.isTriggerHeld(trigId),
                activePointerId = pointerCoordinator.activePointerIdFor(trigId),
                releaseArmed = decision.shouldScheduleRelease
            )
        }
        syncPointerSnapshots()

        if (decision.debouncedOut) {
            updateBadge(trigId) {
                it.copy(
                    droppedCount = it.droppedCount + 1,
                    lastEventSummary = "Release debounced"
                )
            }
            appendLog(
                DispatchRouterLog(
                    timestampMs = System.currentTimeMillis(),
                    triggerLabel = trigger.label,
                    backend = DispatchBackendTag.IDLE,
                    eventSummary = "Release skipped (debounce ${trigger.debounceMs}ms)",
                    latencyMs = 0L,
                    queueDepth = triggerWorkers[trigId]?.depth?.get() ?: 0,
                    status = "DROPPED"
                )
            )
            recomputeTotals()
            return
        }

        if (decision.shouldScheduleRelease && token != null) {
            val resolvedReleaseAction = resolveReleaseAction(trigger, linkedSim)
            if (resolvedReleaseAction == null) {
                pointerCoordinator.consumePendingReleaseToken(trigId, token)
                updateBadge(trigId) { it.copy(releaseArmed = false) }
                return
            }
            pendingReleaseJobs.remove(trigId)?.cancel()
            pendingReleaseJobs[trigId] = routerScope.launch {
                if (decision.effectiveDelayMs > 0L) {
                    delay(decision.effectiveDelayMs)
                }
                if (!pointerCoordinator.consumePendingReleaseToken(trigId, token)) {
                    return@launch
                }
                updateBadge(trigId) { it.copy(releaseArmed = false) }
                enqueue(
                    trigId,
                    QueuedTask.Gesture(
                        action = resolvedReleaseAction,
                        dispatchMode = trigger.dispatchMode,
                        linkedSim = linkedSim,
                        reason = trigger.releaseMode.shortCode,
                        label = trigger.label
                    )
                )
            }
        }
    }

    fun onTriggerPointerCancel(trigger: OverlayTriggerEntity, pointerId: Int, rawX: Float, rawY: Float) {
        val trigId = trigger.stableTriggerId
        if (trigger.touchPolicy == TouchPolicy.PASS_THROUGH) {
            val streamKey = "fwd_${trigId}_$pointerId"
            val shizukuPid = releaseForwardPointerId(streamKey)
            if (shizukuPid != null) {
                shizukuDispatcher.forwardPointerUpAsync(shizukuPid, rawX, rawY)
            }
        }
        pointerCoordinator.onPointerCancel(pointerId)
        pendingReleaseJobs.remove(trigId)?.cancel()
        updateBadge(trigId) {
            it.copy(
                isHeld = false,
                releaseArmed = false,
                activePointerId = null,
                cancelledCount = it.cancelledCount + 1,
                lastEventSummary = "Pointer cancelled"
            )
        }
        syncPointerSnapshots()
        recomputeTotals()
    }

    /**
     * Dispatches a hardware key event asynchronously via Shizuku first (avoiding Accessibility
     * key-consumer lag and accidental volume OSD popups).
     */
    fun dispatchKeyAsync(
        trigger: OverlayTriggerEntity,
        keyCode: Int
    ) {
        enqueue(
            trigger.stableTriggerId,
            QueuedTask.KeyPress(
                keyCode = keyCode,
                dispatchMode = trigger.dispatchMode,
                label = trigger.label
            )
        )
    }

    /**
     * Used by the Multi-Touch & Release Lab to run a simulated switch tap on a separate
     * synthetic pointer ID and observe exact backend/latency/queue telemetry.
     */
    fun dispatchLabTestAction(
        triggerId: String,
        label: String,
        action: GestureAction,
        dispatchMode: DispatchEnginePreference,
        reason: String
    ) {
        enqueue(
            triggerId,
            QueuedTask.Gesture(
                action = action,
                dispatchMode = dispatchMode,
                linkedSim = null,
                reason = reason,
                label = label
            )
        )
    }

    fun releaseAll() {
        pendingReleaseJobs.values.forEach { it.cancel() }
        pendingReleaseJobs.clear()
        pointerCoordinator.clearAll()
        forwardPointerPool.clearAll()
        macroPointerPool.clearAll()
        dualTouchEngine.releaseAllTouches()
        _routerState.update { state ->
            state.copy(
                activeForwardPointerIds = emptySet(),
                activeMacroPointerIds = emptySet(),
                activePhysicalBindings = emptyMap(),
                badgesByTriggerId = state.badgesByTriggerId.mapValues { (_, badge) ->
                    badge.copy(isHeld = false, releaseArmed = false, activePointerId = null, queueDepth = 0)
                },
                totalQueueDepth = 0
            )
        }
    }

    private fun resolveReleaseAction(
        trigger: OverlayTriggerEntity,
        linkedSim: SimulationWithSteps?
    ): GestureAction? {
        return when (trigger.releaseMode) {
            ReleaseMode.NONE -> null
            ReleaseMode.CLICK_AFTER_RELEASE -> trigger.releaseAction ?: GestureAction(
                type = GestureActionType.TAP,
                x = trigger.xPos.toFloat(),
                y = trigger.yPos.toFloat(),
                durationMs = 35L
            )
            ReleaseMode.SWIPE_AFTER_RELEASE -> trigger.releaseAction ?: GestureAction(
                type = GestureActionType.SWIPE,
                x = trigger.xPos.toFloat(),
                y = trigger.yPos.toFloat(),
                endX = trigger.xPos + 160f,
                endY = trigger.yPos.toFloat(),
                durationMs = 110L
            )
            ReleaseMode.MACRO_ON_RELEASE -> when {
                linkedSim != null -> GestureAction(type = GestureActionType.MACRO, macroId = linkedSim.sequence.id)
                trigger.releaseAction != null -> trigger.releaseAction
                else -> null
            }
        }
    }

    private fun selectCandidates(mode: DispatchEnginePreference): List<TouchDispatcher> {
        return when (mode) {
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

    private suspend fun executeTask(triggerId: String, task: QueuedTask, remainingDepth: Int) {
        val startNs = System.nanoTime()
        when (task) {
            is QueuedTask.ForwardDown -> {
                val pid = acquireForwardPointerId(task.streamKey)
                syncPointerSnapshots()
                val ok = if (task.dispatchMode != DispatchEnginePreference.ACCESSIBILITY_ONLY && shizukuDispatcher.isReady()) {
                    shizukuDispatcher.forwardPointerDown(pid, task.x, task.y)
                } else {
                    false
                }
                val latMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                val backend = when {
                    ok -> DispatchBackendTag.SHZ
                    shizukuDispatcher.isReady() -> DispatchBackendTag.ERR
                    else -> DispatchBackendTag.A11Y
                }
                updateBadge(triggerId) {
                    it.copy(
                        backend = backend,
                        lastLatencyMs = latMs,
                        lastEventSummary = if (ok) "FWD DOWN p#$pid" else "FWD observer only"
                    )
                }
            }
            is QueuedTask.ForwardMove -> {
                val pid = forwardPointerPool.peek(task.streamKey)?.let { FORWARD_POINTER_BASE + it } ?: return
                if (shizukuDispatcher.isReady() && task.dispatchMode != DispatchEnginePreference.ACCESSIBILITY_ONLY) {
                    shizukuDispatcher.forwardPointerMove(pid, task.x, task.y)
                }
            }
            is QueuedTask.ForwardUp -> {
                val pid = releaseForwardPointerId(task.streamKey)
                if (pid != null && shizukuDispatcher.isReady() && task.dispatchMode != DispatchEnginePreference.ACCESSIBILITY_ONLY) {
                    shizukuDispatcher.forwardPointerUp(pid, task.x, task.y)
                }
                syncPointerSnapshots()
            }
            is QueuedTask.KeyPress -> {
                val useShizuku = task.dispatchMode != DispatchEnginePreference.ACCESSIBILITY_ONLY && shizukuDispatcher.isReady()
                val ok = if (useShizuku) shizukuDispatcher.dispatchKeyEvent(task.keyCode) else false
                val latMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                val backend = if (ok) DispatchBackendTag.SHZ else DispatchBackendTag.ERR
                updateBadge(triggerId) {
                    it.copy(
                        backend = backend,
                        lastLatencyMs = latMs,
                        lastEventSummary = "KEY ${task.keyCode}"
                    )
                }
                appendLog(
                    DispatchRouterLog(
                        timestampMs = System.currentTimeMillis(),
                        triggerLabel = task.triggerLabel,
                        backend = backend,
                        eventSummary = "KeyEvent ${task.keyCode}",
                        latencyMs = latMs,
                        queueDepth = remainingDepth,
                        status = if (ok) "OK" else "ERROR"
                    )
                )
            }
            is QueuedTask.Gesture -> {
                val candidates = selectCandidates(task.dispatchMode)
                val macroStreamKey = "macro_${triggerId}_${System.nanoTime()}"
                val pid = acquireMacroPointerId(macroStreamKey)
                syncPointerSnapshots()
                var usedBackend = DispatchBackendTag.ERR
                var success = false
                var usedFallback = false
                try {
                    if (task.action.type == GestureActionType.MACRO && task.linkedSim != null) {
                        dualTouchEngine.executeSequenceOnce("router_$triggerId", task.linkedSim)
                        usedBackend = if (shizukuDispatcher.isReady() && task.dispatchMode != DispatchEnginePreference.ACCESSIBILITY_ONLY) {
                            DispatchBackendTag.SHZ
                        } else if (accessibilityDispatcher.isReady() && task.dispatchMode != DispatchEnginePreference.SHIZUKU_ONLY) {
                            DispatchBackendTag.A11Y
                        } else {
                            DispatchBackendTag.ERR
                        }
                        success = usedBackend != DispatchBackendTag.ERR
                    } else {
                        candidates.forEachIndexed { idx, dispatcher ->
                            val ok = when (task.action.type) {
                                GestureActionType.TAP -> dispatcher.dispatchTap(
                                    x = task.action.x,
                                    y = task.action.y,
                                    durationMs = task.action.durationMs,
                                    pointerId = pid
                                )
                                GestureActionType.SWIPE -> dispatcher.dispatchLinearSwipe(
                                    x1 = task.action.x,
                                    y1 = task.action.y,
                                    x2 = task.action.endX,
                                    y2 = task.action.endY,
                                    durationMs = task.action.durationMs,
                                    pointerId = pid
                                )
                                GestureActionType.MACRO -> false
                            }
                            if (ok) {
                                success = true
                                usedFallback = idx > 0
                                usedBackend = if (dispatcher.engineType == ActiveEngineType.SHIZUKU_BINDER) {
                                    DispatchBackendTag.SHZ
                                } else {
                                    DispatchBackendTag.A11Y
                                }
                                return@forEachIndexed
                            }
                        }
                    }
                } finally {
                    releaseMacroPointerId(macroStreamKey)
                    syncPointerSnapshots()
                }

                val latMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                updateBadge(triggerId) {
                    it.copy(
                        backend = usedBackend,
                        lastLatencyMs = latMs,
                        lastEventSummary = "${task.reason} ${task.action.type.label}"
                    )
                }
                appendLog(
                    DispatchRouterLog(
                        timestampMs = System.currentTimeMillis(),
                        triggerLabel = task.triggerLabel,
                        backend = usedBackend,
                        eventSummary = "${task.reason} ${task.action.type.label} (${task.action.x.toInt()}, ${task.action.y.toInt()}) p#$pid",
                        latencyMs = latMs,
                        queueDepth = remainingDepth,
                        status = when {
                            usedFallback -> "FALLBACK"
                            success -> "OK"
                            else -> "ERROR"
                        }
                    )
                )
            }
        }
        recomputeTotals()
    }

    private fun updateBadge(triggerId: String, transform: (TriggerDispatchBadge) -> TriggerDispatchBadge) {
        _routerState.update { state ->
            val current = state.badgesByTriggerId[triggerId] ?: TriggerDispatchBadge(triggerId = triggerId)
            val updated = transform(current)
            state.copy(badgesByTriggerId = state.badgesByTriggerId + (triggerId to updated))
        }
    }

    private fun appendLog(entry: DispatchRouterLog) {
        _routerState.update { state ->
            state.copy(recentLogs = (listOf(entry) + state.recentLogs).take(32))
        }
    }

    private fun syncPointerSnapshots() {
        val fwd = forwardPointerPool.activeIdsSnapshot().map { FORWARD_POINTER_BASE + it }.toSet()
        val mac = macroPointerPool.activeIdsSnapshot().map { MACRO_POINTER_BASE + it }.toSet()
        val phys = pointerCoordinator.activeSessionsSnapshot()
        _routerState.update {
            it.copy(
                activeForwardPointerIds = fwd,
                activeMacroPointerIds = mac,
                activePhysicalBindings = phys
            )
        }
    }

    private fun recomputeTotals() {
        _routerState.update { state ->
            state.copy(
                totalQueueDepth = state.badgesByTriggerId.values.sumOf { it.queueDepth },
                totalDropped = state.badgesByTriggerId.values.sumOf { it.droppedCount },
                totalCancelled = state.badgesByTriggerId.values.sumOf { it.cancelledCount }
            )
        }
    }

    companion object {
        const val FORWARD_POINTER_BASE = 2 // IDs 2..5 for PASS_THROUGH live forwarding
        const val MACRO_POINTER_BASE = 6   // IDs 6..13 for independent macro/release gestures
        const val PER_TRIGGER_QUEUE_CAPACITY = 24
    }
}

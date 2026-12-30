package com.example.engine

import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import com.example.data.GestureStepEntity
import com.example.data.GestureStepType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.lang.reflect.Method
import java.util.TreeMap
import java.util.concurrent.Executors

// [BLOCK: PERMISSION_AND_BACKEND_MANAGER]
/**
 * Pure Kotlin unified multi-touch frame tracker modeled after GG Game Space's
 * TouchManager (`fingerIdSet` sorted set, max 10 concurrent virtual pointers).
 *
 * Why this fixes multi-touch glitches:
 * Android's InputDispatcher cancels EVERY active injected finger if a new event arrives with
 * `ACTION_DOWN` and `pointerCount == 1`. This tracker merges ALL concurrent virtual pointers
 * into a single coherent MotionEvent frame:
 *  - 1st finger down  -> ACTION_DOWN (pointerCount = 1)
 *  - 2nd+ finger down -> ACTION_POINTER_DOWN | (idx << 8) with ALL active pointers
 *  - move             -> ACTION_MOVE with ALL active pointers
 *  - non-last up      -> ACTION_POINTER_UP | (idx << 8) with ALL active pointers
 *  - last finger up   -> ACTION_UP (pointerCount = 1)
 */
class MultiTouchFrameTracker {

    data class PointerSnapshot(
        val pointerId: Int,
        val x: Float,
        val y: Float,
        val pressure: Float = 1.0f,
        val size: Float = 1.0f
    )

    data class TouchFrame(
        val downTime: Long,
        val eventTime: Long,
        val action: Int,
        val pointers: List<PointerSnapshot>
    ) {
        val actionMasked: Int get() = action and ACTION_MASK
        val actionIndex: Int get() = (action and ACTION_POINTER_INDEX_MASK) shr ACTION_POINTER_INDEX_SHIFT
    }

    private val active = TreeMap<Int, PointerSnapshot>()
    private var currentDownTime: Long = 0L

    @Synchronized
    fun activeCount(): Int = active.size

    @Synchronized
    fun activePointerIds(): Set<Int> = active.keys.toSet()

    @Synchronized
    fun pointerDown(pointerId: Int, x: Float, y: Float, eventTime: Long): TouchFrame {
        val safeId = pointerId.coerceIn(0, MAX_POINTER_ID)
        val wasEmpty = active.isEmpty()
        if (wasEmpty) {
            currentDownTime = eventTime
        }
        val wasAlreadyDown = active.containsKey(safeId)
        active[safeId] = PointerSnapshot(safeId, x, y)
        val list = active.values.toList()
        val idx = list.indexOfFirst { it.pointerId == safeId }.coerceAtLeast(0)
        val action = when {
            wasEmpty -> ACTION_DOWN
            wasAlreadyDown -> ACTION_MOVE
            else -> ACTION_POINTER_DOWN or (idx shl ACTION_POINTER_INDEX_SHIFT)
        }
        return TouchFrame(
            downTime = currentDownTime,
            eventTime = eventTime,
            action = action,
            pointers = list
        )
    }

    @Synchronized
    fun pointerMove(pointerId: Int, x: Float, y: Float, eventTime: Long): TouchFrame? {
        val safeId = pointerId.coerceIn(0, MAX_POINTER_ID)
        val prev = active[safeId] ?: return null
        active[safeId] = prev.copy(x = x, y = y)
        return TouchFrame(
            downTime = currentDownTime,
            eventTime = eventTime,
            action = ACTION_MOVE,
            pointers = active.values.toList()
        )
    }

    @Synchronized
    fun pointerUp(pointerId: Int, x: Float, y: Float, eventTime: Long): TouchFrame? {
        val safeId = pointerId.coerceIn(0, MAX_POINTER_ID)
        val prev = active[safeId] ?: return null
        active[safeId] = prev.copy(x = x, y = y)
        val listBeforeRemove = active.values.toList()
        val idx = listBeforeRemove.indexOfFirst { it.pointerId == safeId }.coerceAtLeast(0)
        val action = if (listBeforeRemove.size == 1) {
            ACTION_UP
        } else {
            ACTION_POINTER_UP or (idx shl ACTION_POINTER_INDEX_SHIFT)
        }
        val frame = TouchFrame(
            downTime = currentDownTime,
            eventTime = eventTime,
            action = action,
            pointers = listBeforeRemove
        )
        active.remove(safeId)
        if (active.isEmpty()) {
            currentDownTime = 0L
        }
        return frame
    }

    @Synchronized
    fun releaseAll(eventTime: Long): List<TouchFrame> {
        if (active.isEmpty()) return emptyList()
        val frames = mutableListOf<TouchFrame>()
        val ids = active.keys.toList().reversed()
        for (id in ids) {
            val snap = active[id] ?: continue
            pointerUp(id, snap.x, snap.y, eventTime)?.let { frames.add(it) }
        }
        return frames
    }

    companion object {
        // Constants match android.view.MotionEvent exactly so JVM unit tests run without Robolectric
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_MOVE = 2
        const val ACTION_POINTER_DOWN = 5
        const val ACTION_POINTER_UP = 6
        const val ACTION_MASK = 0xFF
        const val ACTION_POINTER_INDEX_MASK = 0xFF00
        const val ACTION_POINTER_INDEX_SHIFT = 8
        const val MAX_POINTER_ID = 15
    }
}

/**
 * Low-latency unified multi-touch & key injection via Shizuku Binder IPC wrapping
 * android.hardware.input.IInputManager.
 *
 * Uses a single-threaded executor (`touchExecutor`, mirroring GG Game Space's
 * `notifyTouchGeneratedThreadPool`) and [MultiTouchFrameTracker] so concurrent pass-through
 * holds, swipes, and release macros NEVER cancel each other's active pointer streams.
 */
class ShizukuTouchDispatcher : TouchDispatcher {

    override val engineType: ActiveEngineType = ActiveEngineType.SHIZUKU_BINDER

    @Volatile
    private var cachedInputManager: Any? = null

    @Volatile
    private var cachedInjectMethod: Method? = null

    private val frameTracker = MultiTouchFrameTracker()
    private val touchExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "GGTouchManagerPool").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
        }
    }

    override fun isReady(): Boolean {
        return try {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    override fun forceReleaseAllPointers() {
        touchExecutor.execute {
            val frames = frameTracker.releaseAll(SystemClock.uptimeMillis())
            frames.forEach { injectFrameSync(it) }
        }
    }

    /**
     * Live GG-style pass-through forwarding stream serialized onto the single TouchManager thread.
     * Merges seamlessly with any active macro/release pointer IDs in the same MotionEvent frame.
     */
    fun forwardPointerDownAsync(pointerId: Int, x: Float, y: Float, onResult: ((Boolean, Long) -> Unit)? = null) {
        val startNs = System.nanoTime()
        touchExecutor.execute {
            if (!isReady()) {
                onResult?.invoke(false, 0L)
                return@execute
            }
            val frame = frameTracker.pointerDown(pointerId, x, y, SystemClock.uptimeMillis())
            val ok = injectFrameSync(frame)
            if (!ok) {
                frameTracker.pointerUp(pointerId, x, y, SystemClock.uptimeMillis())
            }
            val latMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            onResult?.invoke(ok, latMs)
        }
    }

    fun forwardPointerMoveAsync(pointerId: Int, x: Float, y: Float) {
        touchExecutor.execute {
            if (!isReady()) return@execute
            val frame = frameTracker.pointerMove(pointerId, x, y, SystemClock.uptimeMillis()) ?: return@execute
            injectFrameSync(frame)
        }
    }

    fun forwardPointerUpAsync(pointerId: Int, x: Float, y: Float, onResult: ((Boolean, Long) -> Unit)? = null) {
        val startNs = System.nanoTime()
        touchExecutor.execute {
            if (!isReady()) {
                frameTracker.pointerUp(pointerId, x, y, SystemClock.uptimeMillis())
                onResult?.invoke(false, 0L)
                return@execute
            }
            val frame = frameTracker.pointerUp(pointerId, x, y, SystemClock.uptimeMillis())
            val ok = if (frame != null) injectFrameSync(frame) else false
            val latMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            onResult?.invoke(ok, latMs)
        }
    }

    // Synchronous wrappers kept for callers already running inside a background worker coroutine
    fun forwardPointerDown(pointerId: Int, x: Float, y: Float): Boolean {
        if (!isReady()) return false
        return runOnTouchThread {
            val frame = frameTracker.pointerDown(pointerId, x, y, SystemClock.uptimeMillis())
            val ok = injectFrameSync(frame)
            if (!ok) {
                frameTracker.pointerUp(pointerId, x, y, SystemClock.uptimeMillis())
            }
            ok
        }
    }

    fun forwardPointerMove(pointerId: Int, x: Float, y: Float): Boolean {
        if (!isReady()) return false
        return runOnTouchThread {
            val frame = frameTracker.pointerMove(pointerId, x, y, SystemClock.uptimeMillis()) ?: return@runOnTouchThread false
            injectFrameSync(frame)
        }
    }

    fun forwardPointerUp(pointerId: Int, x: Float, y: Float): Boolean {
        return runOnTouchThread {
            val frame = frameTracker.pointerUp(pointerId, x, y, SystemClock.uptimeMillis()) ?: return@runOnTouchThread false
            injectFrameSync(frame)
        }
    }

    private fun runOnTouchThread(block: () -> Boolean): Boolean {
        return runCatching {
            touchExecutor.submit(block).get()
        }.getOrDefault(false)
    }

    /**
     * Routes hardware/key events via Shizuku IInputManager binder first, falling back to
     * `input keyevent` shell via Shizuku reflection to avoid Accessibility key-consumer lag.
     */
    fun dispatchKeyEvent(keyCode: Int): Boolean {
        if (!isReady()) return false
        val (manager, method) = ensureInputManager() ?: return dispatchKeyEventViaShell(keyCode)
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
        val up = KeyEvent(now, now + 8L, KeyEvent.ACTION_UP, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
        val binderOk = runCatching {
            val dOk = (method.invoke(manager, down, 0) as? Boolean) ?: true
            val uOk = (method.invoke(manager, up, 0) as? Boolean) ?: true
            dOk && uOk
        }.getOrDefault(false)
        return if (binderOk) true else dispatchKeyEventViaShell(keyCode)
    }

    private fun dispatchKeyEventViaShell(keyCode: Int): Boolean {
        return runCatching {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
            val process = method.invoke(
                null,
                arrayOf("input", "keyevent", keyCode.toString()),
                null,
                null
            ) as? Process ?: return@runCatching false
            process.waitFor() == 0
        }.getOrDefault(false)
    }

    @SuppressLint("PrivateApi")
    private fun ensureInputManager(): Pair<Any, Method>? {
        val existingManager = cachedInputManager
        val existingMethod = cachedInjectMethod
        if (existingManager != null && existingMethod != null) {
            return existingManager to existingMethod
        }
        return runCatching {
            val rawBinder: IBinder = SystemServiceHelper.getSystemService("input")
                ?: return null
            val wrappedBinder = ShizukuBinderWrapper(rawBinder)
            val stubClass = Class.forName("android.hardware.input.IInputManager\$Stub")
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
            val manager = asInterface.invoke(null, wrappedBinder) ?: return null
            val injectMethod = manager.javaClass.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            cachedInputManager = manager
            cachedInjectMethod = injectMethod
            manager to injectMethod
        }.getOrNull()
    }

    private fun injectFrameSync(frame: MultiTouchFrameTracker.TouchFrame): Boolean {
        if (frame.pointers.isEmpty()) return false
        val (manager, method) = ensureInputManager() ?: return false
        val count = frame.pointers.size
        val props = Array(count) { i ->
            MotionEvent.PointerProperties().apply {
                id = frame.pointers[i].pointerId
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(count) { i ->
            val p = frame.pointers[i]
            MotionEvent.PointerCoords().apply {
                x = p.x
                y = p.y
                pressure = p.pressure
                size = p.size
            }
        }
        val event = MotionEvent.obtain(
            frame.downTime,
            frame.eventTime,
            frame.action,
            count,
            props,
            coords,
            0,
            0,
            1.0f,
            1.0f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0
        )
        return try {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            // Mode 0 = INJECT_INPUT_EVENT_MODE_ASYNC for zero-stall gaming performance
            val result = method.invoke(manager, event, 0)
            (result as? Boolean) ?: true
        } catch (_: Throwable) {
            cachedInputManager = null
            cachedInjectMethod = null
            false
        } finally {
            event.recycle()
        }
    }

    override suspend fun dispatchTap(x: Float, y: Float, durationMs: Long, pointerId: Int): Boolean {
        if (!isReady()) return false
        if (!forwardPointerDown(pointerId, x, y)) {
            return false
        }
        try {
            val holdMs = durationMs.coerceIn(12L, 400L)
            delay(holdMs)
            return true
        } finally {
            withContext(NonCancellable) {
                forwardPointerUp(pointerId, x, y)
            }
        }
    }

    override suspend fun dispatchTapAndHold(
        x: Float,
        y: Float,
        pointerId: Int,
        holdSignal: CompletableDeferred<Unit>
    ): Boolean {
        if (!isReady()) return false
        if (!forwardPointerDown(pointerId, x, y)) {
            return false
        }
        try {
            while (!holdSignal.isCompleted && currentCoroutineContext().isActive) {
                withTimeoutOrNull(220L) { holdSignal.await() }
                if (!holdSignal.isCompleted && currentCoroutineContext().isActive) {
                    if (!forwardPointerMove(pointerId, x, y)) {
                        return false
                    }
                }
            }
            return true
        } finally {
            withContext(NonCancellable) {
                forwardPointerUp(pointerId, x, y)
            }
        }
    }

    override suspend fun dispatchLinearSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
        pointerId: Int
    ): Boolean {
        if (!isReady()) return false
        val safeDuration = durationMs.coerceIn(20L, 10_000L)
        val steps = (safeDuration / 8L).toInt().coerceIn(6, 90)
        val startMono = SystemClock.elapsedRealtime()
        var currentX = x1
        var currentY = y1

        if (!forwardPointerDown(pointerId, x1, y1)) {
            return false
        }

        try {
            for (i in 1 until steps) {
                val t = i.toFloat() / steps.toFloat()
                val curX = x1 + (x2 - x1) * t
                val curY = y1 + (y2 - y1) * t
                currentX = curX
                currentY = curY
                val targetTime = startMono + (safeDuration * t).toLong()
                val wait = targetTime - SystemClock.elapsedRealtime()
                if (wait > 0) delay(wait)

                if (!forwardPointerMove(pointerId, curX, curY)) {
                    return false
                }
            }
            val endWait = (startMono + safeDuration) - SystemClock.elapsedRealtime()
            if (endWait > 0) delay(endWait)
            currentX = x2
            currentY = y2
            return true
        } finally {
            withContext(NonCancellable) {
                forwardPointerUp(pointerId, currentX, currentY)
            }
        }
    }

    override suspend fun dispatchBezierSwipe(step: GestureStepEntity, pointerId: Int): Boolean {
        if (!isReady()) return false
        val safeDuration = step.durationMs.coerceIn(20L, 10_000L)
        val samples = (safeDuration / 8L).toInt().coerceIn(8, 110)
        val startMono = SystemClock.elapsedRealtime()
        var currentX = step.startX
        var currentY = step.startY

        if (!forwardPointerDown(pointerId, step.startX, step.startY)) {
            return false
        }

        try {
            for (i in 1 until samples) {
                val t = i.toFloat() / samples.toFloat()
                val (curX, curY) = BezierMath.cubicPoint(
                    t = t,
                    p0x = step.startX,
                    p0y = step.startY,
                    p1x = step.controlX1,
                    p1y = step.controlY1,
                    p2x = step.controlX2,
                    p2y = step.controlY2,
                    p3x = step.endX,
                    p3y = step.endY
                )
                currentX = curX
                currentY = curY
                val targetTime = startMono + (safeDuration * t).toLong()
                val wait = targetTime - SystemClock.elapsedRealtime()
                if (wait > 0) delay(wait)

                if (!forwardPointerMove(pointerId, curX, curY)) {
                    return false
                }
            }
            val endWait = (startMono + safeDuration) - SystemClock.elapsedRealtime()
            if (endWait > 0) delay(endWait)
            currentX = step.endX
            currentY = step.endY
            return true
        } finally {
            withContext(NonCancellable) {
                forwardPointerUp(pointerId, currentX, currentY)
            }
        }
    }

    override suspend fun dispatchSwipeAndHold(
        step: GestureStepEntity,
        pointerId: Int,
        holdSignal: CompletableDeferred<Unit>
    ): Boolean {
        if (!isReady()) return false
        val safeDuration = step.durationMs.coerceIn(20L, 10_000L)
        val samples = (safeDuration / 8L).toInt().coerceIn(8, 110)
        val startMono = SystemClock.elapsedRealtime()
        var currentX = step.startX
        var currentY = step.startY

        if (!forwardPointerDown(pointerId, step.startX, step.startY)) {
            return false
        }

        try {
            for (i in 1..samples) {
                if (holdSignal.isCompleted || !currentCoroutineContext().isActive) break
                val t = i.toFloat() / samples.toFloat()
                val (curX, curY) = if (step.stepType == GestureStepType.BEZIER_SWIPE) {
                    BezierMath.cubicPoint(
                        t = t,
                        p0x = step.startX,
                        p0y = step.startY,
                        p1x = step.controlX1,
                        p1y = step.controlY1,
                        p2x = step.controlX2,
                        p2y = step.controlY2,
                        p3x = step.endX,
                        p3y = step.endY
                    )
                } else {
                    (step.startX + (step.endX - step.startX) * t) to
                        (step.startY + (step.endY - step.startY) * t)
                }
                currentX = curX
                currentY = curY
                val targetTime = startMono + (safeDuration * t).toLong()
                val wait = targetTime - SystemClock.elapsedRealtime()
                if (wait > 0) delay(wait)

                if (!forwardPointerMove(pointerId, curX, curY)) {
                    return false
                }
            }

            while (!holdSignal.isCompleted && currentCoroutineContext().isActive) {
                withTimeoutOrNull(220L) { holdSignal.await() }
                if (!holdSignal.isCompleted && currentCoroutineContext().isActive) {
                    if (!forwardPointerMove(pointerId, currentX, currentY)) {
                        return false
                    }
                }
            }
            return true
        } finally {
            withContext(NonCancellable) {
                forwardPointerUp(pointerId, currentX, currentY)
            }
        }
    }
}

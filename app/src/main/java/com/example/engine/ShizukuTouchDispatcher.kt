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
import java.util.concurrent.ConcurrentHashMap

// [BLOCK: PERMISSION_AND_BACKEND_MANAGER]
/**
 * Low-latency touch & key injection via Shizuku Binder IPC wrapping android.hardware.input.IInputManager.
 * Tracks every active virtual pointer ID in a ConcurrentHashMap so crashes, binder drops, or
 * panic releases always lift stuck pointers cleanly.
 */
class ShizukuTouchDispatcher : TouchDispatcher {

    override val engineType: ActiveEngineType = ActiveEngineType.SHIZUKU_BINDER

    @Volatile
    private var cachedInputManager: Any? = null

    @Volatile
    private var cachedInjectMethod: Method? = null

    private data class DownPointerState(
        val downTime: Long,
        var x: Float,
        var y: Float
    )

    private val activePointers = ConcurrentHashMap<Int, DownPointerState>()

    override fun isReady(): Boolean {
        return try {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    override fun forceReleaseAllPointers() {
        val entries = activePointers.entries.toList()
        entries.forEach { (pid, state) ->
            activePointers.remove(pid)
            runCatching {
                injectEvent(
                    buildPointerMotionEvent(
                        downTime = state.downTime,
                        eventTime = SystemClock.uptimeMillis(),
                        action = MotionEvent.ACTION_UP,
                        x = state.x,
                        y = state.y,
                        pointerId = pid
                    )
                )
            }
        }
    }

    /**
     * Live pass-through forwarding stream (separate synthetic pointer ID from macros and user fingers).
     * Never blocks the UI/touch thread when called from a worker queue.
     */
    fun forwardPointerDown(pointerId: Int, x: Float, y: Float): Boolean {
        if (!isReady()) return false
        val downTime = SystemClock.uptimeMillis()
        val ok = injectEvent(buildPointerMotionEvent(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, pointerId))
        if (ok) {
            activePointers[pointerId] = DownPointerState(downTime, x, y)
        }
        return ok
    }

    fun forwardPointerMove(pointerId: Int, x: Float, y: Float): Boolean {
        val state = activePointers[pointerId] ?: return false
        state.x = x
        state.y = y
        return injectEvent(buildPointerMotionEvent(state.downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x, y, pointerId))
    }

    fun forwardPointerUp(pointerId: Int, x: Float, y: Float): Boolean {
        val state = activePointers.remove(pointerId) ?: return false
        return injectEvent(buildPointerMotionEvent(state.downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, pointerId))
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

    private fun buildPointerMotionEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
        pointerId: Int
    ): MotionEvent {
        val safeId = pointerId.coerceIn(0, 15)
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = safeId
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = 1.0f
                size = 1.0f
            }
        )
        return MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            1,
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
    }

    private fun injectEvent(event: MotionEvent): Boolean {
        val (manager, method) = ensureInputManager() ?: return false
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
        val downTime = SystemClock.uptimeMillis()
        if (!injectEvent(buildPointerMotionEvent(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, pointerId))) {
            return false
        }
        activePointers[pointerId] = DownPointerState(downTime, x, y)
        try {
            val holdMs = durationMs.coerceIn(12L, 400L)
            delay(holdMs)
            return true
        } finally {
            activePointers.remove(pointerId)
            withContext(NonCancellable) {
                injectEvent(buildPointerMotionEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, pointerId))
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
        val downTime = SystemClock.uptimeMillis()
        if (!injectEvent(buildPointerMotionEvent(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, pointerId))) {
            return false
        }
        activePointers[pointerId] = DownPointerState(downTime, x, y)
        try {
            while (!holdSignal.isCompleted && currentCoroutineContext().isActive) {
                withTimeoutOrNull(220L) { holdSignal.await() }
                if (!holdSignal.isCompleted && currentCoroutineContext().isActive) {
                    if (!injectEvent(buildPointerMotionEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x, y, pointerId))) {
                        return false
                    }
                }
            }
            return true
        } finally {
            activePointers.remove(pointerId)
            withContext(NonCancellable) {
                injectEvent(buildPointerMotionEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, pointerId))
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
        val downTime = SystemClock.uptimeMillis()
        val startMono = SystemClock.elapsedRealtime()
        var currentX = x1
        var currentY = y1

        if (!injectEvent(buildPointerMotionEvent(downTime, downTime, MotionEvent.ACTION_DOWN, x1, y1, pointerId))) {
            return false
        }
        activePointers[pointerId] = DownPointerState(downTime, x1, y1)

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

                activePointers[pointerId]?.apply { x = curX; y = curY }
                if (!injectEvent(buildPointerMotionEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, curX, curY, pointerId))) {
                    return false
                }
            }
            val endWait = (startMono + safeDuration) - SystemClock.elapsedRealtime()
            if (endWait > 0) delay(endWait)
            currentX = x2
            currentY = y2
            return true
        } finally {
            activePointers.remove(pointerId)
            withContext(NonCancellable) {
                injectEvent(buildPointerMotionEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, currentX, currentY, pointerId))
            }
        }
    }

    override suspend fun dispatchBezierSwipe(step: GestureStepEntity, pointerId: Int): Boolean {
        if (!isReady()) return false
        val safeDuration = step.durationMs.coerceIn(20L, 10_000L)
        val samples = (safeDuration / 8L).toInt().coerceIn(8, 110)
        val downTime = SystemClock.uptimeMillis()
        val startMono = SystemClock.elapsedRealtime()
        var currentX = step.startX
        var currentY = step.startY

        if (!injectEvent(buildPointerMotionEvent(downTime, downTime, MotionEvent.ACTION_DOWN, step.startX, step.startY, pointerId))) {
            return false
        }
        activePointers[pointerId] = DownPointerState(downTime, step.startX, step.startY)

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

                activePointers[pointerId]?.apply { x = curX; y = curY }
                if (!injectEvent(buildPointerMotionEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, curX, curY, pointerId))) {
                    return false
                }
            }
            val endWait = (startMono + safeDuration) - SystemClock.elapsedRealtime()
            if (endWait > 0) delay(endWait)
            currentX = step.endX
            currentY = step.endY
            return true
        } finally {
            activePointers.remove(pointerId)
            withContext(NonCancellable) {
                injectEvent(buildPointerMotionEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, currentX, currentY, pointerId))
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
        val downTime = SystemClock.uptimeMillis()
        val startMono = SystemClock.elapsedRealtime()
        var currentX = step.startX
        var currentY = step.startY

        if (!injectEvent(buildPointerMotionEvent(downTime, downTime, MotionEvent.ACTION_DOWN, step.startX, step.startY, pointerId))) {
            return false
        }
        activePointers[pointerId] = DownPointerState(downTime, step.startX, step.startY)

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
                activePointers[pointerId]?.apply { x = curX; y = curY }
                val targetTime = startMono + (safeDuration * t).toLong()
                val wait = targetTime - SystemClock.elapsedRealtime()
                if (wait > 0) delay(wait)

                if (!injectEvent(buildPointerMotionEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, curX, curY, pointerId))) {
                    return false
                }
            }

            while (!holdSignal.isCompleted && currentCoroutineContext().isActive) {
                withTimeoutOrNull(220L) { holdSignal.await() }
                if (!holdSignal.isCompleted && currentCoroutineContext().isActive) {
                    if (!injectEvent(buildPointerMotionEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, currentX, currentY, pointerId))) {
                        return false
                    }
                }
            }
            return true
        } finally {
            activePointers.remove(pointerId)
            withContext(NonCancellable) {
                injectEvent(buildPointerMotionEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, currentX, currentY, pointerId))
            }
        }
    }
}

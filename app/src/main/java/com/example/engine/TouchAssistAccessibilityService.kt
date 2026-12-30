package com.example.engine

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.example.data.GestureStepEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

// [BLOCK: PERMISSION_AND_BACKEND_MANAGER]
fun interface VolumeKeyInterceptor {
    fun onVolumeKeyEvent(keyCode: Int, action: Int, repeatCount: Int): Boolean
}

class TouchAssistAccessibilityService : AccessibilityService() {

    private data class ActiveStrokeState(
        val stroke: GestureDescription.StrokeDescription,
        val lastX: Float,
        val lastY: Float
    )

    private val activeHoldStrokes = ConcurrentHashMap<Long, ActiveStrokeState>()
    private var nextStrokeToken = 1L

    override fun onServiceConnected() {
        super.onServiceConnected()
        runCatching {
            serviceInfo = serviceInfo?.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
            }
        }
        instance = this
        _isConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        val keyEvent = event ?: return super.onKeyEvent(event)
        val keyCode = keyEvent.keyCode
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.onKeyEvent(keyEvent)
        }
        val action = keyEvent.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) {
            return super.onKeyEvent(keyEvent)
        }
        val interceptor = volumeKeyInterceptor ?: return false
        return runCatching {
            interceptor.onVolumeKeyEvent(keyCode, action, keyEvent.repeatCount)
        }.getOrDefault(false)
    }

    override fun onInterrupt() {
        cancelAllActiveStrokes()
        _isConnected.value = false
    }

    override fun onDestroy() {
        cancelAllActiveStrokes()
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
        volumeKeyInterceptor = null
        _isConnected.value = false
    }

    fun cancelAllActiveStrokes() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            activeHoldStrokes.clear()
            return
        }
        val entries = activeHoldStrokes.entries.toList()
        entries.forEach { (token, state) ->
            activeHoldStrokes.remove(token)
            runCatching {
                val releasePath = Path().apply {
                    moveTo(state.lastX, state.lastY)
                    lineTo(state.lastX, state.lastY)
                }
                val finalStroke = state.stroke.continueStroke(releasePath, 0L, 12L, false)
                val gesture = GestureDescription.Builder().addStroke(finalStroke).build()
                dispatchGesture(gesture, null, null)
            }
        }
    }

    suspend fun executePath(path: Path, durationMs: Long): Boolean {
        val safeDuration = durationMs.coerceIn(10L, 60_000L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, safeDuration)
        return dispatchStrokeAndAwait(stroke)
    }

    /**
     * Presses down at (x, y) and holds via continued strokes (`willContinue = true`)
     * until `holdSignal` completes, then lifts cleanly (`willContinue = false`).
     */
    suspend fun executeTapAndHold(
        x: Float,
        y: Float,
        holdSignal: CompletableDeferred<Unit>
    ): Boolean {
        val initialPath = Path().apply {
            moveTo(x, y)
            lineTo(x + 0.5f, y + 0.5f)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            val ok = executePath(initialPath, 80L)
            if (ok && !holdSignal.isCompleted) {
                withTimeoutOrNull(5000L) { holdSignal.await() }
            }
            return ok
        }
        val token = synchronized(this) { nextStrokeToken++ }
        var currentStroke: GestureDescription.StrokeDescription? =
            GestureDescription.StrokeDescription(initialPath, 0L, 60L, true)
        activeHoldStrokes[token] = ActiveStrokeState(currentStroke!!, x, y)
        var ok = dispatchStrokeAndAwait(currentStroke!!)
        if (!ok) {
            activeHoldStrokes.remove(token)
            return false
        }

        try {
            while (!holdSignal.isCompleted && currentCoroutineContext().isActive) {
                val holdPath = Path().apply {
                    moveTo(x, y)
                    lineTo(x, y)
                }
                val nextStroke = currentStroke?.continueStroke(holdPath, 0L, 120L, true) ?: break
                currentStroke = nextStroke
                activeHoldStrokes[token] = ActiveStrokeState(nextStroke, x, y)
                ok = dispatchStrokeAndAwait(nextStroke)
                if (!ok) break
            }
        } finally {
            activeHoldStrokes.remove(token)
            withContext(NonCancellable) {
                val releasePath = Path().apply {
                    moveTo(x, y)
                    lineTo(x, y)
                }
                val finalStroke = currentStroke?.continueStroke(releasePath, 0L, 15L, false)
                if (finalStroke != null) {
                    dispatchStrokeAndAwait(finalStroke)
                }
            }
        }
        return ok
    }

    suspend fun executeSwipeAndHold(
        step: GestureStepEntity,
        holdSignal: CompletableDeferred<Unit>
    ): Boolean {
        val safeDuration = step.durationMs.coerceIn(20L, 10_000L)
        val initialPath = BezierMath.buildAndroidPath(step)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            val ok = executePath(initialPath, safeDuration)
            if (ok && !holdSignal.isCompleted) {
                withTimeoutOrNull(5000L) { holdSignal.await() }
            }
            return ok
        }

        val token = synchronized(this) { nextStrokeToken++ }
        var currentStroke: GestureDescription.StrokeDescription? =
            GestureDescription.StrokeDescription(initialPath, 0L, safeDuration, true)
        activeHoldStrokes[token] = ActiveStrokeState(currentStroke!!, step.endX, step.endY)
        var ok = dispatchStrokeAndAwait(currentStroke!!)
        if (!ok) {
            activeHoldStrokes.remove(token)
            return false
        }

        try {
            while (!holdSignal.isCompleted && currentCoroutineContext().isActive) {
                val holdPath = Path().apply {
                    moveTo(step.endX, step.endY)
                    lineTo(step.endX, step.endY)
                }
                val nextStroke = currentStroke?.continueStroke(holdPath, 0L, 120L, true) ?: break
                currentStroke = nextStroke
                activeHoldStrokes[token] = ActiveStrokeState(nextStroke, step.endX, step.endY)
                ok = dispatchStrokeAndAwait(nextStroke)
                if (!ok) break
            }
        } finally {
            activeHoldStrokes.remove(token)
            withContext(NonCancellable) {
                val releasePath = Path().apply {
                    moveTo(step.endX, step.endY)
                    lineTo(step.endX, step.endY)
                }
                val finalStroke = currentStroke?.continueStroke(releasePath, 0L, 15L, false)
                if (finalStroke != null) {
                    dispatchStrokeAndAwait(finalStroke)
                }
            }
        }
        return ok
    }

    private suspend fun dispatchStrokeAndAwait(stroke: GestureDescription.StrokeDescription): Boolean {
        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()

        return suspendCancellableCoroutine { cont ->
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!dispatched && cont.isActive) {
                cont.resume(false)
            }
        }
    }

    companion object {
        @Volatile
        var instance: TouchAssistAccessibilityService? = null
            private set

        @Volatile
        private var volumeKeyInterceptor: VolumeKeyInterceptor? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        fun registerVolumeKeyInterceptor(interceptor: VolumeKeyInterceptor?) {
            volumeKeyInterceptor = interceptor
        }
    }
}

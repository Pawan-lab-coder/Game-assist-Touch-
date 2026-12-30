package com.example.engine

import android.graphics.Path
import com.example.data.GestureStepEntity
import com.example.data.GestureStepType
import kotlinx.coroutines.CompletableDeferred

// [BLOCK: PERMISSION_AND_BACKEND_MANAGER]
class AccessibilityTouchDispatcher : TouchDispatcher {

    override val engineType: ActiveEngineType = ActiveEngineType.ACCESSIBILITY_GESTURE

    override fun isReady(): Boolean = TouchAssistAccessibilityService.instance != null

    override suspend fun dispatchTap(x: Float, y: Float, durationMs: Long, pointerId: Int): Boolean {
        val service = TouchAssistAccessibilityService.instance ?: return false
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x + 0.5f, y + 0.5f)
        }
        return service.executePath(path, durationMs.coerceIn(15L, 500L))
    }

    override suspend fun dispatchTapAndHold(
        x: Float,
        y: Float,
        pointerId: Int,
        holdSignal: CompletableDeferred<Unit>
    ): Boolean {
        val service = TouchAssistAccessibilityService.instance ?: return false
        return service.executeTapAndHold(x, y, holdSignal)
    }

    override suspend fun dispatchLinearSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
        pointerId: Int
    ): Boolean {
        val service = TouchAssistAccessibilityService.instance ?: return false
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        return service.executePath(path, durationMs.coerceIn(20L, 10_000L))
    }

    override suspend fun dispatchBezierSwipe(step: GestureStepEntity, pointerId: Int): Boolean {
        val service = TouchAssistAccessibilityService.instance ?: return false
        val path = BezierMath.buildAndroidPath(step.copy(stepType = GestureStepType.BEZIER_SWIPE))
        return service.executePath(path, step.durationMs.coerceIn(20L, 10_000L))
    }

    override suspend fun dispatchSwipeAndHold(
        step: GestureStepEntity,
        pointerId: Int,
        holdSignal: CompletableDeferred<Unit>
    ): Boolean {
        val service = TouchAssistAccessibilityService.instance ?: return false
        return service.executeSwipeAndHold(step, holdSignal)
    }

    override fun forceReleaseAllPointers() {
        TouchAssistAccessibilityService.instance?.cancelAllActiveStrokes()
    }
}

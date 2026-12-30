package com.example.core.window

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.view.WindowManager
import androidx.window.layout.WindowMetricsCalculator
import kotlin.math.roundToInt

// [BLOCK: WINDOW_SCALING_AND_BOUNDS]
data class ScreenBoundsMetrics(
    val widthPx: Int,
    val heightPx: Int,
    val density: Float,
    val isLandscape: Boolean,
    val scaleFactor: Float
) {
    val widthDp: Float get() = widthPx / density.coerceAtLeast(1f)
    val heightDp: Float get() = heightPx / density.coerceAtLeast(1f)
}

object WindowMetricsHelper {

    fun computeOverlayScreenMetrics(context: Context): ScreenBoundsMetrics {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val bounds: Rect = when {
            context is Activity -> {
                WindowMetricsCalculator.getOrCreate().computeCurrentWindowMetrics(context).bounds
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                val wm = context.getSystemService(WindowManager::class.java)
                wm?.currentWindowMetrics?.bounds ?: fallbackDisplayRect(context)
            }
            else -> fallbackDisplayRect(context)
        }

        val widthPx = bounds.width().coerceAtLeast(320)
        val heightPx = bounds.height().coerceAtLeast(320)
        val isLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
            widthPx > heightPx

        // Proportional scale relative to 360dp short-edge baseline, bounded safely
        val shortEdgeDp = minOf(widthPx, heightPx) / density
        val scaleFactor = (shortEdgeDp / 360f).coerceIn(0.82f, 1.35f)

        return ScreenBoundsMetrics(
            widthPx = widthPx,
            heightPx = heightPx,
            density = density,
            isLandscape = isLandscape,
            scaleFactor = scaleFactor
        )
    }

    @Suppress("DEPRECATION")
    private fun fallbackDisplayRect(context: Context): Rect {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val size = Point()
        wm?.defaultDisplay?.getRealSize(size)
        return if (size.x > 0 && size.y > 0) {
            Rect(0, 0, size.x, size.y)
        } else {
            val dm = context.resources.displayMetrics
            Rect(0, 0, dm.widthPixels, dm.heightPixels)
        }
    }

    /**
     * Clamps floating overlay coordinates strictly within visible screen bounds so
     * drag handles or trigger buttons never vanish off-screen during 90°/270° rotation
     * or split-screen resizing.
     */
    fun clampPosition(
        xPx: Int,
        yPx: Int,
        overlayWidthPx: Int,
        overlayHeightPx: Int,
        metrics: ScreenBoundsMetrics,
        marginPx: Int = 0
    ): Pair<Int, Int> {
        val maxX = (metrics.widthPx - overlayWidthPx - marginPx).coerceAtLeast(marginPx)
        val maxY = (metrics.heightPx - overlayHeightPx - marginPx).coerceAtLeast(marginPx)
        return xPx.coerceIn(marginPx, maxX) to yPx.coerceIn(marginPx, maxY)
    }

    fun dpToPx(context: Context, dp: Float): Int {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        return (dp * density).roundToInt()
    }

    fun pxToDp(context: Context, px: Int): Float {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        return px / density
    }

    /**
     * Resolves closest horizontal screen edge (LEFT or RIGHT) and target clamped X/Y
     * for auto-minimizing the floating capsule into an edge-docked tab.
     */
    fun computeEdgeSnapTarget(
        currentX: Int,
        currentY: Int,
        currentWidthPx: Int,
        dockedTabWidthPx: Int,
        overlayHeightPx: Int,
        metrics: ScreenBoundsMetrics,
        verticalMarginPx: Int = 8
    ): EdgeSnapResult {
        val centerX = currentX + (currentWidthPx / 2f)
        val snapRight = centerX >= (metrics.widthPx / 2f)
        val side = if (snapRight) EdgeDockSide.RIGHT else EdgeDockSide.LEFT
        val targetX = if (snapRight) {
            (metrics.widthPx - dockedTabWidthPx).coerceAtLeast(0)
        } else {
            0
        }
        val maxY = (metrics.heightPx - overlayHeightPx - verticalMarginPx).coerceAtLeast(verticalMarginPx)
        val clampedY = currentY.coerceIn(verticalMarginPx, maxY)
        return EdgeSnapResult(side = side, targetX = targetX, targetY = clampedY)
    }
}

enum class EdgeDockSide {
    NONE, LEFT, RIGHT
}

data class EdgeSnapResult(
    val side: EdgeDockSide,
    val targetX: Int,
    val targetY: Int
)
